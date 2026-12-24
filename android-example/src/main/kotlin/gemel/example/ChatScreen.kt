package gemel.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

private const val SCREEN_HORIZONTAL_PADDING_DP = 16
private const val SCREEN_VERTICAL_PADDING_DP = 10
private const val TITLE_TEXT_SP = 24f
private const val PRIVACY_VERTICAL_PADDING_DP = 3
private const val STATUS_VERTICAL_PADDING_DP = 4
private const val TRANSCRIPT_TOP_PADDING_DP = 6
private const val TRANSCRIPT_BOTTOM_PADDING_DP = 8
private const val TOUCH_TARGET_DP = 48
private const val ATTACH_BUTTON_WIDTH_DP = 64
private const val ATTACH_BUTTON_GAP_DP = 4
private const val PROMPT_TEXT_SP = 16f
private const val PROMPT_HORIZONTAL_PADDING_DP = 12
private const val PROMPT_VERTICAL_PADDING_DP = 9
private const val PROMPT_MAX_LINES = 4
private const val PROMPT_MAX_CHARS = 6000
internal const val ACTION_TEXT_SP = 15f
private const val SEND_BUTTON_WIDTH_DP = 68
private const val SEND_BUTTON_GAP_DP = 6
private const val BUBBLE_CORNER_DP = 16
internal const val CAPTION_TEXT_SP = 13f

internal fun Context.chatDp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

internal fun Context.chatBubbleBackground(color: Int): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = chatDp(BUBBLE_CORNER_DP).toFloat()
}

/**
 * Creates views. ChatActivity coordinates the UI, ChatConversation owns the session,
 * and ChatAttachments manages selected files.
 */
internal class ChatScreen(private val activity: Activity) {
    lateinit var transcript: LinearLayout
        private set
    lateinit var scroll: ScrollView
        private set
    lateinit var prompt: EditText
        private set
    lateinit var send: Button
        private set
    lateinit var reset: Button
        private set
    lateinit var status: TextView
        private set
    lateinit var timingsButton: Button
        private set
    lateinit var attach: Button
        private set
    lateinit var fileRows: LinearLayout
        private set
    lateinit var fileScroll: ScrollView
        private set
    lateinit var fileNotice: TextView
        private set
    private val ink by lazy { activity.getColor(R.color.chat_ink) }
    private val secondary by lazy { activity.getColor(R.color.chat_secondary) }
    private val green by lazy { activity.getColor(R.color.chat_action) }
    val root: LinearLayout = chatRoot()

    init {
        addHeading(root)
        addActions(root)
        addTranscript(root)
        root.addView(composer())
    }

    private fun dp(value: Int) = activity.chatDp(value)

