package gemel.example

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import gemel.Attachment
import gemel.GuestTiming
import gemel.ModelOutput
import gemel.TemporarilyBlocked
import gemel.UsageLimitExceeded
import gemel.suggestionDisplayText
import java.util.concurrent.Executors

private const val DISABLED_ALPHA = 0.55f
private const val MAX_RESTORE_MESSAGES = 14
private const val MAX_RENDERED_REPLY_CHARS = 32_000
private const val PARTIAL_RENDER_INTERVAL_MS = 55L
private const val FIRST_RENDER_CLOCK_MS = -100L

class ChatActivity : Activity() {
    private val messages = mutableListOf<ChatMessage>()
    private val conversation = ChatConversation()
    private val guest get() = conversation.guest
    private val executor = Executors.newSingleThreadExecutor()
    private var busy = false
    private var blocked = false
    private var restoreContext = false
    private lateinit var screen: ChatScreen
    private lateinit var transcript: ChatTranscript
    private lateinit var attachments: ChatAttachments
    private val picked get() = attachments.picked
    private val picking get() = attachments.picking
    private val prompt get() = screen.prompt
    private val send get() = screen.send
    private val reset get() = screen.reset
    private val status get() = screen.status
    private val timingsButton get() = screen.timingsButton
    private var measurement: TurnTiming? = null

