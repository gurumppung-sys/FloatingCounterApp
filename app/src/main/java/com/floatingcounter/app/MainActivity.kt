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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.floatingcounter.app.databinding.ActivityMainBinding

/**
 * 권한 안내, 캐릭터 켜기/끄기, 저장된 숫자 확인 및 초기화를 제공하는 메인 화면입니다.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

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
        if (CounterStorage.isCountKey(key)) {
            runOnUiThread {
                binding.countText.text = CounterStorage.getCount(this).toString()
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

        // 메인 화면의 캐릭터 미리보기를 눌러도 눌림 애니메이션과 함께 숫자가 올라갑니다.
        binding.previewCharacter.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(0.88f)
                        .scaleY(0.88f)
                        .setDuration(75L)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                    true
                }

                MotionEvent.ACTION_UP -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(220L)
                        .setInterpolator(OvershootInterpolator(3.0f))
                        .start()

                    val next = CounterStorage.increment(this)
                    binding.countText.text = next.toString()
                    animateCountPop()
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    v.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(150L)
                        .start()
                    true
                }

                else -> false
            }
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

        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        CounterStorage.registerListener(this, prefsListener)
        OverlayService.addStateListener(serviceStateListener)
        refreshUi()
    }

    override fun onPause() {
        CounterStorage.unregisterListener(this, prefsListener)
        OverlayService.removeStateListener(serviceStateListener)
        super.onPause()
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
