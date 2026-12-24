package gemel.example

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import gemel.Attachment
import gemel.ChatSession
import gemel.GeminiGuest
import gemel.GuestOperation
import gemel.GuestStage
import gemel.GuestTiming
import gemel.InvalidModel
import gemel.ModelOutput
import gemel.ProtocolMismatch
import gemel.TemporarilyBlocked
import gemel.UsageLimitExceeded
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val CHAT_TIMEOUT_SECONDS = 60L
private const val EMPTY_MESSAGE_PADDING_DP = 12
private const val BUBBLE_HORIZONTAL_PADDING_DP = 12
private const val BUBBLE_TOP_PADDING_DP = 9
private const val BUBBLE_BOTTOM_PADDING_DP = 10
private const val AUTHOR_TEXT_SP = 12f
private const val REPLY_TEXT_SP = 16f
private const val REPLY_TOP_PADDING_DP = 3
private const val BUBBLE_BOTTOM_MARGIN_DP = 8
private const val BUBBLE_OPPOSITE_GAP_DP = 28
private const val DISABLED_ALPHA = 0.55f
private const val VISIBLE_ATTACHMENT_ROWS = 2
private const val ATTACHMENT_ROW_DP = 48
private const val MAX_RESTORE_MESSAGES = 14
private const val MAX_RENDERED_REPLY_CHARS = 32_000
private const val PARTIAL_RENDER_INTERVAL_MS = 55L
private const val FIRST_RENDER_CLOCK_MS = -100L
private const val MAX_RESTORED_MESSAGE_CHARS = 4000
private const val MAX_ERROR_CAUSE_DEPTH = 8

class ChatActivity : Activity() {
    private data class Message(val user: Boolean, val text: String)

    private val messages = mutableListOf<Message>()
    private val picked = mutableListOf<PickedFile>()
    private var picking = false
    private val guest = GeminiGuest(Duration.ofSeconds(CHAT_TIMEOUT_SECONDS), "pt-BR", diagnostics = true)
    private val executor = Executors.newSingleThreadExecutor()
    private var chat: ChatSession? = null
    private var currentModel = ""
    private var busy = false
    private var blocked = false
    private var restoreContext = false
    private lateinit var screen: ChatScreen
    private val transcript get() = screen.transcript
    private val scroll get() = screen.scroll
    private val prompt get() = screen.prompt
    private val send get() = screen.send
    private val reset get() = screen.reset
    private val status get() = screen.status
    private val timingsButton get() = screen.timingsButton
    private var measurement: TurnTiming? = null

    private data class TurnTiming(
        val start: Long,
        var marks: List<GuestTiming> = emptyList(),
        var assigned: Long? = null,
        var drawn: Long? = null,
        var complete: Long? = null,
    ) {
        fun ms(at: Long?): Long? = at?.let { TimeUnit.NANOSECONDS.toMillis(it - start) }
    }

