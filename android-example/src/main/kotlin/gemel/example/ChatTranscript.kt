package gemel.example

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView
import gemel.GuestOperation
import gemel.GuestStage
import gemel.GuestTiming
import java.util.concurrent.TimeUnit

private const val EMPTY_MESSAGE_PADDING_DP = 12
private const val BUBBLE_HORIZONTAL_PADDING_DP = 12
private const val BUBBLE_TOP_PADDING_DP = 9
private const val BUBBLE_BOTTOM_PADDING_DP = 10
internal const val AUTHOR_TEXT_SP = 12f
private const val REPLY_TEXT_SP = 16f
private const val REPLY_TOP_PADDING_DP = 3
private const val BUBBLE_BOTTOM_MARGIN_DP = 8
private const val BUBBLE_OPPOSITE_GAP_DP = 28

internal data class TurnTiming(
    val start: Long,
    var marks: List<GuestTiming> = emptyList(),
    var assigned: Long? = null,
    var drawn: Long? = null,
    var complete: Long? = null,
) {
    fun ms(at: Long?): Long? = at?.let { TimeUnit.NANOSECONDS.toMillis(it - start) }
}

internal class ReplyText(context: Context) : TextView(context) {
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

internal class ChatTranscript(private val activity: Activity, screen: ChatScreen) {
    private val transcript = screen.transcript
    private val scroll = screen.scroll
    private var emptyView: TextView? = null
    private val ink by lazy { activity.getColor(R.color.chat_ink) }
    private val secondary by lazy { activity.getColor(R.color.chat_secondary) }
    private val green by lazy { activity.getColor(R.color.chat_action) }

    fun addEmpty() {
        emptyView =
            TextView(activity).apply {
                setText(R.string.chat_empty)
                setTextColor(secondary)
                textSize = ACTION_TEXT_SP
                val inset = activity.chatDp(EMPTY_MESSAGE_PADDING_DP)
                setPadding(inset, inset, inset, inset)
            }
        transcript.addView(emptyView)
    }

    fun addMessage(user: Boolean, text: String): ReplyText {
        emptyView?.let(transcript::removeView)
        emptyView = null
        val row =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    activity.chatDp(BUBBLE_HORIZONTAL_PADDING_DP),
                    activity.chatDp(BUBBLE_TOP_PADDING_DP),
                    activity.chatDp(BUBBLE_HORIZONTAL_PADDING_DP),
                    activity.chatDp(BUBBLE_BOTTOM_PADDING_DP))
                val color = if (user) activity.getColor(R.color.chat_user_bubble) else Color.WHITE
                background = activity.chatBubbleBackground(color)
            }
        val author =
            TextView(activity).apply {
                setText(if (user) R.string.chat_you else R.string.chat_gemini)
                textSize = AUTHOR_TEXT_SP
                setTextColor(green)
                setTypeface(typeface, Typeface.BOLD)
            }
        val body =
            ReplyText(activity).apply {
                this.text = text
                textSize = REPLY_TEXT_SP
                setTextColor(ink)
                setTextIsSelectable(true)
                setPadding(0, activity.chatDp(REPLY_TOP_PADDING_DP), 0, 0)
            }
        row.addView(author)
        row.addView(body)
        transcript.addView(
            row,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply {
                    bottomMargin = activity.chatDp(BUBBLE_BOTTOM_MARGIN_DP)
                    val gap = activity.chatDp(BUBBLE_OPPOSITE_GAP_DP)
                    if (user) leftMargin = gap else rightMargin = gap
                })
        return body
    }

    fun scrollToBottom() {
        scroll.post { scroll.smoothScrollTo(0, transcript.height) }
    }

    fun showTimings(captured: TurnTiming?) {
        if (captured == null) return
        val details = buildString {
            appendLine(activity.getString(R.string.chat_timing_intro))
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
                    activity.getString(
                        R.string.chat_stage_value,
                        activity.getString(operationLabels.getValue(event.operation)),
                        activity.getString(stageLabels.getValue(event.stage)),
                        captured.ms(event.atNanos)))
            }
            fun add(label: Int, time: Long?) {
                val ms = captured.ms(time)
                appendLine(
                    if (ms == null) activity.getString(R.string.chat_stage_missing, activity.getString(label))
                    else activity.getString(R.string.chat_stage_ui, activity.getString(label), ms))
            }
            add(R.string.stage_assigned, captured.assigned)
            add(R.string.stage_drawn, captured.drawn)
            add(R.string.stage_total, captured.complete)
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.chat_timing_title)
            .setMessage(details)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
