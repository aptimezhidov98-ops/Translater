package com.example.model

import android.graphics.Rect
import com.google.mlkit.nl.translate.TranslateLanguage

enum class ScriptType {
    LATIN,
    JAPANESE,
    KOREAN,
    CHINESE
}

enum class OverlayDisplayMode(
    val id: String,
    val labelRu: String,
    val descriptionRu: String
) {
    FLOATING_CARD(
        id = "floating_card",
        labelRu = "Отдельное окно (HUD)",
        descriptionRu = "Перевод показывается в перетаскиваемом окне поверх игры"
    ),
    IN_PLACE_REPLACE(
        id = "in_place_replace",
        labelRu = "Поверх текста на экране",
        descriptionRu = "Оригинальный текст скрывается подложкой, а перевод рисуется прямо на его месте"
    );

    companion object {
        fun fromId(id: String): OverlayDisplayMode =
            entries.firstOrNull { it.id == id } ?: FLOATING_CARD
    }
}

enum class SourceLanguage(
    val code: String,
    val mlkitTranslateCode: String?,
    val deepLCode: String?,
    val script: ScriptType,
    val labelRu: String,
    val badge: String
) {
    AUTO("auto", null, null, ScriptType.LATIN, "Автоопределение", "AUTO"),
    ENGLISH("en", TranslateLanguage.ENGLISH, "EN", ScriptType.LATIN, "Английский", "EN"),
    JAPANESE("ja", TranslateLanguage.JAPANESE, "JA", ScriptType.JAPANESE, "Японский", "JA"),
    KOREAN("ko", TranslateLanguage.KOREAN, "KO", ScriptType.KOREAN, "Корейский", "KO"),
    CHINESE("zh", TranslateLanguage.CHINESE, "ZH", ScriptType.CHINESE, "Китайский", "ZH"),
    SPANISH("es", TranslateLanguage.SPANISH, "ES", ScriptType.LATIN, "Испанский", "ES"),
    GERMAN("de", TranslateLanguage.GERMAN, "DE", ScriptType.LATIN, "Немецкий", "DE"),
    FRENCH("fr", TranslateLanguage.FRENCH, "FR", ScriptType.LATIN, "Французский", "FR"),
    PORTUGUESE("pt", TranslateLanguage.PORTUGUESE, "PT", ScriptType.LATIN, "Португальский", "PT"),
    TURKISH("tr", TranslateLanguage.TURKISH, "TR", ScriptType.LATIN, "Турецкий", "TR");

    companion object {
        fun fromCode(code: String): SourceLanguage =
            entries.firstOrNull { it.code == code } ?: AUTO
    }
}

