package com.splitswipe.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.slider.Slider
import com.splitswipe.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var suppressSwitchCallback = false
    private var isDraggingSlider = false

    private val stateListener: (SplitSwipeState) -> Unit = { state ->
        renderState(state)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val isNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !isNight
            isAppearanceLightNavigationBars = !isNight
        }

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val baseTop = binding.contentContainer.paddingTop
        val baseBottom = binding.contentContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.contentContainer.updatePadding(
                top = baseTop + bars.top,
                bottom = baseBottom + bars.bottom
            )
            insets
        }

        SplitSwipeManager.init(applicationContext)

        binding.btnStart.setOnClickListener {
            SplitSwipeManager.startScript(manualAction = true)
        }

        binding.btnStop.setOnClickListener {
            SplitSwipeManager.stopScript()
        }

        binding.btnPermission.setOnClickListener {
            SplitSwipeManager.requestShizukuPermission()
        }

        binding.btnOpenShizuku.setOnClickListener {
            openShizukuApp()
        }

        binding.btnRefresh.setOnClickListener {
            SplitSwipeManager.refreshStatus(allowAutoStart = true)
        }

        binding.switchAutoStart.setOnCheckedChangeListener { _, isChecked ->
            if (!suppressSwitchCallback) {
                SplitSwipeManager.setAutoStartEnabled(isChecked)
            }
        }

        binding.sliderSplit.setLabelFormatter { value -> "${value.toInt()}%" }

        binding.sliderSplit.addOnChangeListener { _, value, _ ->
            renderSplitPreview(value.toInt())
        }

        binding.sliderSplit.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                isDraggingSlider = true
            }

            override fun onStopTrackingTouch(slider: Slider) {
                isDraggingSlider = false
                SplitSwipeManager.setSplitPercent(slider.value.toInt())
            }
        })

        binding.btnResetSplit.setOnClickListener {
            binding.sliderSplit.value = SplitSwipeManager.DEFAULT_SPLIT_PERCENT.toFloat()
            renderSplitPreview(SplitSwipeManager.DEFAULT_SPLIT_PERCENT)
            SplitSwipeManager.setSplitPercent(SplitSwipeManager.DEFAULT_SPLIT_PERCENT)
        }

        renderSplitPreview(SplitSwipeManager.getSplitPercent())
    }

    override fun onStart() {
        super.onStart()
        SplitSwipeManager.addListener(stateListener)
        SplitSwipeManager.refreshStatus(allowAutoStart = true)
    }

    override fun onStop() {
        SplitSwipeManager.removeListener(stateListener)
        super.onStop()
    }

    private fun renderSplitPreview(topPercent: Int) {
        val bottomPercent = 100 - topPercent
        binding.tvSplitTop.text = getString(R.string.split_percent_fmt, topPercent)
        binding.tvSplitBottom.text = getString(R.string.split_percent_fmt, bottomPercent)
        binding.btnResetSplit.visibility =
            if (topPercent == SplitSwipeManager.DEFAULT_SPLIT_PERCENT) View.INVISIBLE else View.VISIBLE
    }

    private fun applyStatusColors(bgRes: Int, strokeRes: Int, fgRes: Int, dotRes: Int) {
        binding.statusCard.setCardBackgroundColor(ContextCompat.getColor(this, bgRes))
        binding.statusCard.strokeColor = ContextCompat.getColor(this, strokeRes)
        binding.tvStatus.setTextColor(ContextCompat.getColor(this, fgRes))
        binding.statusDot.backgroundTintList = ContextCompat.getColorStateList(this, dotRes)
    }

    private fun renderState(state: SplitSwipeState) {
        suppressSwitchCallback = true
        binding.switchAutoStart.isChecked = state.autoStart
        suppressSwitchCallback = false

        if (!isDraggingSlider) {
            val sliderVal = state.splitPercent.toFloat()
            if (binding.sliderSplit.value != sliderVal) {
                binding.sliderSplit.value = sliderVal
            }
            renderSplitPreview(state.splitPercent)
        }

        when (state.status) {
            AppStatus.RUNNING -> {
                binding.tvStatus.text = getString(R.string.status_running)
                binding.tvStatusDetail.text = if (state.pid > 0) {
                    getString(R.string.status_detail_pid, state.pid)
                } else {
                    getString(R.string.status_detail_running)
                }
                applyStatusColors(
                    R.color.status_running_bg,
                    R.color.status_running_stroke,
                    R.color.status_running_fg,
                    R.color.status_running_dot
                )

                binding.controlRow.visibility = View.VISIBLE
                binding.btnStart.isEnabled = false
                binding.btnStart.alpha = 0.35f
                binding.btnStop.isEnabled = true
                binding.btnStop.alpha = 1f
                binding.sliderSplit.isEnabled = true
                binding.btnResetSplit.isEnabled = true
                binding.btnPermission.visibility = View.GONE
                binding.btnOpenShizuku.visibility = View.GONE
            }

            AppStatus.STOPPED -> {
                binding.tvStatus.text = getString(R.string.status_stopped)
                binding.tvStatusDetail.text = state.lastError ?: getString(R.string.status_detail_stopped)
                applyStatusColors(
                    R.color.status_stopped_bg,
                    R.color.status_stopped_stroke,
                    R.color.status_stopped_fg,
                    R.color.status_stopped_dot
                )

                binding.controlRow.visibility = View.VISIBLE
                binding.btnStart.isEnabled = true
                binding.btnStart.alpha = 1f
                binding.btnStop.isEnabled = false
                binding.btnStop.alpha = 0.35f
                binding.sliderSplit.isEnabled = true
                binding.btnResetSplit.isEnabled = true
                binding.btnPermission.visibility = View.GONE
                binding.btnOpenShizuku.visibility = View.GONE
            }

            AppStatus.NO_PERMISSION -> {
                binding.tvStatus.text = getString(R.string.status_no_permission)
                binding.tvStatusDetail.text = getString(R.string.status_detail_no_permission)
                applyStatusColors(
                    R.color.status_warn_bg,
                    R.color.status_warn_stroke,
                    R.color.status_warn_fg,
                    R.color.status_warn_dot
                )

                binding.controlRow.visibility = View.GONE
                binding.sliderSplit.isEnabled = true
                binding.btnResetSplit.isEnabled = true
                binding.btnPermission.visibility = View.VISIBLE
                binding.btnOpenShizuku.visibility = View.GONE
            }

            AppStatus.NO_SHIZUKU -> {
                binding.tvStatus.text = getString(R.string.status_no_shizuku)
                binding.tvStatusDetail.text = state.lastError ?: getString(R.string.status_detail_no_shizuku)
                applyStatusColors(
                    R.color.status_error_bg,
                    R.color.status_error_stroke,
                    R.color.status_error_fg,
                    R.color.status_error_dot
                )

                binding.controlRow.visibility = View.GONE
                binding.sliderSplit.isEnabled = true
                binding.btnResetSplit.isEnabled = true
                binding.btnPermission.visibility = View.GONE
                binding.btnOpenShizuku.visibility = View.VISIBLE
            }

            AppStatus.CHECKING, AppStatus.WORKING -> {
                binding.tvStatus.text = if (state.status == AppStatus.WORKING) {
                    getString(R.string.status_working)
                } else {
                    getString(R.string.status_checking)
                }
                binding.tvStatusDetail.text = getString(R.string.status_detail_wait)
                applyStatusColors(
                    R.color.status_neutral_bg,
                    R.color.status_neutral_stroke,
                    R.color.status_neutral_fg,
                    R.color.status_neutral_dot
                )

                binding.controlRow.visibility = View.VISIBLE
                binding.btnStart.isEnabled = false
                binding.btnStart.alpha = 0.35f
                binding.btnStop.isEnabled = false
                binding.btnStop.alpha = 0.35f
                binding.sliderSplit.isEnabled = false
                binding.btnResetSplit.isEnabled = false
                binding.btnPermission.visibility = View.GONE
                binding.btnOpenShizuku.visibility = View.GONE
            }
        }
    }

    private fun openShizukuApp() {
        val launchIntent = packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
        }
    }

    companion object {
        private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
