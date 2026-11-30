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
import com.example.model.ServiceStatus
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationEngine
import com.example.model.TranslationRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "linguahud_prefs")

object LiveTranslatorHub {
    private val _serviceStatus = MutableStateFlow<ServiceStatus>(ServiceStatus.Idle)
    val serviceStatus: StateFlow<ServiceStatus> = _serviceStatus.asStateFlow()

    private val _latestTranslation = MutableStateFlow<TranslationRecord?>(null)
    val latestTranslation: StateFlow<TranslationRecord?> = _latestTranslation.asStateFlow()

    private val _history = MutableStateFlow<List<TranslationRecord>>(emptyList())
    val history: StateFlow<List<TranslationRecord>> = _history.asStateFlow()

    fun updateServiceStatus(status: ServiceStatus) {
        _serviceStatus.value = status
    }

    fun pushTranslation(record: TranslationRecord) {
        _latestTranslation.value = record
        val current = _history.value
        // Avoid duplicating identical consecutive entries
        if (current.firstOrNull()?.translatedText == record.translatedText) return
        _history.value = (listOf(record) + current).take(100)
    }

    fun setInitialHistory(items: List<TranslationRecord>) {
        if (_history.value.isEmpty() && items.isNotEmpty()) {
            _history.value = items
            _latestTranslation.value = items.firstOrNull()
        }
    }

    fun clearHistory() {
        _history.value = emptyList()
        _latestTranslation.value = null
    }
}

class SettingsRepository(private val context: Context) {

    private object Keys {
        val SOURCE_LANG = stringPreferencesKey("source_lang")
        val TARGET_LANG = stringPreferencesKey("target_lang")
        val CAPTURE_ZONE = stringPreferencesKey("capture_zone")
        val ENGINE = stringPreferencesKey("engine")
        val SCAN_INTERVAL = longPreferencesKey("scan_interval_ms")
        val HUD_OPACITY = floatPreferencesKey("hud_opacity")
        val HUD_FONT_SIZE = floatPreferencesKey("hud_font_size_sp")
        val SHOW_ORIGINAL = booleanPreferencesKey("show_original")
        val GHOST_MODE = booleanPreferencesKey("ghost_mode")
        val HISTORY_JSON = stringPreferencesKey("history_json")
    }

    val settingsFlow: Flow<HudSettings> = context.dataStore.data.map { prefs ->
        HudSettings(
            sourceLanguage = SourceLanguage.fromCode(
                prefs[Keys.SOURCE_LANG] ?: SourceLanguage.AUTO.code
            ),
            targetLanguage = TargetLanguage.fromCode(
                prefs[Keys.TARGET_LANG] ?: TargetLanguage.RUSSIAN.code
            ),
            captureZone = CaptureZone.fromId(
                prefs[Keys.CAPTURE_ZONE] ?: CaptureZone.FULL_SCREEN.id
            ),
            engine = TranslationEngine.fromId(
                prefs[Keys.ENGINE] ?: TranslationEngine.GEMINI_LITE.id
            ),
            scanIntervalMs = prefs[Keys.SCAN_INTERVAL] ?: 1300L,
            hudOpacity = prefs[Keys.HUD_OPACITY] ?: 0.88f,
            hudFontSizeSp = prefs[Keys.HUD_FONT_SIZE] ?: 15f,
            showOriginalText = prefs[Keys.SHOW_ORIGINAL] ?: false,
            ghostMode = prefs[Keys.GHOST_MODE] ?: false
        )
    }

    val persistedHistoryFlow: Flow<List<TranslationRecord>> = context.dataStore.data.map { prefs ->
        parseHistoryJson(prefs[Keys.HISTORY_JSON].orEmpty())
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

    suspend fun updateEngine(engine: TranslationEngine) {
        context.dataStore.edit { it[Keys.ENGINE] = engine.id }
    }

    suspend fun updateScanInterval(intervalMs: Long) {
        context.dataStore.edit { it[Keys.SCAN_INTERVAL] = intervalMs.coerceIn(700L, 4000L) }
    }

    suspend fun updateHudOpacity(opacity: Float) {
        context.dataStore.edit { it[Keys.HUD_OPACITY] = opacity.coerceIn(0.35f, 1.0f) }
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

    suspend fun saveHistory(records: List<TranslationRecord>) {
        val json = serializeHistoryJson(records.take(100))
        context.dataStore.edit { it[Keys.HISTORY_JSON] = json }
    }

    suspend fun clearPersistedHistory() {
        context.dataStore.edit { it.remove(Keys.HISTORY_JSON) }
    }

    private fun serializeHistoryJson(records: List<TranslationRecord>): String {
        val array = JSONArray()
        records.forEach { item ->
            array.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("originalText", item.originalText)
                    put("translatedText", item.translatedText)
                    put("detectedLang", item.detectedLang)
                    put("targetLang", item.targetLang)
                    put("engineUsed", item.engineUsed)
                    put("timestampMs", item.timestampMs)
                }
            )
        }
        return array.toString()
    }

    private fun parseHistoryJson(raw: String): List<TranslationRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { idx ->
                val obj = array.optJSONObject(idx) ?: return@mapNotNull null
                TranslationRecord(
                    id = obj.optString("id"),
                    originalText = obj.optString("originalText"),
                    translatedText = obj.optString("translatedText"),
                    detectedLang = obj.optString("detectedLang"),
                    targetLang = obj.optString("targetLang"),
                    engineUsed = obj.optString("engineUsed"),
                    timestampMs = obj.optLong("timestampMs")
                )
            }
        }.getOrDefault(emptyList())
    }
}