enum class TargetLanguage(
    val code: String,
    val mlkitTranslateCode: String,
    val deepLCode: String,
    val labelRu: String,
    val badge: String
) {
    RUSSIAN("ru", TranslateLanguage.RUSSIAN, "RU", "Русский", "RU"),
    ENGLISH("en", TranslateLanguage.ENGLISH, "EN-US", "Английский", "EN"),
    UKRAINIAN("uk", TranslateLanguage.UKRAINIAN, "UK", "Украинский", "UK"),
    SPANISH("es", TranslateLanguage.SPANISH, "ES", "Испанский", "ES"),
    GERMAN("de", TranslateLanguage.GERMAN, "DE", "Немецкий", "DE"),
    FRENCH("fr", TranslateLanguage.FRENCH, "FR", "Французский", "FR");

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

enum class TranslationProvider(
    val id: String,
    val labelRu: String,
    val subtitleRu: String,
    val requiresApiKey: Boolean,
    val defaultEndpoint: String,
    val defaultModel: String,
    val keyHint: String
) {
    OPENAI(
        id = "openai",
        labelRu = "OpenAI (GPT-4o mini / 4o)",
        subtitleRu = "Распознавание сложных игровых шрифтов и контекстный перевод по вашему ключу",
        requiresApiKey = true,
        defaultEndpoint = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o-mini",
        keyHint = "sk-..."
    ),
    DEEPL(
        id = "deepl",
        labelRu = "DeepL (Free / Pro)",
        subtitleRu = "Естественный перевод; бесплатный ключ до 500 000 символов в месяц",
        requiresApiKey = true,
        defaultEndpoint = "https://api-free.deepl.com/v2/translate",
        defaultModel = "deepl",
        keyHint = "xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx:fx"
    ),
    GROQ(
        id = "groq",
        labelRu = "Groq (Быстрый / Бесплатный)",
        subtitleRu = "Молниеносный перевод на моделях Llama через бесплатный API-ключ Groq",
        requiresApiKey = true,
        defaultEndpoint = "https://api.groq.com/openai/v1/chat/completions",
        defaultModel = "llama-3.3-70b-versatile",
        keyHint = "gsk_..."
    ),
    OPENROUTER(
        id = "openrouter",
        labelRu = "OpenRouter",
        subtitleRu = "Доступ к десяткам моделей (включая бесплатные :free) по одному ключу",
        requiresApiKey = true,
        defaultEndpoint = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "openai/gpt-4o-mini",
        keyHint = "sk-or-v1-..."
    ),
    CUSTOM_OPENAI(
        id = "custom_openai",
        labelRu = "Свой сервер (OpenAI-совместимый)",
        subtitleRu = "DeepSeek, Mistral, Together или локальный Ollama / LM Studio",
        requiresApiKey = false,
        defaultEndpoint = "https://api.deepseek.com/v1/chat/completions",
        defaultModel = "deepseek-chat",
        keyHint = "Необязательно для локального сервера"
    ),
    OFFLINE_MLKIT(
        id = "offline_mlkit",
        labelRu = "Офлайн (На устройстве)",
        subtitleRu = "Полностью бесплатно, без интернета и без API-ключей (ML Kit)",
        requiresApiKey = false,
        defaultEndpoint = "",
        defaultModel = "",
        keyHint = ""
    );

    companion object {
        fun fromId(id: String): TranslationProvider =
            entries.firstOrNull { it.id == id } ?: OPENAI
    }
}

data class HudSettings(
    val overlayDisplayMode: OverlayDisplayMode = OverlayDisplayMode.FLOATING_CARD,
    val sourceLanguage: SourceLanguage = SourceLanguage.AUTO,
    val targetLanguage: TargetLanguage = TargetLanguage.RUSSIAN,
    val captureZone: CaptureZone = CaptureZone.FULL_SCREEN,
    val provider: TranslationProvider = TranslationProvider.OPENAI,
    val apiKeys: Map<String, String> = emptyMap(),
    val providerModels: Map<String, String> = emptyMap(),
    val customEndpointUrl: String = TranslationProvider.CUSTOM_OPENAI.defaultEndpoint,
    val scanIntervalMs: Long = 800L,
    val hudOpacity: Float = 1.0f,
    val inPlaceBgOpacity: Float = 1.0f,
    val hudFontSizeSp: Float = 15f,
    val showOriginalText: Boolean = false,
    val ghostMode: Boolean = false
) {
    fun activeApiKey(): String = apiKeys[provider.id]?.trim().orEmpty()

    fun activeModel(): String =
        providerModels[provider.id]?.trim()?.takeIf { it.isNotBlank() } ?: provider.defaultModel

    fun isProviderReady(): Boolean = when (provider) {
        TranslationProvider.OFFLINE_MLKIT -> true
        TranslationProvider.CUSTOM_OPENAI -> customEndpointUrl.trim().startsWith("http")
        else -> activeApiKey().isNotBlank()
    }
}

data class TranslationRecord(
    val id: String,
    val originalText: String,
    val translatedText: String,
    val detectedLang: String,
    val targetLang: String,
    val engineUsed: String,
    val timestampMs: Long
)

data class InPlaceTextPatch(
    val screenRect: Rect,
    val backgroundColor: Int,
    val textColor: Int,
    val originalText: String,
    val translatedText: String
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

sealed interface ApiKeyTestState {
    data object Idle : ApiKeyTestState
    data object Testing : ApiKeyTestState
    data class Success(val message: String) : ApiKeyTestState
    data class Error(val message: String) : ApiKeyTestState
}
