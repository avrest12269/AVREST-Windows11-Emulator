package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.hostDataStore by preferencesDataStore(name = "avrest_host_prefs")

enum class AccentPreset(val label: String) {
    FLUENT_BLUE_PURPLE("Fluent Blue / Violet"),
    ELECTRIC_CYAN("Electric Cyan / Indigo"),
    DEEP_AMETHYST("Amethyst / Cobalt")
}

data class HostSettings(
    val accentPreset: AccentPreset = AccentPreset.FLUENT_BLUE_PURPLE,
    val autoLandscapeConsole: Boolean = false,
    val directTouchMode: Boolean = true,
    val showHostShellNotice: Boolean = true,
    val defaultExtraQemuArgs: String = "-accel tcg,thread=multi"
)

class HostPreferences(private val context: Context) {
    private object Keys {
        val ACCENT = stringPreferencesKey("accent_preset")
        val AUTO_LANDSCAPE = booleanPreferencesKey("auto_landscape_console")
        val DIRECT_TOUCH = booleanPreferencesKey("direct_touch_mode")
        val SHOW_NOTICE = booleanPreferencesKey("show_host_shell_notice")
        val DEFAULT_ARGS = stringPreferencesKey("default_extra_qemu_args")
    }

    val settingsFlow: Flow<HostSettings> = context.hostDataStore.data.map { prefs ->
        val presetName = prefs[Keys.ACCENT] ?: AccentPreset.FLUENT_BLUE_PURPLE.name
        val preset = runCatching { AccentPreset.valueOf(presetName) }
            .getOrDefault(AccentPreset.FLUENT_BLUE_PURPLE)
        HostSettings(
            accentPreset = preset,
            autoLandscapeConsole = prefs[Keys.AUTO_LANDSCAPE] ?: false,
            directTouchMode = prefs[Keys.DIRECT_TOUCH] ?: true,
            showHostShellNotice = prefs[Keys.SHOW_NOTICE] ?: true,
            defaultExtraQemuArgs = prefs[Keys.DEFAULT_ARGS] ?: "-accel tcg,thread=multi"
        )
    }

    suspend fun updateAccent(preset: AccentPreset) {
        context.hostDataStore.edit { it[Keys.ACCENT] = preset.name }
    }

    suspend fun setAutoLandscape(enabled: Boolean) {
        context.hostDataStore.edit { it[Keys.AUTO_LANDSCAPE] = enabled }
    }

    suspend fun setDirectTouch(enabled: Boolean) {
        context.hostDataStore.edit { it[Keys.DIRECT_TOUCH] = enabled }
    }

    suspend fun setShowHostNotice(show: Boolean) {
        context.hostDataStore.edit { it[Keys.SHOW_NOTICE] = show }
    }

    suspend fun setDefaultExtraArgs(args: String) {
        context.hostDataStore.edit { it[Keys.DEFAULT_ARGS] = args }
    }
}
