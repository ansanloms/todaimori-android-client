package org.ansanloms.todaimori

import android.content.Context

// 画面で変える設定を SharedPreferences に持つ。
object Settings {
    private const val NAME = "settings"
    private const val KEY_VOLUME_SCALE = "volumeScale"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_SPEAKER = "speaker"
    private const val KEY_SPEED_SCALE = "speedScale"
    private const val KEY_PITCH_SCALE = "pitchScale"
    private const val KEY_INTONATION_SCALE = "intonationScale"
    const val DEFAULT_VOLUME_SCALE = 2.0f

    private fun prefs(context: Context) = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun volumeScale(context: Context): Float =
        prefs(context).getFloat(KEY_VOLUME_SCALE, DEFAULT_VOLUME_SCALE)

    fun setVolumeScale(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_VOLUME_SCALE, value).apply()
    }

    fun speaker(context: Context): Int = prefs(context).getInt(KEY_SPEAKER, BuildConfig.VOICEVOX_SPEAKER)

    fun setSpeaker(context: Context, value: Int) {
        prefs(context).edit().putInt(KEY_SPEAKER, value).apply()
    }

    fun speedScale(context: Context): Float =
        prefs(context).getFloat(KEY_SPEED_SCALE, BuildConfig.VOICEVOX_SPEED_SCALE.toFloat())

    fun setSpeedScale(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_SPEED_SCALE, value).apply()
    }

    fun pitchScale(context: Context): Float =
        prefs(context).getFloat(KEY_PITCH_SCALE, BuildConfig.VOICEVOX_PITCH_SCALE.toFloat())

    fun setPitchScale(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_PITCH_SCALE, value).apply()
    }

    fun intonationScale(context: Context): Float =
        prefs(context).getFloat(KEY_INTONATION_SCALE, BuildConfig.VOICEVOX_INTONATION_SCALE.toFloat())

    fun setIntonationScale(context: Context, value: Float) {
        prefs(context).edit().putFloat(KEY_INTONATION_SCALE, value).apply()
    }

    // 声の 4 項目だけを消して既定値 (build 時の値) に戻す。音量は消さない。
    fun resetVoice(context: Context) {
        prefs(context).edit()
            .remove(KEY_SPEAKER)
            .remove(KEY_SPEED_SCALE)
            .remove(KEY_PITCH_SCALE)
            .remove(KEY_INTONATION_SCALE)
            .apply()
    }

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    fun setEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }
}
