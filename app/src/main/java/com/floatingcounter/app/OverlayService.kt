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
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.hypot

/**
 * 다른 앱 위에 캐릭터 이미지를 띄우고 드래그/터치 카운트/끄기 버튼을 처리하는 포그라운드 서비스입니다.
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
    private var countTextView: TextView? = null
    private var characterView: ImageView? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (CounterStorage.isCountKey(key)) {
            val latest = CounterStorage.getCount(this)
            countTextView?.post {
                countTextView?.text = latest.toString()
                updateNotification(latest)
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
            showOverlay(currentCount)
        } else {
            countTextView?.text = currentCount.toString()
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
    private fun showOverlay(initialCount: Int) {
        val inflater = LayoutInflater.from(this)
        val view = inflater.inflate(R.layout.overlay_character, null)

        val badge = view.findViewById<TextView>(R.id.overlayCountText)
        val character = view.findViewById<ImageView>(R.id.overlayCharacter)
        val closeButton = view.findViewById<ImageButton>(R.id.overlayCloseButton)

        badge.text = initialCount.toString()

        val savedPos = CounterStorage.getPosition(this)
        val density = resources.displayMetrics.density
        val defaultX = (resources.displayMetrics.widthPixels - (124 * density).toInt()).coerceAtLeast(16)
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

        // 캐릭터 터치(카운트 + 애니메이션) 및 드래그(이동) 처리
        character.setOnTouchListener(object : View.OnTouchListener {
            private var startX = 0
            private var startY = 0
            private var touchStartX = 0f
            private var touchStartY = 0f
            private var isDragging = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = params.x
                        startY = params.y
                        touchStartX = event.rawX
                        touchStartY = event.rawY
                        isDragging = false

                        // 살짝 눌리는 애니메이션
                        v.animate().cancel()
                        v.animate()
                            .scaleX(0.86f)
                            .scaleY(0.86f)
                            .setDuration(75L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                        return true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - touchStartX
                        val dy = event.rawY - touchStartY
                        if (!isDragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                            isDragging = true
                            // 드래그 시작 시 살짝 떠오르는 느낌
                            v.animate().cancel()
                            v.animate()
                                .scaleX(1.04f)
                                .scaleY(1.04f)
                                .setDuration(90L)
                                .start()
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
                        // 탄력 있게 원래 크기로 복귀
                        v.animate().cancel()
                        v.animate()
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .setDuration(220L)
                            .setInterpolator(OvershootInterpolator(3.0f))
                            .start()

                        if (isDragging) {
                            CounterStorage.savePosition(this@OverlayService, params.x, params.y)
                        } else {
                            val newCount = CounterStorage.increment(this@OverlayService)
                            badge.text = newCount.toString()
                            animateBadgePop(badge)
                            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                            updateNotification(newCount)
                        }
                        isDragging = false
                        return true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        v.animate().cancel()
                        v.animate()
                            .scaleX(1.0f)
                            .scaleY(1.0f)
                            .setDuration(150L)
                            .start()
                        isDragging = false
                        return true
                    }
                }
                return false
            }
        })

        // 우측 상단 끄기(X) 버튼
        closeButton.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            stopSelfCleanly()
        }

        overlayView = view
        layoutParams = params
        countTextView = badge
        characterView = character

        try {
            windowManager.addView(view, params)
            // 뷰가 처음 그려진 뒤 화면 밖으로 벗어나지 않도록 위치 보정
            view.post {
                if (overlayView === view && layoutParams === params) {
                    clampToScreen(params, view)
                    try {
                        windowManager.updateViewLayout(view, params)
                    } catch (_: IllegalArgumentException) {
                        // 무시
                    }
                }
            }
        } catch (_: Exception) {
            overlayView = null
            stopSelfCleanly()
        }
    }

    private fun animateBadgePop(badge: View) {
        badge.animate().cancel()
        badge.scaleX = 1.0f
        badge.scaleY = 1.0f
        badge.animate()
            .scaleX(1.28f)
            .scaleY(1.28f)
            .setDuration(90L)
            .withEndAction {
                badge.animate()
                    .scaleX(1.0f)
                    .scaleY(1.0f)
                    .setDuration(180L)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .start()
            }
            .start()
    }

    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val metrics = resources.displayMetrics
        val viewW = if (view.width > 0) view.width else (124 * metrics.density).toInt()
        val viewH = if (view.height > 0) view.height else (150 * metrics.density).toInt()
        val maxX = (metrics.widthPixels - viewW).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - viewH).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
    }

    private fun removeOverlayView() {
        val view = overlayView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: IllegalArgumentException) {
            // 이미 제거됨
        }
        overlayView = null
        layoutParams = null
        countTextView = null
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
