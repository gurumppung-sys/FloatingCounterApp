package com.floatingcounter.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.floatingcounter.app.databinding.ActivityMainBinding
import com.google.android.material.slider.Slider
import kotlin.math.abs

/**
 * 권한 안내, 캐릭터 이미지 변경, 크기·점프·흔들림 슬라이더, 랜덤 말풍선 대사 입력을 제공하는 메인 화면입니다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var previewAnimator: CharacterAnimator
    private val mainHandler = Handler(Looper.getMainLooper())
    private val hidePreviewBubbleRunnable = Runnable { hidePreviewBubble() }

    private val pickImageLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@registerForActivityResult
            binding.changeImageButton.isEnabled = false
            Thread {
                val saved = CharacterImageManager.saveFromUri(applicationContext, uri)
                runOnUiThread {
                    binding.changeImageButton.isEnabled = true
                    if (saved) {
                        applyCharacterPreview()
                        Toast.makeText(this, R.string.image_changed_toast, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, R.string.image_change_failed_toast, Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

    private val overlayPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            refreshUi()
            if (Settings.canDrawOverlays(this)) {
                requestNotificationThenStartOverlay()
            } else {
                Toast.makeText(this, R.string.permission_needed_toast, Toast.LENGTH_SHORT).show()
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            OverlayService.start(this)
            refreshUi()
        }

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            CounterStorage.isCountKey(key) -> {
                runOnUiThread {
                    binding.countText.text = CounterStorage.getCount(this).toString()
                }
            }

            CounterStorage.isImageKey(key) -> {
                runOnUiThread { applyCharacterPreview() }
            }
        }
    }

    private val serviceStateListener: (Boolean) -> Unit = {
        runOnUiThread { refreshUi() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        previewAnimator = CharacterAnimator(binding.previewCharacter)

        // 상태바 및 하단 내비게이션바 영역 안전 패딩 적용
        val basePaddingTop = binding.rootScroll.paddingTop
        val basePaddingBottom = binding.rootScroll.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(
                view.paddingLeft,
                basePaddingTop + bars.top,
                view.paddingRight,
                basePaddingBottom + bars.bottom
            )
            insets
        }

        // 미리보기 캐릭터: 톡 터치하면 카운트 +1, 좌우로 쓰다듬으면 흔들림!
        val petThresholdPx = 12f * resources.displayMetrics.density
        binding.previewCharacter.setOnTouchListener(object : View.OnTouchListener {
            private var startRawX = 0f
            private var lastRawX = 0f
            private var lastDir = 0
            private var isPetting = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = event.rawX
                        lastRawX = event.rawX
                        lastDir = 0
                        isPetting = false
                        previewAnimator.onInteractionStart()
                        previewAnimator.animatePressDown()
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - startRawX
                        val stepX = event.rawX - lastRawX
                        lastRawX = event.rawX

                        if (!isPetting && abs(dx) >= petThresholdPx) {
                            isPetting = true
                            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }

                        if (isPetting) {
                            if (abs(stepX) > 2f) {
                                val dir = if (stepX > 0f) 1 else -1
                                if (lastDir != 0 && dir != lastDir) {
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                lastDir = dir
                            }
                            previewAnimator.applyPetTilt(dx)
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        if (isPetting) {
                            previewAnimator.animatePetFinishWiggle()
                        } else {
                            previewAnimator.animateTapRelease()
                            val next = CounterStorage.increment(this@MainActivity)
                            binding.countText.text = next.toString()
                            animateCountPop()
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        }
                        isPetting = false
                        previewAnimator.onInteractionEnd()
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        if (isPetting) {
                            previewAnimator.animatePetFinishWiggle()
                        } else {
                            previewAnimator.animateTapRelease()
                        }
                        isPetting = false
                        previewAnimator.onInteractionEnd()
                        return true
                    }
                }
                return false
            }
        })

        binding.changeImageButton.setOnClickListener {
            pickImageLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        }

        binding.resetImageButton.setOnClickListener {
            CharacterImageManager.clearCustomImage(this)
            applyCharacterPreview()
            Toast.makeText(this, R.string.image_reset_toast, Toast.LENGTH_SHORT).show()
        }

        setupSliders()
        setupSpeechSection()

        binding.primaryButton.setOnClickListener {
            when {
                !Settings.canDrawOverlays(this) -> openOverlayPermissionSettings()
                OverlayService.isRunning -> {
                    OverlayService.stop(this)
                    refreshUi()
                }
                else -> requestNotificationThenStartOverlay()
            }
        }

        binding.resetButton.setOnClickListener {
            showResetConfirmDialog()
        }

        applyCharacterPreview()
        applyPreviewSettings()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        CounterStorage.registerListener(this, prefsListener)
        OverlayService.addStateListener(serviceStateListener)
        applyCharacterPreview()
        applyPreviewSettings()
        refreshUi()
        previewAnimator.startIdleJumpLoop(initialDelayMs = 1800L)
    }

    override fun onPause() {
        mainHandler.removeCallbacks(hidePreviewBubbleRunnable)
        previewAnimator.stopAll()
        CounterStorage.unregisterListener(this, prefsListener)
        OverlayService.removeStateListener(serviceStateListener)
        super.onPause()
    }

    private fun setupSliders() {
        val sizeDp = CounterStorage.getCharacterSizeDp(this)
        val jumpInterval = CounterStorage.getJumpIntervalSec(this)
        val jumpHeight = CounterStorage.getJumpHeightDp(this)
        val petStrength = CounterStorage.getPetStrengthPct(this)

        binding.sizeSlider.value = sizeDp.toFloat()
        binding.jumpIntervalSlider.value = jumpInterval.toFloat()
        binding.jumpHeightSlider.value = jumpHeight.toFloat()
        binding.petStrengthSlider.value = petStrength.toFloat()

        updateSliderLabels(sizeDp, jumpInterval, jumpHeight, petStrength)

        binding.sizeSlider.addOnChangeListener { _, value, fromUser ->
            val v = value.toInt()
            binding.sizeValueText.text = getString(R.string.value_dp, v)
            if (fromUser) {
                CounterStorage.setCharacterSizeDp(this, v)
                applyPreviewCharacterSize(v)
            }
        }

        binding.jumpIntervalSlider.addOnChangeListener { _, value, fromUser ->
            val v = value.toInt()
            binding.jumpIntervalValueText.text = getString(R.string.value_seconds, v)
            if (fromUser) {
                CounterStorage.setJumpIntervalSec(this, v)
                applyPreviewAnimatorConfig(rescheduleNow = true)
            }
        }

        binding.jumpHeightSlider.addOnChangeListener { _, value, fromUser ->
            val v = value.toInt()
            binding.jumpHeightValueText.text =
                if (v == 0) getString(R.string.value_off) else getString(R.string.value_dp, v)
            if (fromUser) {
                CounterStorage.setJumpHeightDp(this, v)
                applyPreviewAnimatorConfig(rescheduleNow = false)
            }
        }
        binding.jumpHeightSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                applyPreviewAnimatorConfig(rescheduleNow = false)
                previewAnimator.previewJumpOnce()
            }
        })

        binding.petStrengthSlider.addOnChangeListener { _, value, fromUser ->
            val v = value.toInt()
            binding.petStrengthValueText.text = getString(R.string.value_percent, v)
            if (fromUser) {
                CounterStorage.setPetStrengthPct(this, v)
                applyPreviewAnimatorConfig(rescheduleNow = false)
            }
        }
    }

    private fun setupSpeechSection() {
        binding.speechSwitch.isChecked = CounterStorage.isSpeechEnabled(this)
        binding.speechLinesInput.setText(CounterStorage.getSpeechLinesRaw(this))
        updateSpeechCountLabel()

        binding.speechSwitch.setOnCheckedChangeListener { _, isChecked ->
            CounterStorage.setSpeechEnabled(this, isChecked)
        }

        binding.saveSpeechButton.setOnClickListener {
            val raw = binding.speechLinesInput.text?.toString() ?: ""
            CounterStorage.setSpeechLinesRaw(this, raw)
            binding.speechLinesInput.setText(CounterStorage.getSpeechLinesRaw(this))
            updateSpeechCountLabel()

            val count = CounterStorage.getSpeechLines(this).size
            if (count > 0) {
                Toast.makeText(this, getString(R.string.speech_saved_toast, count), Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, R.string.speech_cleared_toast, Toast.LENGTH_SHORT).show()
            }
        }

        binding.previewSpeechButton.setOnClickListener {
            val inputLines = (binding.speechLinesInput.text?.toString() ?: "")
                .lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (inputLines.isEmpty()) {
                Toast.makeText(this, R.string.speech_empty_preview_toast, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showPreviewBubble(inputLines.random())
            binding.rootScroll.smoothScrollTo(0, 0)
        }
    }

    private fun updateSpeechCountLabel() {
        val count = CounterStorage.getSpeechLines(this).size
        binding.speechCountText.text = getString(R.string.speech_count_label, count)
    }

    private fun showPreviewBubble(text: String) {
        val bubble = binding.previewSpeechBubble
        mainHandler.removeCallbacks(hidePreviewBubbleRunnable)
        bubble.text = text
        bubble.visibility = View.VISIBLE
        bubble.animate().cancel()
        bubble.alpha = 0f
        bubble.scaleX = 0.72f
        bubble.scaleY = 0.72f
        bubble.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(2.0f))
            .start()
        mainHandler.postDelayed(hidePreviewBubbleRunnable, 3500L)
    }

    private fun hidePreviewBubble() {
        val bubble = binding.previewSpeechBubble
        bubble.animate().cancel()
        bubble.animate()
            .alpha(0f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { bubble.visibility = View.GONE }
            .start()
    }

    private fun updateSliderLabels(
        sizeDp: Int,
        jumpInterval: Int,
        jumpHeight: Int,
        petStrength: Int
    ) {
        binding.sizeValueText.text = getString(R.string.value_dp, sizeDp)
        binding.jumpIntervalValueText.text = getString(R.string.value_seconds, jumpInterval)
        binding.jumpHeightValueText.text =
            if (jumpHeight == 0) getString(R.string.value_off) else getString(R.string.value_dp, jumpHeight)
        binding.petStrengthValueText.text = getString(R.string.value_percent, petStrength)
    }

    private fun applyPreviewSettings() {
        applyPreviewCharacterSize(CounterStorage.getCharacterSizeDp(this))
        applyPreviewAnimatorConfig(rescheduleNow = false)
    }

    private fun applyPreviewCharacterSize(sizeDp: Int) {
        val density = resources.displayMetrics.density
        // 메인 화면 카드 안에서 깔끔하게 보이도록 미리보기 크기를 48~220dp로 반영
        val previewDp = sizeDp.coerceIn(48, 220)
        val sizePx = (previewDp * density).toInt()
        val lp = binding.previewCharacter.layoutParams
        lp.width = sizePx
        lp.height = sizePx
        binding.previewCharacter.layoutParams = lp
    }

    private fun applyPreviewAnimatorConfig(rescheduleNow: Boolean) {
        previewAnimator.updateConfig(
            jumpIntervalSec = CounterStorage.getJumpIntervalSec(this),
            jumpHeightDp = CounterStorage.getJumpHeightDp(this),
            petStrengthPct = CounterStorage.getPetStrengthPct(this),
            rescheduleNow = rescheduleNow
        )
    }

    private fun applyCharacterPreview() {
        CharacterImageManager.applyTo(this, binding.previewCharacter)
        binding.resetImageButton.visibility =
            if (CharacterImageManager.hasCustomImage(this)) View.VISIBLE else View.GONE
    }

    private fun refreshUi() {
        val count = CounterStorage.getCount(this)
        binding.countText.text = count.toString()

        val hasPermission = Settings.canDrawOverlays(this)
        val running = OverlayService.isRunning

        when {
            !hasPermission -> {
                binding.statusPill.setBackgroundResource(R.drawable.bg_status_pill_off)
                binding.statusPill.setTextColor(ContextCompat.getColor(this, R.color.status_off_text))
                binding.statusPill.setText(R.string.status_no_permission)
                binding.primaryButton.setText(R.string.btn_grant_permission)
                binding.primaryButton.backgroundTintList =
                    ContextCompat.getColorStateList(this, R.color.primary_coral)
            }

            running -> {
                binding.statusPill.setBackgroundResource(R.drawable.bg_status_pill_on)
                binding.statusPill.setTextColor(ContextCompat.getColor(this, R.color.accent_mint))
                binding.statusPill.setText(R.string.status_running)
                binding.primaryButton.setText(R.string.btn_stop_overlay)
                binding.primaryButton.backgroundTintList =
                    ContextCompat.getColorStateList(this, R.color.text_primary)
            }

            else -> {
                binding.statusPill.setBackgroundResource(R.drawable.bg_status_pill_off)
                binding.statusPill.setTextColor(ContextCompat.getColor(this, R.color.status_off_text))
                binding.statusPill.setText(R.string.status_stopped)
                binding.primaryButton.setText(R.string.btn_start_overlay)
                binding.primaryButton.backgroundTintList =
                    ContextCompat.getColorStateList(this, R.color.primary_coral)
            }
        }
    }

    private fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        overlayPermissionLauncher.launch(intent)
    }

    private fun requestNotificationThenStartOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        OverlayService.start(this)
        refreshUi()
    }

    private fun showResetConfirmDialog() {
        val current = CounterStorage.getCount(this)
        AlertDialog.Builder(this)
            .setTitle(R.string.reset_dialog_title)
            .setMessage(getString(R.string.reset_dialog_message, current))
            .setNegativeButton(R.string.reset_dialog_cancel, null)
            .setPositiveButton(R.string.reset_dialog_confirm) { _, _ ->
                CounterStorage.reset(this)
                binding.countText.text = "0"
                Toast.makeText(this, R.string.reset_done_toast, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun animateCountPop() {
        binding.countText.animate().cancel()
        binding.countText.scaleX = 1.0f
        binding.countText.scaleY = 1.0f
        binding.countText.animate()
            .scaleX(1.18f)
            .scaleY(1.18f)
            .setDuration(85L)
            .withEndAction {
                binding.countText.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(170L)
                    .setInterpolator(OvershootInterpolator(2.0f))
                    .start()
            }
            .start()
    }
}
