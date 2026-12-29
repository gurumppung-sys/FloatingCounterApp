package com.floatingcounter.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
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
import kotlin.math.abs

/**
 * 권한 안내, 캐릭터 이미지 변경, 캐릭터 켜기/끄기, 저장된 숫자 확인 및 초기화를 제공하는 메인 화면입니다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var previewAnimator: CharacterAnimator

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
            // 알림 권한을 거부해도 캐릭터 오버레이는 정상 동작합니다.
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
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        CounterStorage.registerListener(this, prefsListener)
        OverlayService.addStateListener(serviceStateListener)
        applyCharacterPreview()
        refreshUi()
        previewAnimator.startIdleJumpLoop(initialDelayMs = 1800L)
    }

    override fun onPause() {
        previewAnimator.stopAll()
        CounterStorage.unregisterListener(this, prefsListener)
        OverlayService.removeStateListener(serviceStateListener)
        super.onPause()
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
