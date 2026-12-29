package com.floatingcounter.app

import android.content.Context
import android.content.SharedPreferences

/**
 * 카운트 숫자, 오버레이 위치, 캐릭터 이미지 버전, 애니메이션/크기 설정, 말풍선 대사를 영구 저장합니다.
 */
object CounterStorage {
    private const val PREFS_NAME = "floating_counter_prefs"
    private const val KEY_COUNT = "count"
    private const val KEY_OVERLAY_X = "overlay_x"
    private const val KEY_OVERLAY_Y = "overlay_y"
    private const val KEY_HAS_POSITION = "has_position"
    private const val KEY_IMAGE_VERSION = "image_version"

    private const val KEY_JUMP_INTERVAL_SEC = "jump_interval_sec"
    private const val KEY_JUMP_HEIGHT_DP = "jump_height_dp"
    private const val KEY_PET_STRENGTH_PCT = "pet_strength_pct"
    private const val KEY_CHARACTER_SIZE_DP = "character_size_dp"
    private const val KEY_SPEECH_LINES = "speech_lines"
    private const val KEY_SPEECH_ENABLED = "speech_enabled"

    const val DEFAULT_JUMP_INTERVAL_SEC = 4
    const val DEFAULT_JUMP_HEIGHT_DP = 22
    const val DEFAULT_PET_STRENGTH_PCT = 100
    const val DEFAULT_CHARACTER_SIZE_DP = 104

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getCount(context: Context): Int =
        prefs(context).getInt(KEY_COUNT, 0)

    fun increment(context: Context): Int {
        val next = getCount(context) + 1
        prefs(context).edit().putInt(KEY_COUNT, next).apply()
        return next
    }

    fun reset(context: Context) {
        prefs(context).edit().putInt(KEY_COUNT, 0).apply()
    }

    fun getPosition(context: Context): Pair<Int, Int>? {
        val sp = prefs(context)
        if (!sp.getBoolean(KEY_HAS_POSITION, false)) return null
        return sp.getInt(KEY_OVERLAY_X, 0) to sp.getInt(KEY_OVERLAY_Y, 0)
    }

    fun savePosition(context: Context, x: Int, y: Int) {
        prefs(context).edit()
            .putBoolean(KEY_HAS_POSITION, true)
            .putInt(KEY_OVERLAY_X, x)
            .putInt(KEY_OVERLAY_Y, y)
            .apply()
    }

    fun getImageVersion(context: Context): Long =
        prefs(context).getLong(KEY_IMAGE_VERSION, 0L)

    fun bumpImageVersion(context: Context) {
        prefs(context).edit().putLong(KEY_IMAGE_VERSION, System.currentTimeMillis()).apply()
    }

    fun getJumpIntervalSec(context: Context): Int =
        prefs(context).getInt(KEY_JUMP_INTERVAL_SEC, DEFAULT_JUMP_INTERVAL_SEC).coerceIn(1, 20)

    fun setJumpIntervalSec(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_JUMP_INTERVAL_SEC, seconds.coerceIn(1, 20)).apply()
    }

    fun getJumpHeightDp(context: Context): Int =
        prefs(context).getInt(KEY_JUMP_HEIGHT_DP, DEFAULT_JUMP_HEIGHT_DP).coerceIn(0, 70)

    fun setJumpHeightDp(context: Context, heightDp: Int) {
        prefs(context).edit().putInt(KEY_JUMP_HEIGHT_DP, heightDp.coerceIn(0, 70)).apply()
    }

    fun getPetStrengthPct(context: Context): Int =
        prefs(context).getInt(KEY_PET_STRENGTH_PCT, DEFAULT_PET_STRENGTH_PCT).coerceIn(20, 200)

    fun setPetStrengthPct(context: Context, pct: Int) {
        prefs(context).edit().putInt(KEY_PET_STRENGTH_PCT, pct.coerceIn(20, 200)).apply()
    }

    fun getCharacterSizeDp(context: Context): Int =
        prefs(context).getInt(KEY_CHARACTER_SIZE_DP, DEFAULT_CHARACTER_SIZE_DP).coerceIn(48, 240)

    fun setCharacterSizeDp(context: Context, sizeDp: Int) {
        prefs(context).edit().putInt(KEY_CHARACTER_SIZE_DP, sizeDp.coerceIn(48, 240)).apply()
    }

    fun getSpeechLinesRaw(context: Context): String =
        prefs(context).getString(KEY_SPEECH_LINES, "") ?: ""

    fun getSpeechLines(context: Context): List<String> =
        getSpeechLinesRaw(context)
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }

    fun setSpeechLinesRaw(context: Context, raw: String) {
        val cleaned = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        prefs(context).edit().putString(KEY_SPEECH_LINES, cleaned).apply()
    }

    fun isSpeechEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEECH_ENABLED, true)

    fun setSpeechEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SPEECH_ENABLED, enabled).apply()
    }

    fun registerListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun isCountKey(key: String?): Boolean = key == KEY_COUNT
    fun isImageKey(key: String?): Boolean = key == KEY_IMAGE_VERSION

    fun isSettingsKey(key: String?): Boolean =
        key == KEY_JUMP_INTERVAL_SEC ||
            key == KEY_JUMP_HEIGHT_DP ||
            key == KEY_PET_STRENGTH_PCT ||
            key == KEY_CHARACTER_SIZE_DP

    fun isSpeechKey(key: String?): Boolean =
        key == KEY_SPEECH_LINES || key == KEY_SPEECH_ENABLED
}
