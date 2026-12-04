package com.listensync.audiobook.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.listensync.audiobook.player.PlaybackMath
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val Context.playbackDataStore by preferencesDataStore(name = "playback_settings")

data class PlaybackSettings(
    val speed: Float = 1f,
    val backSeconds: Int = 15,
    val forwardSeconds: Int = 15,
)

class PlaybackPreferences(context: Context) {
    private val store = context.playbackDataStore
    private val speedKey = floatPreferencesKey("default_speed")
    private val backKey = intPreferencesKey("seek_back_seconds")
    private val forwardKey = intPreferencesKey("seek_forward_seconds")
    private val notificationAskedKey = intPreferencesKey("notification_prompt_seen")

    val settings = store.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map { prefs ->
        PlaybackSettings(
            speed = PlaybackMath.validateSpeed(prefs[speedKey] ?: 1f),
            backSeconds = prefs[backKey]?.coerceIn(1, 120) ?: 15,
            forwardSeconds = prefs[forwardKey]?.coerceIn(1, 120) ?: 15,
        )
    }.distinctUntilChanged()

    suspend fun setSpeed(speed: Float) {
        store.edit { it[speedKey] = PlaybackMath.validateSpeed(speed) }
    }

    suspend fun takeNotificationPrompt(): Boolean {
        var shouldAsk = false
        store.edit {
            shouldAsk = it[notificationAskedKey] == null
            if (shouldAsk) it[notificationAskedKey] = 1
        }
        return shouldAsk
    }
}