    private inner class ReplyText : TextView(this@ChatActivity) {
        private val visibleBounds = Rect()
        var afterDraw: (() -> Unit)? = null

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val callback = afterDraw ?: return
            if (!getLocalVisibleRect(visibleBounds)) return
            afterDraw = null
            callback()
        }
    }

    private val attach get() = screen.attach
    private val fileRows get() = screen.fileRows
    private val fileScroll get() = screen.fileScroll
    private val fileNotice get() = screen.fileNotice
    private var emptyView: TextView? = null
    private val ink by lazy { getColor(R.color.chat_ink) }
    private val secondary by lazy { getColor(R.color.chat_secondary) }
    private val green by lazy { getColor(R.color.chat_action) }

    private fun dp(value: Int) = chatDp(value)

    private fun bubbleBackground(color: Int) = chatBubbleBackground(color)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.setDecorFitsSystemWindows(false)
        screen = ChatScreen(this)
        setContentView(screen.root)
        restoreChat(savedInstanceState)
        bindControls()
        if (savedInstanceState?.getBoolean("filesDiscarded") == true)
            attachmentNotice(getString(R.string.chat_files_discarded))
        refreshButtons()
        scrollToBottom()
    }

    private fun restoreChat(savedInstanceState: Bundle?) {
        val texts = savedInstanceState?.getStringArrayList("texts").orEmpty()
        val flags = savedInstanceState?.getBooleanArray("authors") ?: booleanArrayOf()
        texts.zip(flags.toList()).forEach { (s, user) ->
            messages.add(Message(user, s))
            addMessage(user, s)
        }
        restoreContext = messages.isNotEmpty()
        prompt.setText(savedInstanceState?.getString("draft").orEmpty())
        blocked = savedInstanceState?.getBoolean("blocked") ?: false
        if (messages.isEmpty()) addEmpty()
        status.setText(
            if (blocked) R.string.chat_refused
            else if (restoreContext) R.string.chat_restored else R.string.chat_ready)
    }

    private fun bindControls() {
        prompt.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshButtons()

                override fun afterTextChanged(s: Editable?) = Unit
            })
        prompt.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) {
                sendCurrent()
                true
            } else false
        }
        send.setOnClickListener { sendCurrent() }
        attach.setOnClickListener { chooseFiles() }
        reset.setOnClickListener {
            if (busy || picking) return@setOnClickListener
            messages.clear()
            transcript.removeAllViews()
            addEmpty()
            chat = null
            restoreContext = false
            measurement = null
            timingsButton.isEnabled = false
            prompt.text.clear()
            picked.clear()
            attachmentsChanged()
            attachmentNotice(null)
            status.setText(if (blocked) R.string.chat_refused else R.string.chat_ready)
            refreshButtons()
        }
        timingsButton.setOnClickListener { showTimings() }
    }

    private fun addEmpty() {
        emptyView =
            TextView(this).apply {
                setText(R.string.chat_empty)
                setTextColor(secondary)
                textSize = ACTION_TEXT_SP
                val inset = dp(EMPTY_MESSAGE_PADDING_DP)
                setPadding(inset, inset, inset, inset)
            }
        transcript.addView(emptyView)
    }

    private fun addMessage(user: Boolean, text: String): ReplyText {
        emptyView?.let(transcript::removeView)
        emptyView = null
        val row =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    dp(BUBBLE_HORIZONTAL_PADDING_DP),
                    dp(BUBBLE_TOP_PADDING_DP),
                    dp(BUBBLE_HORIZONTAL_PADDING_DP),
                    dp(BUBBLE_BOTTOM_PADDING_DP))
                background = bubbleBackground(if (user) getColor(R.color.chat_user_bubble) else Color.WHITE)
            }
        val author =
            TextView(this).apply {
                setText(if (user) R.string.chat_you else R.string.chat_gemini)
                textSize = AUTHOR_TEXT_SP
                setTextColor(green)
                setTypeface(typeface, Typeface.BOLD)
            }
        val body =
            ReplyText().apply {
                this.text = text
                textSize = REPLY_TEXT_SP
                setTextColor(ink)
                setTextIsSelectable(true)
                setPadding(0, dp(REPLY_TOP_PADDING_DP), 0, 0)
            }
        row.addView(author)
        row.addView(body)
        transcript.addView(
            row,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply {
                    bottomMargin = dp(BUBBLE_BOTTOM_MARGIN_DP)
                    if (user) leftMargin = dp(BUBBLE_OPPOSITE_GAP_DP) else rightMargin = dp(BUBBLE_OPPOSITE_GAP_DP)
                })
        return body
    }

    private fun refreshButtons() {
        send.isEnabled = !busy && !picking && !blocked && prompt.text.isNotBlank()
        send.alpha = if (send.isEnabled) 1f else DISABLED_ALPHA
        reset.isEnabled = !busy && !picking && (messages.isNotEmpty() || picked.isNotEmpty())
        attach.isEnabled =
            !busy &&
                !picking &&
                !blocked &&
                picked.size < CHAT_MAX_SELECTIONS &&
                picked.sumOf { it.uploadBytes } < CHAT_MAX_BYTES &&
                picked.sumOf { it.items.size } < CHAT_MAX_UPLOADS
    }

    @Suppress("DEPRECATION")
    private fun chooseFiles() {
        if (!attach.isEnabled) return
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        try {
            startActivityForResult(intent, PICK_FILES)
        } catch (_: ActivityNotFoundException) {
            attachmentNotice(getString(R.string.chat_picker_unavailable))
        }
    }

    @Deprecated("App uses the platform Storage Access Framework without another UI dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_FILES || resultCode != RESULT_OK) return
        if (data != null && !busy && !picking) openPickedDocuments(data)
    }

    private fun openPickedDocuments(data: Intent) {
        val uris = pickedDocumentUris(data)
        if (uris.isEmpty()) return
        val slots = CHAT_MAX_SELECTIONS - picked.size
        if (uris.size > slots) {
            attachmentNotice(
                resources.getQuantityString(R.plurals.chat_pick_limit, CHAT_MAX_SELECTIONS, CHAT_MAX_SELECTIONS))
            return
        }
        val bytes = CHAT_MAX_BYTES - picked.sumOf { it.uploadBytes }
        val files = CHAT_MAX_UPLOADS - picked.sumOf { it.items.size }
        picking = true
        refreshButtons()
        attachmentNotice(getString(R.string.chat_opening_files))
        executor.submit {
            val batch = loadPickedDocuments(contentResolver, uris, bytes, files)
            runOnUiThread {
                if (!isDestroyed) {
                    picking = false
                    picked.addAll(batch.files)
                    attachmentsChanged()
                    attachmentNotice(
                        batch.issues.takeIf { it.isNotEmpty() }?.joinToString(" ") { getString(it) })
                    refreshButtons()
                }
            }
        }
    }

    private fun attachmentNotice(message: String?) {
        fileNotice.text = message.orEmpty()
        fileNotice.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    private fun attachmentsChanged() {
        fileRows.removeAllViews()
        fileScroll.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        fileScroll.layoutParams =
            fileScroll.layoutParams.apply {
                height = dp(minOf(picked.size, VISIBLE_ATTACHMENT_ROWS) * ATTACHMENT_ROW_DP)
            }
        picked.forEach { file ->
            val row =
                LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            val size = Formatter.formatShortFileSize(this, file.uploadBytes.toLong())
            val fileCount = file.items.size
            val label =
                if (fileCount > 1) {
                    resources.getQuantityString(R.plurals.chat_zip_preview, fileCount, file.filename, fileCount, size)
                } else {
                    getString(R.string.chat_file_preview, file.filename, size)
                }
            row.addView(
                TextView(this).apply {
                    text = label
                    textSize = CAPTION_TEXT_SP
                    setTextColor(ink)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(
                Button(this).apply {
                    setText(R.string.chat_file_remove)
                    isAllCaps = false
                    textSize = AUTHOR_TEXT_SP
                    contentDescription = getString(R.string.chat_remove_named, file.filename)
                    setOnClickListener {
                        if (!busy && !picking) {
                            picked.remove(file)
                            attachmentsChanged()
                            attachmentNotice(null)
                            refreshButtons()
                        }
                    }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(ATTACHMENT_ROW_DP)))
            fileRows.addView(
                row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ATTACHMENT_ROW_DP)))
        }
    }

    private companion object {
        const val PICK_FILES = 209
    }

    private fun scrollToBottom() {
        scroll.post { scroll.smoothScrollTo(0, transcript.height) }
    }

    private fun showTimings() {
        val captured = measurement ?: return
        val details = buildString {
            appendLine(getString(R.string.chat_timing_intro))
            val operationLabels =
                mapOf(
                    GuestOperation.BOOTSTRAP to R.string.turn_bootstrap,
                    GuestOperation.CATALOG to R.string.turn_catalog,
                    GuestOperation.UPLOAD to R.string.turn_upload,
                    GuestOperation.GENERATE to R.string.turn_generate,
                )
            val stageLabels =
                mapOf(
                    GuestStage.REQUEST_START to R.string.stage_start,
                    GuestStage.RESPONSE_HEADERS to R.string.stage_headers,
                    GuestStage.FIRST_BODY_BYTES to R.string.stage_body,
                    GuestStage.FIRST_TEXT_FRAME_READY to R.string.stage_text_frame,
                    GuestStage.FIRST_USEFUL_DELTA to R.string.stage_delta,
                    GuestStage.RESPONSE_CLOSED to R.string.stage_closed,
                    GuestStage.GENERATION_COMPLETE to R.string.stage_complete,
                )
            captured.marks.forEach { event ->
                appendLine(
                    getString(
                        R.string.chat_stage_value,
                        getString(operationLabels.getValue(event.operation)),
                        getString(stageLabels.getValue(event.stage)),
                        captured.ms(event.atNanos)))
            }
            fun add(label: Int, time: Long?) {
                val ms = captured.ms(time)
                appendLine(
                    if (ms == null) getString(R.string.chat_stage_missing, getString(label))
                    else getString(R.string.chat_stage_ui, getString(label), ms))
            }
            add(R.string.stage_assigned, captured.assigned)
            add(R.string.stage_drawn, captured.drawn)
            add(R.string.stage_total, captured.complete)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.chat_timing_title)
            .setMessage(details)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun presentReply(view: ReplyText, text: String, timer: TurnTiming) {
        if (timer.assigned == null && text.isNotBlank()) {
            timer.assigned = System.nanoTime()
            view.afterDraw = { timer.drawn = System.nanoTime() }
        }
        view.text = text
    }

    private fun canSendMessage(): Boolean = !busy && !picking && !blocked

    private fun sendCurrent() {
        val message = prompt.text.toString().trim()
        if (message.isEmpty() || !canSendMessage()) return
        val sentFiles = picked.toList()
        val outgoing = sentFiles.flatMap { it.items }
        val timer = TurnTiming(System.nanoTime())
        measurement = timer
        timingsButton.isEnabled = false
        val old = if (restoreContext) messages.takeLast(MAX_RESTORE_MESSAGES).toList() else emptyList()
        busy = true
        prompt.text.clear()
        picked.clear()
        attachmentsChanged()
        attachmentNotice(null)
        val sentLabel =
            if (sentFiles.isEmpty()) message
            else getString(R.string.chat_sent_files, message, sentFiles.joinToString(", ") { it.filename })
        addMessage(true, sentLabel)
        val waitLabel = if (outgoing.isEmpty()) R.string.chat_waiting else R.string.chat_uploading
        val resultView = addMessage(false, getString(waitLabel))
        status.setText(waitLabel)
        refreshButtons()
        scrollToBottom()
        val turn = PendingTurn(message, sentFiles, outgoing, old, resultView, timer)
        executor.submit { runTurn(turn) }
    }

    private data class PendingTurn(
        val message: String,
        val files: List<PickedFile>,
        val outgoing: List<Attachment>,
        val history: List<Message>,
        val view: ReplyText,
        val timer: TurnTiming
    )

    private fun openChat(): ChatSession {
        val models = guest.listModels()
        currentModel =
            models.firstOrNull { it.id == "auto" }?.id
                ?: models.firstOrNull()?.id
                ?: throw InvalidModel("empty live catalog")
        return guest.newChat(currentModel).also { chat = it }
    }

    private fun runTurn(turn: PendingTurn) {
        val partial = StringBuilder()
        val phases = mutableListOf<GuestTiming>()
        val result = runCatching {
            guest.measureCalls({ phases.add(it) }) {
                val session = chat ?: openChat()
                var lastPaint = FIRST_RENDER_CLOCK_MS
                val onDelta: (String) -> Unit = { delta ->
                    partial.append(delta.take((MAX_RENDERED_REPLY_CHARS - partial.length).coerceAtLeast(0)))
                    val now = SystemClock.uptimeMillis()
                    if (now - lastPaint >= PARTIAL_RENDER_INTERVAL_MS) {
                        lastPaint = now
                        val snapshot = partial.toString()
                        runOnUiThread {
                            if (!isDestroyed) {
                                presentReply(turn.view, snapshot, turn.timer)
                                status.setText(R.string.chat_streaming)
                                scrollToBottom()
                            }
                        }
                    }
                }
                if (turn.history.isEmpty())
                    session.generate(turn.message, attachments = turn.outgoing, onDelta = onDelta)
                else {
                    val restored = history(turn.history, turn.message)
                    session.generate(restored, attachments = turn.outgoing, onDelta = onDelta)
                }
            }
        }
        val complete = System.nanoTime()
        runOnUiThread {
            if (!isDestroyed) {
                turn.timer.marks = phases.toList()
                turn.timer.complete = complete
                finishRequest(turn, partial.isNotEmpty(), result)
                timingsButton.isEnabled = true
            }
        }
    }

    private fun history(old: List<Message>, current: String) =
        JsonArray().apply {
            fun addMessage(user: Boolean, text: String) =
                add(
                    JsonObject().apply {
                        addProperty("role", if (user) "user" else "assistant")
                        addProperty("content", text)
                    })
            old.forEach { addMessage(it.user, it.text.take(MAX_RESTORED_MESSAGE_CHARS)) }
            addMessage(true, current)
        }

    private fun finishRequest(turn: PendingTurn, partial: Boolean, result: Result<ModelOutput>) {
        val timer = turn.timer
        val view = turn.view
        busy = false
        result.fold(
            onSuccess = { output ->
                restoreContext = false
                val text = output.text.ifBlank { getString(R.string.chat_empty_reply) }
                val clipped =
                    if (text.length > MAX_RENDERED_REPLY_CHARS)
                        getString(R.string.chat_display_capped, text.take(MAX_RENDERED_REPLY_CHARS))
                    else text
                if (output.text.isBlank()) view.text = clipped else presentReply(view, clipped, timer)
                messages.add(Message(true, turn.message))
                messages.add(Message(false, text.take(MAX_RENDERED_REPLY_CHARS)))
                val model = output.backendModel.ifBlank { currentModel }
                status.text =
                    if (output.text.isBlank()) getString(R.string.chat_model, model)
                    else
                        getString(
                            R.string.chat_timing,
                            model,
                            timer.ms(timer.assigned) ?: 0L,
                            timer.ms(timer.complete) ?: 0L)
            },
            onFailure = { error ->
                val messageId = describe(error)
                if (!blocked) {
                    picked.addAll(turn.files)
                    attachmentsChanged()
                }
                val body = getString(messageId)
                view.text = if (partial) getString(R.string.chat_partial, view.text, body) else body
                if (prompt.text.isBlank()) prompt.setText(turn.message)
                status.setText(R.string.chat_incomplete)
            },
        )
        refreshButtons()
        scrollToBottom()
    }

    private fun describe(error: Throwable): Int {
        if (error is UsageLimitExceeded || error is TemporarilyBlocked) {
            blocked = true
            return if (error is UsageLimitExceeded) R.string.chat_rate else R.string.chat_refused
        }
        val chain = generateSequence(error) { it.cause }.take(MAX_ERROR_CAUSE_DEPTH).toList()
        return when {
            chain.any { it is UnknownHostException } -> R.string.chat_dns
            chain.any { it is SocketTimeoutException } -> R.string.chat_timeout
            chain.any { it is SocketException } -> R.string.chat_socket
            error is ProtocolMismatch -> R.string.chat_protocol
            error is InvalidModel -> R.string.chat_model_unavailable
            guest.lastDiagnostic?.get("host") == "content-push.googleapis.com" -> R.string.chat_upload_failed
            else -> R.string.chat_network_error
        }
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        val recent = messages.takeLast(MAX_RESTORE_MESSAGES)
        state.putStringArrayList("texts", ArrayList(recent.map { it.text.take(MAX_RESTORED_MESSAGE_CHARS) }))
        state.putBooleanArray("authors", recent.map { it.user }.toBooleanArray())
        state.putString("draft", prompt.text.toString())
        state.putBoolean("blocked", blocked)
        state.putBoolean("filesDiscarded", picked.isNotEmpty() || picking)
    }

    override fun onDestroy() {
        guest.cancelRequests()
        executor.shutdownNow()
        super.onDestroy()
    }
}
