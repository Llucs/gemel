package gemel.example

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.TextUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.ExecutorService

private const val VISIBLE_ATTACHMENT_ROWS = 2
private const val ATTACHMENT_ROW_DP = 48

internal class ChatAttachments(
    private val activity: Activity,
    screen: ChatScreen,
    private val executor: ExecutorService,
    private val isBusy: () -> Boolean,
    private val refreshButtons: () -> Unit,
) {
    val picked = mutableListOf<PickedFile>()
    var picking = false
        private set
    private val attach = screen.attach
    private val fileRows = screen.fileRows
    private val fileScroll = screen.fileScroll
    private val fileNotice = screen.fileNotice
    private val ink by lazy { activity.getColor(R.color.chat_ink) }

    @Suppress("DEPRECATION")
    fun chooseFiles() {
        if (!attach.isEnabled) return
        val intent =
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        try {
            activity.startActivityForResult(intent, PICK_FILES)
        } catch (_: ActivityNotFoundException) {
            attachmentNotice(activity.getString(R.string.chat_picker_unavailable))
        }
    }

    fun openPickedDocuments(data: Intent) {
        val uris = pickedDocumentUris(data)
        if (uris.isEmpty()) return
        val slots = CHAT_MAX_SELECTIONS - picked.size
        if (uris.size > slots) {
            attachmentNotice(
                activity.resources.getQuantityString(
                    R.plurals.chat_pick_limit, CHAT_MAX_SELECTIONS, CHAT_MAX_SELECTIONS))
            return
        }
        val bytes = CHAT_MAX_BYTES - picked.sumOf { it.uploadBytes }
        val files = CHAT_MAX_UPLOADS - picked.sumOf { it.items.size }
        picking = true
        refreshButtons()
        attachmentNotice(activity.getString(R.string.chat_opening_files))
        executor.submit {
            val batch = loadPickedDocuments(activity.contentResolver, uris, bytes, files)
            activity.runOnUiThread {
                if (!activity.isDestroyed) {
                    picking = false
                    picked.addAll(batch.files)
                    attachmentsChanged()
                    attachmentNotice(
                        batch.issues.takeIf { it.isNotEmpty() }?.joinToString(" ") { activity.getString(it) })
                    refreshButtons()
                }
            }
        }
    }

    fun attachmentNotice(message: String?) {
        fileNotice.text = message.orEmpty()
        fileNotice.visibility = if (message.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    fun attachmentsChanged() {
        fileRows.removeAllViews()
        fileScroll.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
        fileScroll.layoutParams =
            fileScroll.layoutParams.apply {
                height = activity.chatDp(minOf(picked.size, VISIBLE_ATTACHMENT_ROWS) * ATTACHMENT_ROW_DP)
            }
        picked.forEach { file ->
            val row =
                LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
            val size = Formatter.formatShortFileSize(activity, file.uploadBytes.toLong())
            val fileCount = file.items.size
            val label =
                if (fileCount > 1) {
                    activity.resources.getQuantityString(
                        R.plurals.chat_zip_preview, fileCount, file.filename, fileCount, size)
                } else {
                    activity.getString(R.string.chat_file_preview, file.filename, size)
                }
            row.addView(
                TextView(activity).apply {
                    text = label
                    textSize = CAPTION_TEXT_SP
                    setTextColor(ink)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(
                Button(activity).apply {
                    setText(R.string.chat_file_remove)
                    isAllCaps = false
                    textSize = AUTHOR_TEXT_SP
                    contentDescription = activity.getString(R.string.chat_remove_named, file.filename)
                    setOnClickListener {
                        if (!isBusy() && !picking) {
                            picked.remove(file)
                            attachmentsChanged()
                            attachmentNotice(null)
                            refreshButtons()
                        }
                    }
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, activity.chatDp(ATTACHMENT_ROW_DP)))
            fileRows.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.chatDp(ATTACHMENT_ROW_DP)))
        }
    }

    companion object {
        const val PICK_FILES = 209
    }
}
