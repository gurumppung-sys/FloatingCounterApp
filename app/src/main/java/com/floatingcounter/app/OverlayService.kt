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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
import android.widget.ImageView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * 다른 앱 위에 순수 캐릭터 이미지만 띄우고
 * 터치(눌림 애니메이션+카운트), 드래그(이동), 쓰다듬기(강도 조절 좌우 흔들림),
 * 대기 점프(주기·높이 조절), 크기 조절, 1분에 2회 랜덤 말풍선을 처리하는 포그라운드 서비스입니다.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.floatingcounter.app.ACTION_START"
        const val ACTION_STOP = "com.floatingcounter.app.ACTION_STOP"

        private const val CHANNEL_ID = "floating_counter_channel"
        private const val NOTIFICATION_ID = 1001

        // 1분에 2번 랜덤 표시: 30초 슬롯마다 랜덤한 시점에 1회씩 표시
        private const val SPEECH_SLOT_MS = 30_000L
        private const val SPEECH_DISPLAY_MS = 3_800L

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
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var characterView: ImageView? = null
    private var characterAnimator: CharacterAnimator? = null

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleTextView: TextView? = null
    private var isBubbleShowing = false
    private var lastSpeechLine: String? = null
    private var currentSlotOffsetMs: Long = 0L

    private val showSpeechRunnable = Runnable { showRandomSpeechBubble() }
    private val hideSpeechRunnable = Runnable { hideSpeechBubble(scheduleNext = true) }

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

            CounterStorage.isSettingsKey(key) -> {
                characterView?.post { applyLiveSettings() }
            }

            CounterStorage.isSpeechKey(key) -> {
                characterView?.post { restartSpeechScheduler(quickFirst = true) }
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
            applyLiveSettings()
            restartSpeechScheduler(quickFirst = false)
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
            // 무시
        }
        if (isBubbleShowing) {
            positionBubbleRelativeToCharacter()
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

        overlayView = view
        characterView = character

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        layoutParams = params

        applySizingAndPadding(view, character, animator, rescheduleJump = false)

        val density = resources.displayMetrics.density
        val savedPos = CounterStorage.getPosition(this)
        val estimatedW = expectedOverlayWidthPx()
        val defaultX = (resources.displayMetrics.widthPixels - estimatedW - (8 * density).toInt()).coerceAtLeast(0)
        val defaultY = (resources.displayMetrics.heightPixels * 0.35f).toInt()
        params.x = savedPos?.first ?: defaultX
        params.y = savedPos?.second ?: defaultY

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val minSwingPx = 9f * density
        val maxPetRadiusPx = 120f * density
        val reversalWindowMs = 600L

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
                                        params.x = startX
                                        params.y = startY
                                        clampToScreen(params, view)
                                        try {
                                            windowManager.updateViewLayout(view, params)
                                        } catch (_: IllegalArgumentException) {
                                            return false
                                        }
                                        if (isBubbleShowing) {
                                            positionBubbleRelativeToCharacter()
                                        }
                                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            }
                        }

                        if (isPetting) {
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
                            if (isBubbleShowing) {
                                positionBubbleRelativeToCharacter()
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
                    animator.startIdleJumpLoop()
                    restartSpeechScheduler(quickFirst = true)
                }
            }
        } catch (_: Exception) {
            animator.stopAll()
            characterAnimator = null
            overlayView = null
            stopSelfCleanly()
        }
    }

    private fun applyLiveSettings() {
        val view = overlayView ?: return
        val character = characterView ?: return
        val animator = characterAnimator ?: return
        val params = layoutParams ?: return

        applySizingAndPadding(view, character, animator, rescheduleJump = true)
        view.post {
            if (overlayView === view && layoutParams === params) {
                clampToScreen(params, view)
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: IllegalArgumentException) {
                    // 무시
                }
                if (isBubbleShowing) {
                    positionBubbleRelativeToCharacter()
                }
            }
        }
    }

    private fun applySizingAndPadding(
        rootView: View,
        character: ImageView,
        animator: CharacterAnimator,
        rescheduleJump: Boolean
    ) {
        val density = resources.displayMetrics.density
        val sizeDp = CounterStorage.getCharacterSizeDp(this)
        val jumpIntervalSec = CounterStorage.getJumpIntervalSec(this)
        val jumpHeightDp = CounterStorage.getJumpHeightDp(this)
        val petStrengthPct = CounterStorage.getPetStrengthPct(this)

        animator.updateConfig(
            jumpIntervalSec = jumpIntervalSec,
            jumpHeightDp = jumpHeightDp,
            petStrengthPct = petStrengthPct,
            rescheduleNow = rescheduleJump
        )

        val sizePx = (sizeDp * density).toInt()
        val lp = character.layoutParams
        lp.width = sizePx
        lp.height = sizePx
        character.layoutParams = lp

        // 점프 높이 및 흔들림 각도에 따라 잘리지 않도록 투명 여백 동적 확보
        val maxAngleRad = Math.toRadians((18.0 * petStrengthPct / 100.0).coerceAtMost(40.0))
        val swayExtraPx = (sizePx * 0.5f * sin(maxAngleRad) + 8f * density * (petStrengthPct / 100f)).toInt()
        val sidePad = swayExtraPx.coerceIn((16 * density).toInt(), (56 * density).toInt())
        val topPad = ((jumpHeightDp + 14) * density).toInt()
        val bottomPad = (10 * density).toInt()

        rootView.setPadding(sidePad, topPad, sidePad, bottomPad)
        rootView.requestLayout()
    }

    private fun expectedOverlayWidthPx(): Int {
        val density = resources.displayMetrics.density
        val sizePx = (CounterStorage.getCharacterSizeDp(this) * density).toInt()
        return sizePx + (40 * density).toInt()
    }

    private fun clampToScreen(params: WindowManager.LayoutParams, view: View) {
        val metrics = resources.displayMetrics
        val density = metrics.density
        val sizePx = (CounterStorage.getCharacterSizeDp(this) * density).toInt()
        val viewW = if (view.width > 0) view.width else sizePx + view.paddingLeft + view.paddingRight
        val viewH = if (view.height > 0) view.height else sizePx + view.paddingTop + view.paddingBottom
        val maxX = (metrics.widthPixels - viewW).coerceAtLeast(0)
        val maxY = (metrics.heightPixels - viewH).coerceAtLeast(0)
        params.x = params.x.coerceIn(0, maxX)
        params.y = params.y.coerceIn(0, maxY)
    }

    // ---- 말풍선 스케줄러 (1분에 2회 = 30초 슬롯마다 1회 랜덤 표시) ----

    private fun restartSpeechScheduler(quickFirst: Boolean) {
        mainHandler.removeCallbacks(showSpeechRunnable)
        mainHandler.removeCallbacks(hideSpeechRunnable)

        val enabled = CounterStorage.isSpeechEnabled(this)
        val lines = CounterStorage.getSpeechLines(this)
        if (!enabled || lines.isEmpty() || overlayView == null) {
            hideSpeechBubble(scheduleNext = false)
            return
        }

        val initialOffset = if (quickFirst) {
            Random.nextLong(2_500L, 8_500L)
        } else {
            Random.nextLong(1_500L, 24_000L)
        }
        currentSlotOffsetMs = initialOffset
        mainHandler.postDelayed(showSpeechRunnable, initialOffset)
    }

    @SuppressLint("InflateParams")
    private fun showRandomSpeechBubble() {
        val lines = CounterStorage.getSpeechLines(this)
        if (!CounterStorage.isSpeechEnabled(this) || lines.isEmpty() || overlayView == null) {
            hideSpeechBubble(scheduleNext = false)
            return
        }

        val candidates = if (lines.size > 1 && lastSpeechLine != null) {
            lines.filter { it != lastSpeechLine }
        } else {
            lines
        }
        val text = candidates.random()
        lastSpeechLine = text

        if (bubbleView == null) {
            val view = LayoutInflater.from(this).inflate(R.layout.overlay_speech_bubble, null)
            val textView = view.findViewById<TextView>(R.id.speechBubbleText)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            bubbleView = view
            bubbleTextView = textView
            bubbleParams = params
            try {
                windowManager.addView(view, params)
            } catch (_: Exception) {
                bubbleView = null
                bubbleTextView = null
                bubbleParams = null
                return
            }
        }

        val bView = bubbleView ?: return
        val bText = bubbleTextView ?: return
        bText.text = text
        bView.visibility = View.VISIBLE
        isBubbleShowing = true

        // 텍스트 길이에 맞게 측정 후 캐릭터 바로 위(또는 공간 부족 시 아래)에 배치
        positionBubbleRelativeToCharacter()

        bText.animate().cancel()
        bText.alpha = 0f
        bText.scaleX = 0.72f
        bText.scaleY = 0.72f
        bText.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(2.0f))
            .start()

        mainHandler.removeCallbacks(hideSpeechRunnable)
        mainHandler.postDelayed(hideSpeechRunnable, SPEECH_DISPLAY_MS)
    }

    private fun hideSpeechBubble(scheduleNext: Boolean) {
        mainHandler.removeCallbacks(hideSpeechRunnable)
        val bText = bubbleTextView
        val bView = bubbleView

        if (bText != null && bView != null && isBubbleShowing) {
            isBubbleShowing = false
            bText.animate().cancel()
            bText.animate()
                .alpha(0f)
                .scaleX(0.85f)
                .scaleY(0.85f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (!isBubbleShowing) {
                        bView.visibility = View.GONE
                    }
                }
                .start()
        } else {
            isBubbleShowing = false
            bView?.visibility = View.GONE
        }

        if (scheduleNext && CounterStorage.isSpeechEnabled(this) && CounterStorage.getSpeechLines(this).isNotEmpty()) {
            // 현재 30초 슬롯의 남은 시간 + 다음 30초 슬롯의 랜덤 시점
            val remainingInSlot = (SPEECH_SLOT_MS - currentSlotOffsetMs - SPEECH_DISPLAY_MS).coerceAtLeast(1_000L)
            val nextOffset = Random.nextLong(1_500L, 24_000L)
            currentSlotOffsetMs = nextOffset
            mainHandler.removeCallbacks(showSpeechRunnable)
            mainHandler.postDelayed(showSpeechRunnable, remainingInSlot + nextOffset)
        }
    }

    private fun positionBubbleRelativeToCharacter() {
        val oView = overlayView ?: return
        val oParams = layoutParams ?: return
        val bView = bubbleView ?: return
        val bParams = bubbleParams ?: return

        val metrics = resources.displayMetrics
        val density = metrics.density

        val maxWSpec = View.MeasureSpec.makeMeasureSpec(metrics.widthPixels - (24 * density).toInt(), View.MeasureSpec.AT_MOST)
        val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        bView.measure(maxWSpec, hSpec)
        val bubbleW = bView.measuredWidth
        val bubbleH = bView.measuredHeight

        val charTop = oParams.y + oView.paddingTop
        val charCenterX = oParams.x + oView.paddingLeft + ((characterView?.width ?: 0) / 2)
        val charBottom = charTop + (characterView?.height ?: 0)

        val desiredX = (charCenterX - bubbleW / 2)
            .coerceIn((8 * density).toInt(), (metrics.widthPixels - bubbleW - (8 * density).toInt()).coerceAtLeast(0))

        val gapPx = (6 * density).toInt()
        val aboveY = charTop - bubbleH - gapPx
        val desiredY = if (aboveY >= (24 * density).toInt()) {
            aboveY
        } else {
            // 화면 맨 위 근처에서는 캐릭터 아래로 자동 표시
            (charBottom + gapPx).coerceAtMost((metrics.heightPixels - bubbleH - (16 * density).toInt()).coerceAtLeast(0))
        }

        bParams.x = desiredX
        bParams.y = desiredY
        try {
            windowManager.updateViewLayout(bView, bParams)
        } catch (_: IllegalArgumentException) {
            // 무시
        }
    }

    private fun removeOverlayView() {
        mainHandler.removeCallbacks(showSpeechRunnable)
        mainHandler.removeCallbacks(hideSpeechRunnable)
        isBubbleShowing = false

        characterAnimator?.stopAll()
        characterAnimator = null

        bubbleView?.let { bv ->
            try {
                windowManager.removeView(bv)
            } catch (_: IllegalArgumentException) {
                // 이미 제거됨
            }
        }
        bubbleView = null
        bubbleTextView = null
        bubbleParams = null

        overlayView?.let { ov ->
            try {
                windowManager.removeView(ov)
            } catch (_: IllegalArgumentException) {
                // 이미 제거됨
            }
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
