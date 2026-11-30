package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.OverlayDisplayMode
import com.example.model.ServiceStatus
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationProvider
import com.example.model.TranslationRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "linguahud_prefs")

object LiveTranslatorHub {
    private val _serviceStatus = MutableStateFlow<ServiceStatus>(ServiceStatus.Idle)
    val serviceStatus: StateFlow<ServiceStatus> = _serviceStatus.asStateFlow()

    fun updateServiceStatus(status: ServiceStatus) {
        _serviceStatus.value = status
    }
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val OVERLAY_MODE = stringPreferencesKey("overlay_display_mode")
        val SOURCE_LANG = stringPreferencesKey("source_lang")
        val TARGET_LANG = stringPreferencesKey("target_lang")
        val CAPTURE_ZONE = stringPreferencesKey("capture_zone")
        val PROVIDER = stringPreferencesKey("translation_provider")
        val CUSTOM_ENDPOINT = stringPreferencesKey("custom_endpoint_url")
        val SCAN_INTERVAL = longPreferencesKey("scan_interval_ms")
        val HUD_OPACITY = floatPreferencesKey("hud_opacity")
        val IN_PLACE_BG_OPACITY = floatPreferencesKey("in_place_bg_opacity")
        val HUD_FONT_SIZE = floatPreferencesKey("hud_font_size_sp")
        val SHOW_ORIGINAL = booleanPreferencesKey("show_original")
        val GHOST_MODE = booleanPreferencesKey("ghost_mode")

        fun apiKeyFor(providerId: String) = stringPreferencesKey("api_key_$providerId")
        fun modelFor(providerId: String) = stringPreferencesKey("model_name_$providerId")
    }

    val settingsFlow: Flow<HudSettings> = context.dataStore.data.map { prefs ->
        val keysMap = buildMap {
            TranslationProvider.entries.forEach { p ->
                val v = prefs[Keys.apiKeyFor(p.id)].orEmpty()
                if (v.isNotEmpty()) put(p.id, v)
            }
        }
        val modelsMap = buildMap {
            TranslationProvider.entries.forEach { p ->
                val m = prefs[Keys.modelFor(p.id)].orEmpty()
                if (m.isNotEmpty()) put(p.id, m)
            }
        }
        HudSettings(
            overlayDisplayMode = OverlayDisplayMode.fromId(
                prefs[Keys.OVERLAY_MODE] ?: OverlayDisplayMode.FLOATING_CARD.id
            ),
            sourceLanguage = SourceLanguage.fromCode(
                prefs[Keys.SOURCE_LANG] ?: SourceLanguage.AUTO.code
            ),
            targetLanguage = TargetLanguage.fromCode(
                prefs[Keys.TARGET_LANG] ?: TargetLanguage.RUSSIAN.code
            ),
            captureZone = CaptureZone.fromId(
                prefs[Keys.CAPTURE_ZONE] ?: CaptureZone.FULL_SCREEN.id
            ),
            provider = TranslationProvider.fromId(
                prefs[Keys.PROVIDER] ?: TranslationProvider.OPENAI.id
            ),
            apiKeys = keysMap,
            providerModels = modelsMap,
            customEndpointUrl = prefs[Keys.CUSTOM_ENDPOINT]
                ?: TranslationProvider.CUSTOM_OPENAI.defaultEndpoint,
            scanIntervalMs = (prefs[Keys.SCAN_INTERVAL] ?: 800L).coerceIn(500L, 3000L),
            hudOpacity = (prefs[Keys.HUD_OPACITY] ?: 1.0f).coerceIn(0.70f, 1.0f),
            inPlaceBgOpacity = (prefs[Keys.IN_PLACE_BG_OPACITY] ?: 1.0f).coerceIn(0.40f, 1.0f),
            hudFontSizeSp = prefs[Keys.HUD_FONT_SIZE] ?: 15f,
            showOriginalText = prefs[Keys.SHOW_ORIGINAL] ?: false,
            ghostMode = prefs[Keys.GHOST_MODE] ?: false
        )
    }

    suspend fun updateOverlayDisplayMode(mode: OverlayDisplayMode) {
        context.dataStore.edit { it[Keys.OVERLAY_MODE] = mode.id }
    }

    suspend fun updateSourceLanguage(lang: SourceLanguage) {
        context.dataStore.edit { it[Keys.SOURCE_LANG] = lang.code }
    }

    suspend fun updateTargetLanguage(lang: TargetLanguage) {
        context.dataStore.edit { it[Keys.TARGET_LANG] = lang.code }
    }

    suspend fun updateCaptureZone(zone: CaptureZone) {
        context.dataStore.edit { it[Keys.CAPTURE_ZONE] = zone.id }
    }

    suspend fun updateProvider(provider: TranslationProvider) {
        context.dataStore.edit { it[Keys.PROVIDER] = provider.id }
    }

    suspend fun updateApiKey(provider: TranslationProvider, apiKey: String) {
        context.dataStore.edit { prefs ->
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                prefs.remove(Keys.apiKeyFor(provider.id))
            } else {
                prefs[Keys.apiKeyFor(provider.id)] = trimmed
            }
        }
    }

    suspend fun updateProviderModel(provider: TranslationProvider, modelName: String) {
        context.dataStore.edit { prefs ->
            val trimmed = modelName.trim()
            if (trimmed.isEmpty()) {
                prefs.remove(Keys.modelFor(provider.id))
            } else {
                prefs[Keys.modelFor(provider.id)] = trimmed
            }
        }
    }

    suspend fun updateCustomEndpoint(url: String) {
        context.dataStore.edit { it[Keys.CUSTOM_ENDPOINT] = url.trim() }
    }

    suspend fun updateScanInterval(intervalMs: Long) {
        context.dataStore.edit { it[Keys.SCAN_INTERVAL] = intervalMs.coerceIn(500L, 3000L) }
    }

    suspend fun updateHudOpacity(opacity: Float) {
        context.dataStore.edit { it[Keys.HUD_OPACITY] = opacity.coerceIn(0.70f, 1.0f) }
    }

    suspend fun updateInPlaceBgOpacity(opacity: Float) {
        context.dataStore.edit { it[Keys.IN_PLACE_BG_OPACITY] = opacity.coerceIn(0.40f, 1.0f) }
    }

    suspend fun updateHudFontSize(fontSizeSp: Float) {
        context.dataStore.edit { it[Keys.HUD_FONT_SIZE] = fontSizeSp.coerceIn(12f, 24f) }
    }

    suspend fun updateShowOriginal(show: Boolean) {
        context.dataStore.edit { it[Keys.SHOW_ORIGINAL] = show }
    }

    suspend fun updateGhostMode(ghost: Boolean) {
        context.dataStore.edit { it[Keys.GHOST_MODE] = ghost }
    }
}
