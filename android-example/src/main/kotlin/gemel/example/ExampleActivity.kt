package gemel.example

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val VALIDATION_TOTAL_TIMEOUT_MS = 480_000L
private const val VALIDATION_STATUS_INTERVAL_MS = 500L
private const val VALIDATION_TITLE_SP = 24f
private const val VALIDATION_BODY_SP = 15f
private const val VALIDATION_REPORT_SP = 14f
private const val INSTRUCTIONS_TOP_DP = 6
private const val INSTRUCTIONS_BOTTOM_DP = 8
private const val CURRENT_CASE_PADDING_DP = 5
private const val REPORT_TOP_DP = 8
private const val PANEL_SIDE_DP = 16
private const val PANEL_TOP_DP = 12
private const val LIVE_CHECK_TIMEOUT_MS = 80_000L
private const val LOCAL_CHECK_TIMEOUT_MS = 20_000L
private const val MAX_INTERRUPTION_MESSAGE_CHARS = 180

class ExampleActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var output: TextView
    private lateinit var local: Button
    private lateinit var live: Button
    private lateinit var save: Button
    private lateinit var copy: Button
    private lateinit var cancel: Button
    private lateinit var current: TextView
    private val clock = Handler(Looper.getMainLooper())
    private var suite: ValidationSuite? = null
    private var runActive = false
    private var abortReason: String? = null
    private var currentName = ""
    private var runAt = 0L
    private var caseAt = 0L
    private var caseLimitMs = 0L
    private val tick =
        object : Runnable {
            override fun run() {
                if (!runActive || abortReason != null || isDestroyed) return
                val now = SystemClock.elapsedRealtime()
                val caseMs = now - caseAt
                when {
                    now - runAt >= VALIDATION_TOTAL_TIMEOUT_MS ->
                        stopChecks(getString(R.string.validation_run_deadline))
                    currentName.isNotEmpty() && caseMs >= caseLimitMs ->
                        stopChecks(
                            getString(R.string.validation_step_deadline, TimeUnit.MILLISECONDS.toSeconds(caseLimitMs)))
                    else -> {
                        if (currentName.isNotEmpty())
                            current.text =
                                getString(
                                    R.string.validation_elapsed,
                                    currentName,
                                    TimeUnit.MILLISECONDS.toSeconds(caseMs),
                                    TimeUnit.MILLISECONDS.toSeconds(caseLimitMs))
                        clock.postDelayed(this, VALIDATION_STATUS_INTERVAL_MS)
                    }
                }
            }
        }
    private var exported = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = diagnosticsRoot()
        val heading = diagnosticHeading(this)
        val instructions =
            TextView(this).apply {
                text = getString(R.string.instructions)
                textSize = VALIDATION_BODY_SP
                setPadding(0, dp(INSTRUCTIONS_TOP_DP), 0, dp(INSTRUCTIONS_BOTTOM_DP))
            }
        local = Button(this).apply { text = getString(R.string.button_local) }
        live = Button(this).apply { text = getString(R.string.button_live) }
        cancel =
            Button(this).apply {
                text = getString(R.string.button_cancel)
                isEnabled = false
            }
        current =
            TextView(this).apply {
                visibility = View.GONE
                textSize = VALIDATION_BODY_SP
                setPadding(0, dp(CURRENT_CASE_PADDING_DP), 0, dp(CURRENT_CASE_PADDING_DP))
            }
        save =
            Button(this).apply {
                text = getString(R.string.button_save)
                isEnabled = false
            }
        copy =
            Button(this).apply {
                text = getString(R.string.button_copy)
                isEnabled = false
            }
        output =
            TextView(this).apply {
                text = savedInstanceState?.getString("report") ?: getString(R.string.not_run)
                textSize = VALIDATION_REPORT_SP
                setTextIsSelectable(true)
                setPadding(0, dp(REPORT_TOP_DP), 0, 0)
            }
        if (savedInstanceState?.getBoolean("started") == true) output.append(getString(R.string.state_recreated))
        val existing = savedInstanceState?.getString("report") != null
        save.isEnabled = existing
        copy.isEnabled = existing
        listOf(heading, instructions, local, live, cancel, current, save, copy, output).forEach { root.addView(it) }
        setContentView(
            ScrollView(this).apply {
                isFillViewport = true
                addView(root)
            })
        bindControls()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun diagnosticsRoot(): LinearLayout {
        val root =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(PANEL_SIDE_DP), dp(PANEL_TOP_DP), dp(PANEL_SIDE_DP), dp(PANEL_SIDE_DP))
                setOnApplyWindowInsetsListener { _, insets ->
                    @Suppress("DEPRECATION")
                    setPadding(
                        dp(PANEL_SIDE_DP) + insets.systemWindowInsetLeft,
                        dp(PANEL_TOP_DP) + insets.systemWindowInsetTop,
                        dp(PANEL_SIDE_DP) + insets.systemWindowInsetRight,
                        dp(PANEL_SIDE_DP) + insets.systemWindowInsetBottom)
                    insets
                }
            }
        return root
    }

    private fun bindControls() {
        local.setOnClickListener { runChecks(false) }
        live.setOnClickListener { runChecks(true) }
        cancel.setOnClickListener { stopChecks(getString(R.string.validation_user_cancel)) }
        save.setOnClickListener {
            exported = output.text.toString()
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "gemel-validation.txt")
                },
                EXPORT_REQUEST)
        }
        copy.setOnClickListener {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), output.text.toString()))
            Toast.makeText(this, R.string.report_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private fun runChecks(allowNetwork: Boolean) {
        val library = assets.open("library-identity.txt").bufferedReader().use { it.readText().trim() }
        output.text = getString(R.string.report_header, Build.VERSION.SDK_INT, Instant.now().toString(), library)
        runActive = true
        abortReason = null
        currentName = ""
        runAt = SystemClock.elapsedRealtime()
        local.isEnabled = false
        live.isEnabled = false
        cancel.isEnabled = true
        save.isEnabled = true
        copy.isEnabled = true
        current.visibility = View.VISIBLE
        current.setText(R.string.validation_starting)
        clock.post(tick)
        fun emit(line: String) {
            runOnUiThread { if (!isDestroyed && abortReason == null) output.append("$line\n") }
        }
        val runner =
            ValidationSuite({ name -> assets.open("validation-inputs/$name").use { it.readBytes() } }, ::emit) {
                name,
                remote ->
                val began = SystemClock.elapsedRealtime()
                runOnUiThread {
                    if (!isDestroyed && abortReason == null) {
                        currentName = name
                        caseAt = began
                        caseLimitMs = if (remote) LIVE_CHECK_TIMEOUT_MS else LOCAL_CHECK_TIMEOUT_MS
                        current.text =
                            getString(
                                R.string.validation_elapsed, name, 0L, TimeUnit.MILLISECONDS.toSeconds(caseLimitMs))
                    }
                }
            }
        suite = runner
        executor.submit {
            try {
                runner.run(allowNetwork)
            } catch (_: InterruptedException) {} catch (e: Exception) {
                emit(
                    getString(
                        R.string.report_interrupted,
                        e.javaClass.simpleName,
                        e.message.orEmpty().take(MAX_INTERRUPTION_MESSAGE_CHARS)))
            } finally {
                runOnUiThread {
                    if (!isDestroyed) {
                        clock.removeCallbacks(tick)
                        runActive = false
                        suite = null
                        local.isEnabled = true
                        live.isEnabled = true
                        cancel.isEnabled = false
                        current.setText(
                            if (abortReason == null) R.string.validation_finished else R.string.validation_partial)
                    }
                }
            }
        }
    }

    private fun stopChecks(reason: String) {
        if (!runActive || abortReason != null) return
        abortReason = reason
        cancel.isEnabled = false
        clock.removeCallbacks(tick)
        val name = currentName.ifEmpty { getString(R.string.validation_starting) }
        output.append(getString(R.string.validation_stopped_line, name, reason))
        current.setText(R.string.validation_stopping)
        val runner = suite ?: return
        runner.signalCancel()
        Thread({ runCatching { runner.disconnectCancelledHttp() } }, "gemel-validation-cancel").apply {
            isDaemon = true
            start()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (save.isEnabled || runActive) outState.putString("report", output.text.toString())
        outState.putString("export", exported)
        outState.putBoolean("started", runActive)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        exported = savedInstanceState.getString("export").orEmpty()
    }

    @Deprecated("The platform callback avoids adding AndroidX just for file export.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != EXPORT_REQUEST || resultCode != RESULT_OK) return
        val snapshot = exported
        executor.submit {
            val result = runCatching {
                checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter(Charsets.UTF_8).use {
                    it.write(snapshot)
                }
            }
            runOnUiThread {
                if (!isDestroyed)
                    Toast.makeText(
                            this,
                            if (result.isSuccess) R.string.report_saved else R.string.report_write_failed,
                            Toast.LENGTH_LONG)
                        .show()
            }
        }
    }

    override fun onDestroy() {
        clock.removeCallbacks(tick)
        suite?.signalCancel()
        executor.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val EXPORT_REQUEST = 101
    }
}

private fun diagnosticHeading(activity: Activity): TextView =
    TextView(activity).apply {
        text = activity.getString(R.string.diagnostic_title)
        textSize = VALIDATION_TITLE_SP
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) isAccessibilityHeading = true
    }