    private fun chatRoot(): LinearLayout {
        val root =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(activity.getColor(R.color.chat_background))
                setPadding(
                    dp(SCREEN_HORIZONTAL_PADDING_DP),
                    dp(SCREEN_VERTICAL_PADDING_DP),
                    dp(SCREEN_HORIZONTAL_PADDING_DP),
                    dp(SCREEN_VERTICAL_PADDING_DP))
                setOnApplyWindowInsetsListener { _, insets ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val bars =
                            insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                        val ime = insets.getInsets(WindowInsets.Type.ime())
                        setPadding(
                            dp(SCREEN_HORIZONTAL_PADDING_DP) + bars.left,
                            dp(SCREEN_VERTICAL_PADDING_DP) + bars.top,
                            dp(SCREEN_HORIZONTAL_PADDING_DP) + bars.right,
                            dp(SCREEN_VERTICAL_PADDING_DP) + maxOf(bars.bottom, ime.bottom))
                    } else {
                        @Suppress("DEPRECATION")
                        setPadding(
                            dp(SCREEN_HORIZONTAL_PADDING_DP) + insets.systemWindowInsetLeft,
                            dp(SCREEN_VERTICAL_PADDING_DP) + insets.systemWindowInsetTop,
                            dp(SCREEN_HORIZONTAL_PADDING_DP) + insets.systemWindowInsetRight,
                            dp(SCREEN_VERTICAL_PADDING_DP) + insets.systemWindowInsetBottom)
                    }
                    insets
                }
            }
        return root
    }

    private fun addHeading(root: LinearLayout) {
        val header =
            TextView(activity).apply {
                setText(R.string.chat_title)
                setTextColor(ink)
                textSize = TITLE_TEXT_SP
                setTypeface(typeface, Typeface.BOLD)
            }
        val privacy =
            TextView(activity).apply {
                setText(R.string.chat_privacy)
                textSize = CAPTION_TEXT_SP
                setTextColor(secondary)
                setPadding(0, dp(PRIVACY_VERTICAL_PADDING_DP), 0, dp(PRIVACY_VERTICAL_PADDING_DP))
            }
        root.addView(header)
        root.addView(privacy)
    }

    private fun addActions(root: LinearLayout) {
        val actions =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
            }
        reset =
            Button(activity).apply {
                setText(R.string.chat_reset)
                isAllCaps = false
            }
        val diagnostics =
            Button(activity).apply {
                setText(R.string.chat_diagnostics)
                isAllCaps = false
            }
        timingsButton =
            Button(activity).apply {
                setText(R.string.chat_timings_button)
                isAllCaps = false
                isEnabled = false
            }
        actions.addView(reset)
        actions.addView(diagnostics)
        actions.addView(timingsButton)
        diagnostics.setOnClickListener { activity.startActivity(Intent(activity, ExampleActivity::class.java)) }
        root.addView(actions)
    }

    private fun addTranscript(root: LinearLayout) {
        status =
            TextView(activity).apply {
                textSize = CAPTION_TEXT_SP
                setTextColor(secondary)
                setPadding(0, dp(STATUS_VERTICAL_PADDING_DP), 0, dp(STATUS_VERTICAL_PADDING_DP))
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        transcript =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(TRANSCRIPT_TOP_PADDING_DP), 0, dp(TRANSCRIPT_BOTTOM_PADDING_DP))
            }
        scroll =
            ScrollView(activity).apply {
                isFillViewport = true
                addView(transcript)
            }
        fileRows = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fileScroll =
            ScrollView(activity).apply {
                addView(fileRows)
                visibility = View.GONE
            }
        fileNotice =
            TextView(activity).apply {
                textSize = CAPTION_TEXT_SP
                setTextColor(secondary)
                visibility = View.GONE
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        root.addView(status)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(fileScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        root.addView(fileNotice)
    }

    private fun composer(): LinearLayout {
        val form =
            LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
            }
        attach =
            Button(activity).apply {
                setText(R.string.chat_attach)
                isAllCaps = false
                minHeight = dp(TOUCH_TARGET_DP)
                minWidth = dp(ATTACH_BUTTON_WIDTH_DP)
                minimumWidth = dp(ATTACH_BUTTON_WIDTH_DP)
                textSize = CAPTION_TEXT_SP
            }
        form.addView(
            attach,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { rightMargin = dp(ATTACH_BUTTON_GAP_DP) })
        prompt =
            EditText(activity).apply {
                setHint(R.string.chat_prompt)
                setTextColor(ink)
                setHintTextColor(secondary)
                textSize = PROMPT_TEXT_SP
                setPadding(
                    dp(PROMPT_HORIZONTAL_PADDING_DP),
                    dp(PROMPT_VERTICAL_PADDING_DP),
                    dp(PROMPT_HORIZONTAL_PADDING_DP),
                    dp(PROMPT_VERTICAL_PADDING_DP))
                background = activity.chatBubbleBackground(Color.WHITE)
                minHeight = dp(TOUCH_TARGET_DP)
                maxLines = PROMPT_MAX_LINES
                inputType =
                    android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                imeOptions = EditorInfo.IME_ACTION_SEND
                filters = arrayOf(InputFilter.LengthFilter(PROMPT_MAX_CHARS))
            }
        send =
            Button(activity).apply {
                setText(R.string.chat_send)
                isAllCaps = false
                textSize = ACTION_TEXT_SP
                minHeight = dp(TOUCH_TARGET_DP)
                minimumWidth = dp(SEND_BUTTON_WIDTH_DP)
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList.valueOf(green)
            }
        form.addView(prompt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        form.addView(
            send,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = dp(SEND_BUTTON_GAP_DP) })
        return form
    }
}
