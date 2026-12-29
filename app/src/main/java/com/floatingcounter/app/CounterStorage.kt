package com.floatingcounter.app

import android.content.Context
import android.content.SharedPreferences

/**
 * 카운트 숫자, 마지막 오버레이 위치, 캐릭터 이미지 변경 버전을 기기에 영구 저장하는 헬퍼 객체입니다.
 */
object CounterStorage {
    private const val PREFS_NAME = "floating_counter_prefs"
    private const val KEY_COUNT = "count"
    private const val KEY_OVERLAY_X = "overlay_x"
    private const val KEY_OVERLAY_Y = "overlay_y"
    private const val KEY_HAS_POSITION = "has_position"
    private const val KEY_IMAGE_VERSION = "image_version"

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
}
