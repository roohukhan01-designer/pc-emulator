package com.example.pcvm.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.vmDataStore by preferencesDataStore(name = "pocketpc_settings")

data class VmSettings(
    val cpuSpeedIps: Int = 250_000,
    val crtScanlines: Boolean = true,
    val speakerEnabled: Boolean = true,
    val showGamepadDeck: Boolean = true
)

class VmSettingsStore(private val context: Context) {
    private object Keys {
        val CPU_IPS = intPreferencesKey("cpu_speed_ips")
        val CRT_SCANLINES = booleanPreferencesKey("crt_scanlines")
        val SPEAKER_ENABLED = booleanPreferencesKey("speaker_enabled")
        val SHOW_GAMEPAD = booleanPreferencesKey("show_gamepad")
    }

    val settingsFlow: Flow<VmSettings> = context.vmDataStore.data.map { prefs ->
        VmSettings(
            cpuSpeedIps = prefs[Keys.CPU_IPS] ?: 250_000,
            crtScanlines = prefs[Keys.CRT_SCANLINES] ?: true,
            speakerEnabled = prefs[Keys.SPEAKER_ENABLED] ?: true,
            showGamepadDeck = prefs[Keys.SHOW_GAMEPAD] ?: true
        )
    }

    suspend fun updateCpuSpeed(ips: Int) {
        context.vmDataStore.edit { it[Keys.CPU_IPS] = ips }
    }

    suspend fun updateScanlines(enabled: Boolean) {
        context.vmDataStore.edit { it[Keys.CRT_SCANLINES] = enabled }
    }

    suspend fun updateSpeaker(enabled: Boolean) {
        context.vmDataStore.edit { it[Keys.SPEAKER_ENABLED] = enabled }
    }

    suspend fun updateGamepadDeck(show: Boolean) {
        context.vmDataStore.edit { it[Keys.SHOW_GAMEPAD] = show }
    }
}
