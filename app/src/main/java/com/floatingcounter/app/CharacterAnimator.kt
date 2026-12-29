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
 * 캐릭터의 눌림, 대기 중 점프, 쓰다듬기 좌우 흔들림 애니메이션을 담당합니다.
 */
class CharacterAnimator(private val target: View) {

    private val handler = Handler(Looper.getMainLooper())
    private var isLoopActive = false
    private var isInteracting = false
    private var activeSet: AnimatorSet? = null

    private val density: Float
        get() = target.resources.displayMetrics.density

    private val idleJumpRunnable = object : Runnable {
        override fun run() {
            if (!isLoopActive || isInteracting) return
            if (target.isAttachedToWindow) {
                playJumpAnimation()
            }
            scheduleNextJump(3600L)
        }
    }

    fun startIdleJumpLoop(initialDelayMs: Long = 2200L) {
        isLoopActive = true
        scheduleNextJump(initialDelayMs)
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

    fun onInteractionEnd(resumeDelayMs: Long = 2600L) {
        isInteracting = false
        if (isLoopActive) {
            scheduleNextJump(resumeDelayMs)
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
     * 쓰다듬는 손가락의 좌우 움직임에 맞춰 캐릭터가 발밑을 축으로 귀엽게 기울어집니다.
     */
    fun applyPetTilt(horizontalDeltaPx: Float) {
        cancelAnimations()
        ensureBottomPivot()
        val maxDelta = 42f * density
        val normalized = (horizontalDeltaPx / maxDelta).coerceIn(-1f, 1f)
        val rotation = normalized * 17f
        val shiftX = normalized * 5f * density
        val squash = 1f - abs(normalized) * 0.06f

        target.rotation = rotation
        target.translationX = shiftX
        target.translationY = 0f
        target.scaleX = 1f + (1f - squash) * 0.8f
        target.scaleY = squash
    }

    /**
     * 쓰다듬기를 마친 뒤 여운처럼 좌우로 살랑살랑 흔들리다 멈춥니다.
     */
    fun animatePetFinishWiggle() {
        cancelAnimations()
        ensureBottomPivot()

        val startRot = target.rotation
        val dir = if (startRot >= 0f) 1f else -1f

        val rotAnim = ObjectAnimator.ofFloat(
            target,
            View.ROTATION,
            startRot,
            -dir * 13f,
            dir * 9.5f,
            -dir * 6f,
            dir * 3f,
            0f
        ).apply {
            duration = 620L
            interpolator = DecelerateInterpolator()
        }

        val shiftAnim = ObjectAnimator.ofFloat(
            target,
            View.TRANSLATION_X,
            target.translationX,
            -dir * 4f * density,
            dir * 2.5f * density,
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
        if (isInteracting) return
        cancelAnimations()
        ensureBottomPivot()

        val jumpHeight = -20f * density

        // 1) 살짝 웅크리기
        val crouch = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.08f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 0.88f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 0f, 2f * density)
        ).apply {
            duration = 120L
            interpolator = DecelerateInterpolator()
        }

        // 2) 통 튀어 오르기
        val rise = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.08f, 0.94f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1.09f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, 2f * density, jumpHeight)
        ).apply {
            duration = 210L
            interpolator = DecelerateInterpolator()
        }

        // 3) 사뿐히 착지
        val fall = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f, 1.07f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.09f, 0.90f),
            PropertyValuesHolder.ofFloat(View.TRANSLATION_Y, jumpHeight, 0f)
        ).apply {
            duration = 200L
            interpolator = AccelerateInterpolator()
        }

        // 4) 원상 복귀 (쫀득한 바운스)
        val settle = ObjectAnimator.ofPropertyValuesHolder(
            target,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1.07f, 1.0f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.90f, 1.0f)
        ).apply {
            duration = 220L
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
        handler.postDelayed(idleJumpRunnable, delayMs)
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
