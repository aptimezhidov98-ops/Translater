package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.ScriptType
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationEngine
import com.example.model.TranslationRecord
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "TranslationEngineMgr"

suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { result ->
        if (cont.isActive) cont.resume(result)
    }
    addOnFailureListener { exception ->
        if (cont.isActive) cont.resumeWithException(exception)
    }
    addOnCanceledListener {
        if (cont.isActive) cont.cancel()
    }
}

sealed interface ScreenAnalysisOutcome {
    data object NoTextFound : ScreenAnalysisOutcome
    data object SameLanguageSkipped : ScreenAnalysisOutcome
    data class Translated(val record: TranslationRecord) : ScreenAnalysisOutcome
}

class TranslationEngineManager {

    private val latinRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }
    private val japaneseRecognizer by lazy {
        TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
    }
    private val koreanRecognizer by lazy {
        TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
    }
    private val chineseRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private val languageIdentifier by lazy {
        LanguageIdentification.getClient()
    }
    private val modelManager by lazy {
        RemoteModelManager.getInstance()
    }
    private val translatorCache = ConcurrentHashMap<String, com.google.mlkit.nl.translate.Translator>()

    private val translationJsonSchema = Schema.obj(
        properties = mapOf(
            "hasGameText" to Schema.boolean(
                description = "True if the image contains readable game dialogue, quest text, or UI labels"
            ),
            "detectedLanguage" to Schema.string(
                description = "Two-letter ISO 639-1 code of the detected text (e.g. en, ja, ko, zh, ru)"
            ),
            "originalText" to Schema.string(
                description = "Main readable game text or dialogue extracted from the screenshot"
            ),
            "translatedText" to Schema.string(
                description = "Natural, concise translation into the requested target language suitable for floating game subtitles"
            )
        ),
        optionalProperties = listOf("originalText", "translatedText")
    )

    private val geminiLiteModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = translationJsonSchema
                temperature = 0.2f
            }
        )
    }

    private val geminiFlashModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = translationJsonSchema
                temperature = 0.2f
            }
        )
    }

    fun prepareFrameForZone(
        fullScreenBitmap: Bitmap,
        zone: CaptureZone,
        overlayScreenRect: Rect?,
        screenWidth: Int,
        screenHeight: Int
    ): Bitmap {
        val bw = fullScreenBitmap.width
        val bh = fullScreenBitmap.height

        // First mask out our own floating HUD overlay on a mutable copy so it never translates itself
        val maskedFull = fullScreenBitmap.copy(Bitmap.Config.ARGB_8888, true)
        if (overlayScreenRect != null && screenWidth > 0 && screenHeight > 0) {
            val scaleX = bw.toFloat() / screenWidth.toFloat()
            val scaleY = bh.toFloat() / screenHeight.toFloat()
            val canvas = Canvas(maskedFull)
            val paint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.FILL
            }
            val left = (overlayScreenRect.left * scaleX - 6f).coerceIn(0f, bw.toFloat())
            val top = (overlayScreenRect.top * scaleY - 6f).coerceIn(0f, bh.toFloat())
            val right = (overlayScreenRect.right * scaleX + 6f).coerceIn(0f, bw.toFloat())
            val bottom = (overlayScreenRect.bottom * scaleY + 6f).coerceIn(0f, bh.toFloat())
            if (right > left && bottom > top) {
                canvas.drawRect(left, top, right, bottom, paint)
            }
        }

        val (cropTopFrac, cropHeightFrac) = when (zone) {
            CaptureZone.FULL_SCREEN -> 0.04f to 0.92f
            CaptureZone.BOTTOM_DIALOGUE -> 0.56f to 0.42f
            CaptureZone.CENTER_ACTION -> 0.25f to 0.50f
            CaptureZone.TOP_BAR -> 0.03f to 0.33f
        }

        val y = (bh * cropTopFrac).toInt().coerceIn(0, bh - 1)
        val h = (bh * cropHeightFrac).toInt().coerceIn(1, bh - y)
        val cropped = Bitmap.createBitmap(maskedFull, 0, y, bw, h)
        if (cropped !== maskedFull) {
            maskedFull.recycle()
        }
        return cropped
    }

    fun computeLuminanceSignature(bitmap: Bitmap): ByteArray {
        val gridW = 40
        val gridH = 24
        val scaled = Bitmap.createScaledBitmap(bitmap, gridW, gridH, false)
        val pixels = IntArray(gridW * gridH)
        scaled.getPixels(pixels, 0, gridW, 0, 0, gridW, gridH)
        if (scaled !== bitmap) scaled.recycle()

        val luma = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            luma[i] = (((r * 3 + g * 6 + b) / 10) and 0xFF).toByte()
        }
        return luma
    }

    fun isVisuallyDifferent(sigA: ByteArray?, sigB: ByteArray?, minMeanDelta: Float = 5.5f): Boolean {
        if (sigA == null || sigB == null || sigA.size != sigB.size) return true
        var sum = 0L
        var changedCells = 0
        for (i in sigA.indices) {
            val diff = abs((sigA[i].toInt() and 0xFF) - (sigB[i].toInt() and 0xFF))
            sum += diff
            if (diff > 18) changedCells++
        }
        val meanDelta = sum.toFloat() / sigA.size.toFloat()
        return meanDelta >= minMeanDelta || changedCells >= (sigA.size * 0.08f)
    }

    fun isTextSignificantlyDifferent(prev: String, curr: String): Boolean {
        val normPrev = normalizeForComparison(prev)
        val normCurr = normalizeForComparison(curr)
        if (normCurr.isBlank()) return false
        if (normPrev.isBlank()) return true
        if (normPrev == normCurr) return false

        val tokensPrev = normPrev.split(" ").filter { it.length >= 2 }.toSet()
        val tokensCurr = normCurr.split(" ").filter { it.length >= 2 }.toSet()
        if (tokensPrev.isEmpty() || tokensCurr.isEmpty()) {
            val maxLen = max(normPrev.length, normCurr.length)
            val prefixMatch = normPrev.commonPrefixWith(normCurr).length
            return prefixMatch.toFloat() / maxLen.toFloat() < 0.80f
        }
        val intersection = tokensPrev.intersect(tokensCurr).size
        val union = tokensPrev.union(tokensCurr).size
        val jaccard = intersection.toFloat() / union.toFloat()
        return jaccard < 0.78f
    }

    private fun normalizeForComparison(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    suspend fun recognizeLocalText(bitmap: Bitmap, script: ScriptType): String {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val recognizer = when (script) {
            ScriptType.LATIN -> latinRecognizer
            ScriptType.JAPANESE -> japaneseRecognizer
            ScriptType.KOREAN -> koreanRecognizer
            ScriptType.CHINESE -> chineseRecognizer
        }
        val visionText = recognizer.process(inputImage).awaitResult()
        // Filter tiny 1-2 char UI noise like "HP", "0", "x" when full sentence blocks exist
        val blocks = visionText.textBlocks
            .map { it.text.trim() }
            .filter { it.length >= 2 }
        return blocks.joinToString("\n").trim()
    }

    suspend fun translateBitmap(
        bitmap: Bitmap,
        settings: HudSettings,
        ocrHint: String? = null
    ): ScreenAnalysisOutcome {
        val downscaled = downscaleForInference(bitmap, maxSide = 1080)
        try {
            return when (settings.engine) {
                TranslationEngine.GEMINI_LITE, TranslationEngine.GEMINI_FLASH -> {
                    translateWithGemini(downscaled, settings, ocrHint)
                }
                TranslationEngine.OFFLINE_MLKIT -> {
                    translateWithMlKitOffline(downscaled, settings, ocrHint)
                }
            }
        } finally {
            if (downscaled !== bitmap) {
                downscaled.recycle()
            }
        }
    }

    private suspend fun translateWithGemini(
        bitmap: Bitmap,
        settings: HudSettings,
        ocrHint: String?
    ): ScreenAnalysisOutcome {
        val model = if (settings.engine == TranslationEngine.GEMINI_FLASH) {
            geminiFlashModel
        } else {
            geminiLiteModel
        }

        val sourceInstruction = if (settings.sourceLanguage == SourceLanguage.AUTO) {
            "Auto-detect the source language of the game text."
        } else {
            "The primary game text language is likely ${settings.sourceLanguage.labelRu} (${settings.sourceLanguage.code})."
        }

        val hintLine = if (!ocrHint.isNullOrBlank()) {
            "\nLocal OCR pre-scan hint (may have minor errors, trust the image): \"$ocrHint\""
        } else {
            ""
        }

        val prompt = """
            You are an expert real-time video game translator creating concise floating subtitles.
            Analyze the game screen image. Focus on dialogue boxes, quest objectives, story narration, or important menu buttons.
            Ignore tiny status numbers, FPS counters, clocks, battery icons, or decorative watermarks.
            $sourceInstruction
            Translate the meaningful game text naturally into ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}).
            If all readable text is already in ${settings.targetLanguage.code}, or there is no meaningful readable text, set hasGameText to false.
            Keep translatedText clear, natural, and concise so the player can read it while playing.$hintLine
        """.trimIndent()

        try {
            val response = withTimeout(45_000L) {
                model.generateContent(
                    content {
                        image(bitmap)
                        text(prompt)
                    }
                )
            }
            val rawJson = response.text
                ?: throw IllegalStateException("Gemini вернул пустой ответ.")
            val json = JSONObject(rawJson)
            val hasText = json.optBoolean("hasGameText", false)
            if (!hasText) return ScreenAnalysisOutcome.NoTextFound

            val detectedLang = json.optString("detectedLanguage", settings.sourceLanguage.code)
                .lowercase()
                .ifBlank { settings.sourceLanguage.code }
            val originalText = json.optString("originalText", "").trim()
            val translatedText = json.optString("translatedText", "").trim()

            if (translatedText.isBlank()) return ScreenAnalysisOutcome.NoTextFound
            if (detectedLang == settings.targetLanguage.code &&
                originalText.equals(translatedText, ignoreCase = true)
            ) {
                return ScreenAnalysisOutcome.SameLanguageSkipped
            }

            return ScreenAnalysisOutcome.Translated(
                TranslationRecord(
                    id = UUID.randomUUID().toString(),
                    originalText = originalText.ifBlank { ocrHint.orEmpty() },
                    translatedText = translatedText,
                    detectedLang = detectedLang.uppercase(),
                    targetLang = settings.targetLanguage.badge,
                    engineUsed = settings.engine.labelRu,
                    timestampMs = System.currentTimeMillis()
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini translation timed out", e)
            throw IllegalStateException("Превышено время ожидания ответа Gemini (45с).", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini translation failed", e)
            throw e
        }
    }

    private suspend fun translateWithMlKitOffline(
        bitmap: Bitmap,
        settings: HudSettings,
        preScannedText: String?
    ): ScreenAnalysisOutcome {
        val rawText = if (!preScannedText.isNullOrBlank()) {
            preScannedText
        } else {
            recognizeLocalText(bitmap, settings.sourceLanguage.script)
        }
        if (rawText.isBlank()) return ScreenAnalysisOutcome.NoTextFound

        val resolvedSourceCode = if (settings.sourceLanguage.mlkitTranslateCode != null) {
            settings.sourceLanguage.mlkitTranslateCode
        } else {
            val detected = languageIdentifier.identifyLanguage(rawText).awaitResult()
            if (detected == "und") TranslateLanguage.ENGLISH else TranslateLanguage.fromLanguageTag(detected) ?: TranslateLanguage.ENGLISH
        }

        val targetCode = settings.targetLanguage.mlkitTranslateCode
        if (resolvedSourceCode == targetCode) {
            return ScreenAnalysisOutcome.SameLanguageSkipped
        }

        val key = "${resolvedSourceCode}_$targetCode"
        val translator = translatorCache.getOrPut(key) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(resolvedSourceCode)
                .setTargetLanguage(targetCode)
                .build()
            Translation.getClient(options)
        }

        val conditions = DownloadConditions.Builder().build()
        translator.downloadModelIfNeeded(conditions).awaitResult()
        val translated = translator.translate(rawText).awaitResult().trim()

        if (translated.isBlank()) return ScreenAnalysisOutcome.NoTextFound

        return ScreenAnalysisOutcome.Translated(
            TranslationRecord(
                id = UUID.randomUUID().toString(),
                originalText = rawText,
                translatedText = translated,
                detectedLang = resolvedSourceCode.uppercase(),
                targetLang = settings.targetLanguage.badge,
                engineUsed = settings.engine.labelRu,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getDownloadedMlKitLanguageCodes(): Set<String> {
        val models = modelManager.getDownloadedModels(TranslateRemoteModel::class.java).awaitResult()
        return models.map { it.language }.toSet()
    }

    suspend fun downloadOfflineLanguageModel(langCode: String) {
        val model = TranslateRemoteModel.Builder(langCode).build()
        val conditions = DownloadConditions.Builder().build()
        modelManager.download(model, conditions).awaitResult()
    }

    suspend fun deleteOfflineLanguageModel(langCode: String) {
        val model = TranslateRemoteModel.Builder(langCode).build()
        modelManager.deleteDownloadedModel(model).awaitResult()
    }

    private fun downscaleForInference(bitmap: Bitmap, maxSide: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxSide) return bitmap
        val ratio = maxSide.toFloat() / longest.toFloat()
        val newW = max(1, (w * ratio).toInt())
        val newH = max(1, (h * ratio).toInt())
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    fun release() {
        runCatching { latinRecognizer.close() }
        runCatching { japaneseRecognizer.close() }
        runCatching { koreanRecognizer.close() }
        runCatching { chineseRecognizer.close() }
        runCatching { languageIdentifier.close() }
        translatorCache.values.forEach { runCatching { it.close() } }
        translatorCache.clear()
    }
}
