package com.example.meetingtranscript.data.platform

import android.content.Context
import com.example.meetingtranscript.domain.CaptureMode
import com.example.meetingtranscript.domain.AudioThreshold

enum class ThemeMode { SYSTEM, LIGHT, DARK }

class AppSettingsRepository(context: Context) {
    fun lastRoomId(): String? = preferences.getString("last_room_id", null)
    fun setLastRoomId(id: String) { preferences.edit().putString("last_room_id", id).apply() }
    private val preferences = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    fun themeMode(): ThemeMode = runCatching { ThemeMode.valueOf(preferences.getString("theme_mode", ThemeMode.SYSTEM.name)!!) }.getOrDefault(ThemeMode.SYSTEM)
    fun setThemeMode(mode: ThemeMode) { preferences.edit().putString("theme_mode", mode.name).apply() }
    fun captureMode(): CaptureMode = runCatching {
        CaptureMode.valueOf(preferences.getString("capture_mode", CaptureMode.SYSTEM.name) ?: CaptureMode.SYSTEM.name)
    }.getOrDefault(CaptureMode.SYSTEM)
    fun setCaptureMode(mode: CaptureMode) { check(preferences.edit().putString("capture_mode", mode.name).commit()) }
    fun audioThresholdDb(): Float = AudioThreshold.normalized(
        preferences.getFloat("audio_threshold_db", AudioThreshold.defaultDb))
    fun setAudioThresholdDb(db: Float) {
        check(preferences.edit().putFloat("audio_threshold_db", AudioThreshold.normalized(db)).commit())
    }
}
