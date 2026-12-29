package com.floatingcounter.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.abs

/**
 * 캐릭터의 눌림, 대기 중 점프(주기·높이 조절), 쓰다듬기 좌우 흔들림(강도 조절) 애니메이션을 담당합니다.
 */
class CharacterAnimator(private val target: View) {

    private val handler = Handler(Looper.getMainLooper())
    private var isLoopActive = false
    private var isInteracting = false
    private var activeSet: AnimatorSet? = null

    private var jumpIntervalMs: Long = CounterStorage.DEFAULT_JUMP_INTERVAL_SEC * 1000L
    private var jumpHeightDp: Float = CounterStorage.DEFAULT_JUMP_HEIGHT_DP.toFloat()
    private var petStrengthScale: Float = CounterStorage.DEFAULT_PET_STRENGTH_PCT / 100f

    private val density: Float
        get() = target.resources.displayMetrics.density

    private val idleJumpRunnable = object : Runnable {
        override fun run() {
            if (!isLoopActive || isInteracting) return
            if (target.isAttachedToWindow && jumpHeightDp > 0f) {
                playJumpAnimation()
            }
            scheduleNextJump(jumpIntervalMs)
        }
    }

    fun updateConfig(
        jumpIntervalSec: Int,
        jumpHeightDp: Int,
        petStrengthPct: Int,
        rescheduleNow: Boolean = false
    ) {
        jumpIntervalMs = jumpIntervalSec.coerceIn(1, 20) * 1000L
        this.jumpHeightDp = jumpHeightDp.coerceIn(0, 70).toFloat()
        petStrengthScale = petStrengthPct.coerceIn(20, 200) / 100f

        if (rescheduleNow && isLoopActive && !isInteracting) {
            scheduleNextJump(jumpIntervalMs)
        }
    }

    fun previewJumpOnce() {
        if (isInteracting || jumpHeightDp <= 0f) return
        playJumpAnimation()
        if (isLoopActive) {
            scheduleNextJump(jumpIntervalMs)
        }
    }

    fun startIdleJumpLoop(initialDelayMs: Long = jumpIntervalMs) {
        isLoopActive = true
        scheduleNextJump(initialDelayMs.coerceAtMost(jumpIntervalMs))
    }

    fun stopAll() {
        isLoopActive = false
        handler.removeCallbacks(idleJumpRunnable)
        cancelAnimations()
        resetPoseImmediate()
    }

    fun onInteractionStart() {
        isInteracting = true
        handler.removeCallbacks(idleJumpRunnable)
        cancelAnimations()
        target.translationY = 0f
        target.translationX = 0f
        target.rotation = 0f
    }

    fun onInteractionEnd(resumeDelayMs: Long = jumpIntervalMs) {
        isInteracting = false
        if (isLoopActive) {
            scheduleNextJump(resumeDelayMs.coerceAtMost(jumpIntervalMs))
        }
    }

