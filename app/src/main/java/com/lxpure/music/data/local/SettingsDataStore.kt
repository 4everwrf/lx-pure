package com.lxpure.music.data.local

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.lxpure.music.domain.model.AppIconTier
import com.lxpure.music.domain.model.AppSettings
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.DynamicIconMode
import com.lxpure.music.domain.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsDataStore by preferencesDataStore(
    name = "lx_pure_settings",
    corruptionHandler = ReplaceFileCorruptionHandler {
        Log.w("SettingsDataStore", "Preferences file corrupted; resetting to defaults", it)
        emptyPreferences()
    }
)

class SettingsDataStore internal constructor(
    private val dataStore: DataStore<Preferences>
) {
    constructor(context: Context) : this(context.settingsDataStore)

    private object Keys {
        val PREFERRED_QUALITY = stringPreferencesKey("preferred_quality")
        val AUTO_FALLBACK = booleanPreferencesKey("auto_fallback")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val FLUID_AMBIENT = booleanPreferencesKey("fluid_ambient")
        val SHOW_TRANSLATION = booleanPreferencesKey("show_translation")
        val WIFI_ONLY_HQ = booleanPreferencesKey("wifi_only_hq")
        val DISABLE_AUTO_PLAY_ON_LAUNCH = booleanPreferencesKey("disable_auto_play_on_launch")
        val DYNAMIC_ICON_MODE = stringPreferencesKey("dynamic_icon_mode")
        val DYNAMIC_ICON_FROST_DORMANCY = booleanPreferencesKey("dynamic_icon_frost_dormancy")
        val MANUAL_ICON_TIER = stringPreferencesKey("manual_icon_tier")
    }

    val settings: Flow<AppSettings> = dataStore.data
        .catch { err ->
            if (err is IOException) {
                runCatching { Log.w("SettingsDataStore", "Failed reading settings; falling back to defaults", err) }
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs ->
            AppSettings(
                preferredQuality = AudioQuality.fromLxType(prefs[Keys.PREFERRED_QUALITY] ?: AudioQuality.FLAC.lxType),
                autoFallbackSource = prefs[Keys.AUTO_FALLBACK] ?: true,
                themeMode = runCatching { ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: ThemeMode.DARK.name) }
                    .getOrDefault(ThemeMode.DARK),
                fluidAmbientBackground = prefs[Keys.FLUID_AMBIENT] ?: true,
                showTranslationLyrics = prefs[Keys.SHOW_TRANSLATION] ?: true,
                wifiOnlyHighQuality = prefs[Keys.WIFI_ONLY_HQ] ?: true,
                disableAutoPlayOnLaunch = prefs[Keys.DISABLE_AUTO_PLAY_ON_LAUNCH] ?: true,
                dynamicIconMode = DynamicIconMode.fromId(prefs[Keys.DYNAMIC_ICON_MODE]),
                dynamicIconFrostDormancy = prefs[Keys.DYNAMIC_ICON_FROST_DORMANCY] ?: true,
                manualIconTier = AppIconTier.fromId(prefs[Keys.MANUAL_ICON_TIER])
            )
        }

    private suspend fun safeEdit(transform: (MutablePreferences) -> Unit) {
        try {
            dataStore.edit(transform)
        } catch (ce: CancellationException) {
            throw ce
        } catch (io: IOException) {
            runCatching { Log.w("SettingsDataStore", "Failed persisting setting update", io) }
        }
    }

    suspend fun setPreferredQuality(quality: AudioQuality) {
        safeEdit { it[Keys.PREFERRED_QUALITY] = quality.lxType }
    }

    suspend fun setAutoFallback(enabled: Boolean) {
        safeEdit { it[Keys.AUTO_FALLBACK] = enabled }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        safeEdit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setFluidAmbient(enabled: Boolean) {
        safeEdit { it[Keys.FLUID_AMBIENT] = enabled }
    }

    suspend fun setShowTranslation(enabled: Boolean) {
        safeEdit { it[Keys.SHOW_TRANSLATION] = enabled }
    }

    suspend fun setWifiOnlyHighQuality(enabled: Boolean) {
        safeEdit { it[Keys.WIFI_ONLY_HQ] = enabled }
    }

    suspend fun setDisableAutoPlayOnLaunch(disabled: Boolean) {
        safeEdit { it[Keys.DISABLE_AUTO_PLAY_ON_LAUNCH] = disabled }
    }

    suspend fun setDynamicIconMode(mode: DynamicIconMode) {
        safeEdit { it[Keys.DYNAMIC_ICON_MODE] = mode.id }
    }

    suspend fun setDynamicIconFrostDormancy(enabled: Boolean) {
        safeEdit { it[Keys.DYNAMIC_ICON_FROST_DORMANCY] = enabled }
    }

    suspend fun setManualIconTier(tier: AppIconTier) {
        safeEdit { it[Keys.MANUAL_ICON_TIER] = tier.id }
    }
}