    private val attach get() = screen.attach

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) window.setDecorFitsSystemWindows(false)
        screen = ChatScreen(this)
        transcript = ChatTranscript(this, screen)
        attachments = ChatAttachments(this, screen, executor, { busy }, ::refreshButtons)
        setContentView(screen.root)
        restoreChat(savedInstanceState)
        bindControls()
        if (savedInstanceState?.getBoolean("filesDiscarded") == true)
            attachments.attachmentNotice(getString(R.string.chat_files_discarded))
        refreshButtons()
        transcript.scrollToBottom()
    }

    private fun restoreChat(savedInstanceState: Bundle?) {
        val texts = savedInstanceState?.getStringArrayList("texts").orEmpty()
        val flags = savedInstanceState?.getBooleanArray("authors") ?: booleanArrayOf()
        val displayed = savedInstanceState?.getStringArrayList("displayedTexts").orEmpty()
        texts.zip(flags.toList()).forEachIndexed { index, (text, user) ->
            val display = displayed.getOrNull(index) ?: text
            messages.add(ChatMessage(user, text, display))
            transcript.addMessage(user, display)
        }
        restoreContext = messages.isNotEmpty()
        prompt.setText(savedInstanceState?.getString("draft").orEmpty())
        blocked = savedInstanceState?.getBoolean("blocked") ?: false
        if (messages.isEmpty()) transcript.addEmpty()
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
        attach.setOnClickListener { attachments.chooseFiles() }
        reset.setOnClickListener {
            if (busy || picking) return@setOnClickListener
            messages.clear()
            screen.transcript.removeAllViews()
            transcript.addEmpty()
            conversation.chat = null
            restoreContext = false
            measurement = null
            timingsButton.isEnabled = false
            prompt.text.clear()
            picked.clear()
            attachments.attachmentsChanged()
            attachments.attachmentNotice(null)
            status.setText(if (blocked) R.string.chat_refused else R.string.chat_ready)
            refreshButtons()
        }
        timingsButton.setOnClickListener { transcript.showTimings(measurement) }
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

    @Deprecated("App uses the platform Storage Access Framework without another UI dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ChatAttachments.PICK_FILES || resultCode != RESULT_OK) return
        if (data != null && !busy && !picking) attachments.openPickedDocuments(data)
    }

    private fun sendCurrent() {
        val message = prompt.text.toString().trim()
        if (message.isEmpty()) return
        if (busy || picking || blocked) return
        val sentFiles = picked.toList()
        val outgoing = sentFiles.flatMap { it.items }
        val timer = TurnTiming(System.nanoTime())
        measurement = timer
        timingsButton.isEnabled = false
        val old = if (restoreContext) messages.takeLast(MAX_RESTORE_MESSAGES).toList() else emptyList()
        busy = true
        prompt.text.clear()
        picked.clear()
        attachments.attachmentsChanged()
        attachments.attachmentNotice(null)
        val sentLabel =
            if (sentFiles.isEmpty()) message
            else getString(R.string.chat_sent_files, message, sentFiles.joinToString(", ") { it.filename })
        transcript.addMessage(true, sentLabel)
        val waitLabel = if (outgoing.isEmpty()) R.string.chat_waiting else R.string.chat_uploading
        val resultView = transcript.addMessage(false, getString(waitLabel))
        status.setText(waitLabel)
        refreshButtons()
        transcript.scrollToBottom()
        val turn = PendingTurn(message, sentFiles, outgoing, old, resultView, timer)
        executor.submit { runTurn(turn) }
    }

    private data class PendingTurn(
        val message: String,
        val files: List<PickedFile>,
        val outgoing: List<Attachment>,
        val history: List<ChatMessage>,
        val view: ReplyText,
        val timer: TurnTiming
    )

    private fun runTurn(turn: PendingTurn) {
        val partial = StringBuilder()
        val phases = mutableListOf<GuestTiming>()
        val result = runCatching {
            guest.measureCalls({ phases.add(it) }) {
                val session = conversation.chat ?: conversation.openChat()
                var lastPaint = FIRST_RENDER_CLOCK_MS
                val onDelta: (String) -> Unit = { delta ->
                    partial.append(delta.take((MAX_RENDERED_REPLY_CHARS - partial.length).coerceAtLeast(0)))
                    val now = SystemClock.uptimeMillis()
                    if (now - lastPaint >= PARTIAL_RENDER_INTERVAL_MS) {
                        lastPaint = now
                        val snapshot = suggestionDisplayText(partial.toString(), streaming = true)
                        runOnUiThread {
                            if (!isDestroyed) {
                                if (snapshot.isNotBlank()) presentReply(turn.view, snapshot, turn.timer)
                                status.setText(R.string.chat_streaming)
                                transcript.scrollToBottom()
                            }
                        }
                    }
                }
                if (turn.history.isEmpty())
                    session.generate(turn.message, attachments = turn.outgoing, onDelta = onDelta)
                else {
                    val restored = restoredChatHistory(turn.history, turn.message)
                    session.generate(restored, attachments = turn.outgoing, onDelta = onDelta)
                }
            }
        }
        val complete = System.nanoTime()
        val displayed = result.getOrNull()?.let { suggestionDisplayText(it.text) }
            ?: suggestionDisplayText(partial.toString())
        runOnUiThread {
            if (!isDestroyed) {
                turn.timer.marks = phases.toList()
                turn.timer.complete = complete
                finishRequest(turn, displayed, result)
                timingsButton.isEnabled = true
            }
        }
    }

    private fun finishRequest(turn: PendingTurn, displayed: String, result: Result<ModelOutput>) {
        val timer = turn.timer
        val view = turn.view
        busy = false
        result.fold(
            onSuccess = { output ->
                restoreContext = false
                val text = displayed.ifBlank { getString(R.string.chat_empty_reply) }
                val clipped =
                    if (text.length > MAX_RENDERED_REPLY_CHARS)
                        getString(R.string.chat_display_capped, text.take(MAX_RENDERED_REPLY_CHARS))
                    else text
                if (displayed.isBlank()) view.text = clipped else presentReply(view, clipped, timer)
                messages.add(ChatMessage(true, turn.message))
                messages.add(
                    ChatMessage(false, output.text.take(MAX_RENDERED_REPLY_CHARS), text.take(MAX_RENDERED_REPLY_CHARS)),
                )
                val model = output.backendModel.ifBlank { conversation.currentModel }
                status.text =
                    if (displayed.isBlank()) getString(R.string.chat_model, model)
                    else
                        getString(
                            R.string.chat_timing,
                            model,
                            timer.ms(timer.assigned) ?: 0L,
                            timer.ms(timer.complete) ?: 0L)
            },
            onFailure = { error ->
                if (error is UsageLimitExceeded || error is TemporarilyBlocked) blocked = true
                val messageId = chatErrorLabel(error, guest.lastDiagnostic?.get("host"))
                if (!blocked) {
                    picked.addAll(turn.files)
                    attachments.attachmentsChanged()
                }
                val body = getString(messageId)
                view.text = if (displayed.isNotBlank()) getString(R.string.chat_partial, displayed, body) else body
                if (prompt.text.isBlank()) prompt.setText(turn.message)
                status.setText(R.string.chat_incomplete)
            },
        )
        refreshButtons()
        transcript.scrollToBottom()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        val recent = messages.takeLast(MAX_RESTORE_MESSAGES)
        state.putStringArrayList("texts", ArrayList(recent.map { it.text.take(MAX_RESTORED_MESSAGE_CHARS) }))
        state.putStringArrayList(
            "displayedTexts",
            ArrayList(recent.map { it.display.take(MAX_RESTORED_MESSAGE_CHARS) }),
        )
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