    fun animatePressDown() {
        cancelAnimations()
        ensureBottomPivot()
        target.animate()
            .scaleX(1.06f)
            .scaleY(0.84f)
            .translationY(0f)
            .rotation(0f)
            .setDuration(75L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun animateDragLift() {
        cancelAnimations()
        ensureBottomPivot()
        target.animate()
            .scaleX(1.04f)
            .scaleY(1.04f)
            .translationX(0f)
            .translationY(0f)
            .rotation(0f)
            .setDuration(90L)
            .start()
    }

    fun animateTapRelease() {
        cancelAnimations()
        ensureBottomPivot()
        target.animate()
            .scaleX(1.0f)
            .scaleY(1.0f)
            .translationX(0f)
            .translationY(0f)
            .rotation(0f)
            .setDuration(240L)
            .setInterpolator(OvershootInterpolator(3.0f))
            .start()
    }

    /**
     * 쓰다듬는 손가락의 좌우 움직임에 맞춰 캐릭터가 설정된 강도로 발밑을 축으로 기울어집니다.
     */
    fun applyPetTilt(horizontalDeltaPx: Float) {
        cancelAnimations()
        ensureBottomPivot()
        val maxDelta = 42f * density
        val normalized = (horizontalDeltaPx / maxDelta).coerceIn(-1f, 1f)
        val rotation = normalized * (17f * petStrengthScale)
        val shiftX = normalized * (5f * petStrengthScale) * density
        val squash = (1f - abs(normalized) * (0.06f * petStrengthScale)).coerceAtLeast(0.82f)

        target.rotation = rotation
        target.translationX = shiftX
        target.translationY = 0f
        target.scaleX = (1f + (1f - squash) * 0.8f).coerceAtMost(1.18f)
        target.scaleY = squash
    }

    /**
     * 쓰다듬기를 마친 뒤 설정된 강도에 맞춰 살랑살랑 흔들리다 멈춥니다.
     */
    fun animatePetFinishWiggle() {
        cancelAnimations()
        ensureBottomPivot()

        val startRot = target.rotation
        val dir = if (startRot >= 0f) 1f else -1f
        val s = petStrengthScale

        val rotAnim = ObjectAnimator.ofFloat(
            target,
            View.ROTATION,
            startRot,
            -dir * 13f * s,
            dir * 9.5f * s,
            -dir * 6f * s,
            dir * 3f * s,
            0f
        ).apply {
            duration = (580L + (120L * s).toLong()).coerceAtMost(900L)
            interpolator = DecelerateInterpolator()
        }

        val shiftAnim = ObjectAnimator.ofFloat(
            target,
            View.TRANSLATION_X,
            target.translationX,
            -dir * 4f * s * density,
            dir * 2.5f * s * density,
            0f
        ).apply {
            duration = 560L
            interpolator = DecelerateInterpolator()
        }

        val scaleAnim = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, target.scaleX, 1.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, target.scaleY, 1.0f)
        ).apply {
            duration = 280L
            interpolator = OvershootInterpolator(2.0f)
        }

        activeSet = AnimatorSet().apply {
            playTogether(rotAnim, shiftAnim, scaleAnim)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    activeSet = null
                }
            })
            start()
        }
    }

    private fun playJumpAnimation() {
        if (isInteracting || jumpHeightDp <= 0f) return
        cancelAnimations()
        ensureBottomPivot()

        val jumpHeight = -jumpHeightDp * density
        val durationScale = (0.85f + jumpHeightDp / 90f).coerceIn(0.85f, 1.5f)

        val crouch = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.08f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 0.88f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, 2f * density)
        ).apply {
            duration = 115L
            interpolator = DecelerateInterpolator()
        }

        val rise = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.08f, 0.94f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1.09f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 2f * density, jumpHeight)
        ).apply {
            duration = (195L * durationScale).toLong()
            interpolator = DecelerateInterpolator()
        }

        val fall = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, 1.07f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.09f, 0.90f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, jumpHeight, 0f)
        ).apply {
            duration = (185L * durationScale).toLong()
            interpolator = AccelerateInterpolator()
        }

        val settle = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.07f, 1.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.90f, 1.0f)
        ).apply {
            duration = 210L
            interpolator = OvershootInterpolator(2.4f)
        }

        activeSet = AnimatorSet().apply {
            playSequentially(crouch, rise, fall, settle)
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    activeSet = null
                }
            })
            start()
        }
    }

    private fun scheduleNextJump(delayMs: Long) {
        handler.removeCallbacks(idleJumpRunnable)
        if (jumpHeightDp <= 0f) return
        handler.postDelayed(idleJumpRunnable, delayMs.coerceAtLeast(1000L))
    }

    private fun ensureBottomPivot() {
        if (target.width > 0 && target.height > 0) {
            target.pivotX = target.width / 2f
            target.pivotY = target.height * 0.92f
        }
    }

    private fun cancelAnimations() {
        target.animate().cancel()
        activeSet?.cancel()
        activeSet = null
    }

    private fun resetPoseImmediate() {
        target.scaleX = 1.0f
        target.scaleY = 1.0f
        target.translationX = 0f
        target.translationY = 0f
        target.rotation = 0f
    }
}
