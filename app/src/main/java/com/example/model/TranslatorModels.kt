package com.example.model

import com.google.mlkit.nl.translate.TranslateLanguage

enum class ScriptType {
    LATIN,
    JAPANESE,
    KOREAN,
    CHINESE
}

enum class SourceLanguage(
    val code: String,
    val mlkitTranslateCode: String?,
    val script: ScriptType,
    val labelRu: String,
    val badge: String
) {
    AUTO("auto", null, ScriptType.LATIN, "Автоопределение", "AUTO"),
    ENGLISH("en", TranslateLanguage.ENGLISH, ScriptType.LATIN, "Английский", "EN"),
    JAPANESE("ja", TranslateLanguage.JAPANESE, ScriptType.JAPANESE, "Японский", "JA"),
    KOREAN("ko", TranslateLanguage.KOREAN, ScriptType.KOREAN, "Корейский", "KO"),
    CHINESE("zh", TranslateLanguage.CHINESE, ScriptType.CHINESE, "Китайский", "ZH"),
    SPANISH("es", TranslateLanguage.SPANISH, ScriptType.LATIN, "Испанский", "ES"),
    GERMAN("de", TranslateLanguage.GERMAN, ScriptType.LATIN, "Немецкий", "DE"),
    FRENCH("fr", TranslateLanguage.FRENCH, ScriptType.LATIN, "Французский", "FR"),
    PORTUGUESE("pt", TranslateLanguage.PORTUGUESE, ScriptType.LATIN, "Португальский", "PT"),
    TURKISH("tr", TranslateLanguage.TURKISH, ScriptType.LATIN, "Турецкий", "TR");

    companion object {
        fun fromCode(code: String): SourceLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class TargetLanguage(
    val code: String,
    val mlkitTranslateCode: String,
    val labelRu: String,
    val badge: String
) {
    RUSSIAN("ru", TranslateLanguage.RUSSIAN, "Русский", "RU"),
    ENGLISH("en", TranslateLanguage.ENGLISH, "Английский", "EN"),
    UKRAINIAN("uk", TranslateLanguage.UKRAINIAN, "Украинский", "UK"),
    SPANISH("es", TranslateLanguage.SPANISH, "Испанский", "ES"),
    GERMAN("de", TranslateLanguage.GERMAN, "Немецкий", "DE"),
    FRENCH("fr", TranslateLanguage.FRENCH, "Французский", "FR");

    companion object {
        fun fromCode(code: String): TargetLanguage =
            entries.firstOrNull { it.code == code } ?: RUSSIAN
    }
}

enum class CaptureZone(
    val id: String,
    val labelRu: String,
    val hintRu: String
) {
    FULL_SCREEN("full", "Весь экран", "Диалоги, меню и интерфейс целиком"),
    BOTTOM_DIALOGUE("bottom", "Диалоги снизу", "Нижние 42% экрана для RPG и новелл"),
    CENTER_ACTION("center", "Центр экрана", "Квесты, всплывающие окна и подсказки"),
    TOP_BAR("top", "Верхняя зона", "Верхние 34% экрана, задания и заголовки");

    companion object {
        fun fromId(id: String): CaptureZone =
            entries.firstOrNull { it.id == id } ?: FULL_SCREEN
    }
}

enum class TranslationEngine(
    val id: String,
    val modelId: String?,
    val labelRu: String,
    val subtitleRu: String
) {
    GEMINI_LITE(
        id = "gemini_lite",
        modelId = "gemini-3.5-flash-lite",
        labelRu = "Gemini Lite (Быстрый)",
        subtitleRu = "Мгновенный перевод игровых шрифтов (бесплатный тариф)"
    ),
    GEMINI_FLASH(
        id = "gemini_flash",
        modelId = "gemini-3.8-flash",
        labelRu = "Gemini 3.8 Flash",
        subtitleRu = "Глубокое понимание сюжета и сленга (бесплатный тариф)"
    ),
    OFFLINE_MLKIT(
        id = "offline_mlkit",
        modelId = null,
        labelRu = "Офлайн (На устройстве)",
        subtitleRu = "Без интернета и ограничений через ML Kit"
    );

    companion object {
        fun fromId(id: String): TranslationEngine =
            entries.firstOrNull { it.id == id } ?: GEMINI_LITE
    }
}

data class HudSettings(
    val sourceLanguage: SourceLanguage = SourceLanguage.AUTO,
    val targetLanguage: TargetLanguage = TargetLanguage.RUSSIAN,
    val captureZone: CaptureZone = CaptureZone.FULL_SCREEN,
    val engine: TranslationEngine = TranslationEngine.GEMINI_LITE,
    val scanIntervalMs: Long = 1300L,
    val hudOpacity: Float = 0.88f,
    val hudFontSizeSp: Float = 15f,
    val showOriginalText: Boolean = false,
    val ghostMode: Boolean = false
)

data class TranslationRecord(
    val id: String,
    val originalText: String,
    val translatedText: String,
    val detectedLang: String,
    val targetLang: String,
    val engineUsed: String,
    val timestampMs: Long
)

sealed interface ServiceStatus {
    data object Idle : ServiceStatus
    data class Running(
        val isPaused: Boolean,
        val statusMessage: String,
        val isTranslating: Boolean = false
    ) : ServiceStatus
    data class Error(val message: String) : ServiceStatus
}

sealed interface ScreenshotTestState {
    data object Idle : ScreenshotTestState
    data object Loading : ScreenshotTestState
    data class Success(val record: TranslationRecord) : ScreenshotTestState
    data class Error(val message: String) : ScreenshotTestState
}
