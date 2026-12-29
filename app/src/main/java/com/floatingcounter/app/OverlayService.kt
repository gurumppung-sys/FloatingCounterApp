package com.floatingcounter.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 다른 앱 위에 순수 캐릭터 이미지만 띄우고
 * 터치(눌림 애니메이션+카운트), 드래그(이동), 쓰다듬기(좌우 흔들림), 대기 점프를 처리하는 포그라운드 서비스입니다.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.floatingcounter.app.ACTION_START"
        const val ACTION_STOP = "com.floatingcounter.app.ACTION_STOP"

        private const val CHANNEL_ID = "floating_counter_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set

        private val stateListeners = mutableSetOf<(Boolean) -> Unit>()

        fun addStateListener(listener: (Boolean) -> Unit) {
            stateListeners.add(listener)
        }

        fun removeStateListener(listener: (Boolean) -> Unit) {
            stateListeners.remove(listener)
        }

        private fun notifyStateChanged(running: Boolean) {
            isRunning = running
            stateListeners.toList().forEach { it(running) }
        }

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            if (!isRunning) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var notificationManager: NotificationManager
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var characterView: ImageView? = null
    private var characterAnimator: CharacterAnimator? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when {
            CounterStorage.isCountKey(key) -> {
                val latest = CounterStorage.getCount(this)
                characterView?.post { updateNotification(latest) }
            }

            CounterStorage.isImageKey(key) -> {
                characterView?.post {
                    characterView?.let { CharacterImageManager.applyTo(this, it) }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannel()
        CounterStorage.registerListener(this, prefsListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        if (!Settings.canDrawOverlays(this)) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        val currentCount = CounterStorage.getCount(this)
        val notification = buildNotification(currentCount)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (overlayView == null) {
            showOverlay()
        } else {
            characterView?.let { CharacterImageManager.applyTo(this, it) }
        }

        notifyStateChanged(true)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = overlayView ?: return
        val params = layoutParams ?: return
        clampToScreen(params, view)
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: IllegalArgumentException) {
            // 뷰가 이미 제거된 경우 무시
        }
    }

    override fun onDestroy() {
        CounterStorage.unregisterListener(this, prefsListener)
        removeOverlayView()
        notifyStateChanged(false)
        super.onDestroy()
    }

    private fun stopSelfCleanly() {
        removeOverlayView()
        notifyStateChanged(false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    private fun showOverlay() {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_character, null)
        val character = view.findViewById<ImageView>(R.id.overlayCharacter)

        CharacterImageManager.applyTo(this, character)

        val animator = CharacterAnimator(character)
        characterAnimator = animator

        val density = resources.displayMetrics.density
        val savedPos = CounterStorage.getPosition(this)
        val defaultX = (resources.displayMetrics.widthPixels - (140 * density).toInt()).coerceAtLeast(0)
        val defaultY = (resources.displayMetrics.heightPixels * 0.35f).toInt()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedPos?.first ?: defaultX
            y = savedPos?.second ?: defaultY
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val minSwingPx = 9f * density
        val maxPetRadiusPx = 115f * density
        val reversalWindowMs = 600L

        // 터치(카운트), 드래그(이동), 좌우 문지르기(쓰다듬기 흔들림) 처리
        character.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchStartX = 0f
            private var touchStartY = 0f
            private var lastRawX = 0f
            private var lastDirection = 0
            private var strokeAccumX = 0f
            private var reversalCount = 0
            private var lastReversalTime = 0L
            private var isDragging = false
            private var isPetting = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        lastRawX = event.rawX
                        lastDirection = 0
                        strokeAccumX = 0f
                        reversalCount = 0
                        lastReversalTime = event.eventTime
                        isDragging = false
                        isPetting = false

                        animator.onInteractionStart()
                        animator.animatePressDown()
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - touchStartX
                        val dy = event.rawY - touchStartY
                        val stepX = event.rawX - lastRawX
                        lastRawX = event.rawX
                        val distFromStart = hypot(dx.toDouble(), dy.toDouble()).toFloat()

                        // 쓰다듬기(좌우 왕복 문지르기) 감지
                        if (!isPetting && distFromStart <= maxPetRadiusPx) {
                            if (abs(stepX) > 1.5f) {
                                val currentDir = if (stepX > 0f) 1 else -1
                                if (lastDirection == 0) {
                                    lastDirection = currentDir
                                    strokeAccumX = abs(stepX)
                                } else if (currentDir == lastDirection) {
                                    strokeAccumX += abs(stepX)
                                } else if (strokeAccumX >= minSwingPx) {
                                    val elapsed = event.eventTime - lastReversalTime
                                    if (elapsed <= reversalWindowMs || reversalCount == 0) {
                                        reversalCount++
                                    } else {
                                        reversalCount = 1
                                    }
                                    lastReversalTime = event.eventTime
                                    lastDirection = currentDir
                                    strokeAccumX = abs(stepX)

                                    if (reversalCount >= 2) {
                                        isPetting = true
                                        isDragging = false
                                        // 제자리에 부드럽게 고정하고 쓰다듬기 모드로 전환
                                        params.x = startX
                                        params.y = startY
                                        clampToScreen(params, view)
                                        try {
                                            windowManager.updateViewLayout(view, params)
                                        } catch (_: IllegalArgumentException) {
                                            return false
                                        }
                                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            }
                        }

                        if (isPetting) {
                            // 방향이 바뀔 때마다 가벼운 촉각 피드백
                            if (abs(stepX) > 1.5f) {
                                val currentDir = if (stepX > 0f) 1 else -1
                                if (currentDir != lastDirection && strokeAccumX >= minSwingPx) {
                                    lastDirection = currentDir
                                    strokeAccumX = 0f
                                    v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                } else {
                                    strokeAccumX += abs(stepX)
                                }
                            }
                            animator.applyPetTilt(dx)
                            return true
                        }

                        if (!isDragging && distFromStart > touchSlop) {
                            isDragging = true
                            animator.animateDragLift()
                        }

                        if (isDragging) {
                            params.x = startX + dx.toInt()
                            params.y = startY + dy.toInt()
                            clampToScreen(params, view)
                            try {
                                windowManager.updateViewLayout(view, params)
                            } catch (_: IllegalArgumentException) {
                                return false
                            }
                        }
                        return true
                    }

                    MotionEvent.ACTION_UP -> {
                        when {
                            isPetting -> {
                                animator.animatePetFinishWiggle()
                            }

                            isDragging -> {
                                animator.animateTapRelease()
                                CounterStorage.savePosition(this@OverlayService, params.x, params.y)
                            }

                            else -> {
                                animator.animateTapRelease()
                                val newCount = CounterStorage.increment(this@OverlayService)
                                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                updateNotification(newCount)
                            }
                        }

                        isDragging = false
                        isPetting = false
                        animator.onInteractionEnd()
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        if (isPetting) {
                            animator.animatePetFinishWiggle()
                        } else {
                            animator.animateTapRelease()
                        }
                        isDragging = false
                        isPetting = false
                        animator.onInteractionEnd()
                        return true
                    }
                }
                return false
            }
        })

        overlayView = view
        layoutParams = params
        characterView = character

        try {
            windowManager.addView(view, params)
            view.post {
                if (overlayView === view && layoutParams === params) {
                    clampToScreen(params, view)
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: IllegalArgumentException) {
                        // 무시
                    }
                    animator.startIdleJumpLoop(initialDelayMs = 2000L)
                }
            }
        } catch (_: Exception) {
            animator.stopAll()
            characterAnimator = null
            overlayView = null
            stopSelfCleanly()
        }
    }

    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val metrics = resources.displayMetrics
        val viewW = if (view.width > 0) view.width else (136 * metrics.density).toInt()
        val viewH = if (view.height > 0) view.height else (140 * metrics.density).toInt()
        val maxX = (metrics.widthPixels - viewW).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - viewH).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
    }

    private fun removeOverlayView() {
        characterAnimator?.stopAll()
        characterAnimator = null
        val view = overlayView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: IllegalArgumentException) {
            // 이미 제거됨
        }
        overlayView = null
        layoutParams = null
        characterView = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(count: Int): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text, count))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.notification_stop), stopPendingIntent)
            .build()
    }

    private fun updateNotification(count: Int) {
        if (!isRunning) return
        notificationManager.notify(NOTIFICATION_ID, buildNotification(count))
    }
}
