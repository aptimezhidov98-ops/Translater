package com.example.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.util.Base64
import android.util.Log
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.InPlaceTextPatch
import com.example.model.ScriptType
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationProvider
import com.example.model.TranslationRecord
import com.google.android.gms.tasks.Task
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "TranslationEngineMgr"
private val WORD_PATTERN = Regex("\\p{L}{2,}")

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

data class InPlaceTranslationOutcome(
    val patches: List<InPlaceTextPatch>,
    val summaryRecord: TranslationRecord?
)

data class RecognizedBlock(
    val text: String,
    val zoneRect: Rect,
    val screenRect: Rect,
    val sampledBgColor: Int,
    val contrastTextColor: Int
)

data class BlockStamp(
    val screenRect: Rect,
    val normalizedText: String
)

data class ZoneCropResult(
    val bitmap: Bitmap,
    val cropTopPx: Int,
    val fullBitmapWidth: Int,
    val fullBitmapHeight: Int
)

class TranslationEngineManager {

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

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

    private data class CachedTranslationEntry(
        val rawText: String,
        val normalizedText: String,
        val translatedText: String,
        val detectedLang: String
    )

    private val sessionCacheLock = Any()
    private val sessionBucketMaps = HashMap<String, LinkedHashMap<String, CachedTranslationEntry>>()

    private fun sessionBucketKey(settings: HudSettings): String =
        "${settings.provider.id}|${settings.sourceLanguage.code}|${settings.targetLanguage.code}"

    private fun lookupSessionTranslation(rawText: String, settings: HudSettings): CachedTranslationEntry? {
        val norm = normalizeForComparison(rawText)
        if (norm.isBlank()) return null
        val bucketKey = sessionBucketKey(settings)
        synchronized(sessionCacheLock) {
            val map = sessionBucketMaps[bucketKey] ?: return null
            map[norm]?.let { exact ->
                if (extractDigitsSignature(exact.rawText) == extractDigitsSignature(rawText)) {
                    return exact
                }
            }
            val entries = map.values.toList()
            for (i in entries.indices.reversed()) {
                val entry = entries[i]
                if (isBlockTextEquivalent(entry.rawText, rawText)) {
                    return entry
                }
            }
            return null
        }
    }

    private fun putSessionTranslation(
        rawText: String,
        translatedText: String,
        detectedLang: String,
        settings: HudSettings
    ) {
        val norm = normalizeForComparison(rawText)
        if (norm.isBlank() || translatedText.isBlank()) return
        val bucketKey = sessionBucketKey(settings)
        synchronized(sessionCacheLock) {
            val map = sessionBucketMaps.getOrPut(bucketKey) {
                object : LinkedHashMap<String, CachedTranslationEntry>(64, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedTranslationEntry>?): Boolean {
                        return size > 160
                    }
                }
            }
            map[norm] = CachedTranslationEntry(
                rawText = rawText,
                normalizedText = norm,
                translatedText = translatedText,
                detectedLang = detectedLang
            )
        }
    }

    fun clearSessionTranslationCache() {
        synchronized(sessionCacheLock) {
            sessionBucketMaps.clear()
        }
    }

    private fun requireKey(settings: HudSettings): String {
        val key = settings.activeApiKey()
        if (settings.provider.requiresApiKey && key.isBlank()) {
            throw IllegalStateException(
                "Не указан API-ключ для ${settings.provider.labelRu}. Введите свой ключ в разделе «Настройки» или выберите «Офлайн (На устройстве)»."
            )
        }
        return key
    }

    private fun resolveEndpoint(settings: HudSettings): String {
        return when (settings.provider) {
            TranslationProvider.CUSTOM_OPENAI -> {
                val url = settings.customEndpointUrl.trim()
                if (!url.startsWith("http")) {
                    throw IllegalStateException("Укажите корректный URL сервера (http:// или https://) в Настройках.")
                }
                if (url.endsWith("/chat/completions")) url
                else if (url.endsWith("/v1")) "$url/chat/completions"
                else if (url.endsWith("/")) "${url}chat/completions"
                else url
            }
            TranslationProvider.DEEPL -> {
                val key = settings.activeApiKey()
                if (key.endsWith(":fx")) {
                    "https://api-free.deepl.com/v2/translate"
                } else {
                    "https://api.deepl.com/v2/translate"
                }
            }
            else -> settings.provider.defaultEndpoint
        }
    }

    fun prepareFrameForZone(
        fullScreenBitmap: Bitmap,
        zone: CaptureZone,
        overlayRectsInScreen: List<Rect>,
        screenWidth: Int,
        screenHeight: Int
    ): ZoneCropResult {
        val bw = fullScreenBitmap.width
        val bh = fullScreenBitmap.height

        val (cropTopFrac, cropHeightFrac) = when (zone) {
            CaptureZone.FULL_SCREEN -> 0.03f to 0.94f
            CaptureZone.BOTTOM_DIALOGUE -> 0.56f to 0.42f
            CaptureZone.CENTER_ACTION -> 0.25f to 0.50f
            CaptureZone.TOP_BAR -> 0.03f to 0.33f
        }

        val y = (bh * cropTopFrac).toInt().coerceIn(0, (bh - 1).coerceAtLeast(0))
        val h = (bh * cropHeightFrac).toInt().coerceIn(1, (bh - y).coerceAtLeast(1))

        val baseCropped = Bitmap.createBitmap(fullScreenBitmap, 0, y, bw, h)
        val resultBitmap = if (overlayRectsInScreen.isNotEmpty() && screenWidth > 0 && screenHeight > 0) {
            val scaleX = bw.toFloat() / screenWidth.toFloat()
            val scaleY = bh.toFloat() / screenHeight.toFloat()
            val mutableCrop = if (baseCropped.isMutable) {
                baseCropped
            } else {
                baseCropped.copy(Bitmap.Config.ARGB_8888, true).also {
                    if (it !== baseCropped) baseCropped.recycle()
                }
            }
            val canvas = Canvas(mutableCrop)
            val paint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.FILL
            }
            overlayRectsInScreen.forEach { rect ->
                val left = (rect.left * scaleX - 4f).coerceIn(0f, bw.toFloat())
                val top = (rect.top * scaleY - 4f - y).coerceIn(0f, h.toFloat())
                val right = (rect.right * scaleX + 4f).coerceIn(0f, bw.toFloat())
                val bottom = (rect.bottom * scaleY + 4f - y).coerceIn(0f, h.toFloat())
                if (right > left && bottom > top) {
                    canvas.drawRect(left, top, right, bottom, paint)
                }
            }
            mutableCrop
        } else {
            baseCropped
        }

        return ZoneCropResult(
            bitmap = resultBitmap,
            cropTopPx = y,
            fullBitmapWidth = bw,
            fullBitmapHeight = bh
        )
    }

    fun computeLuminanceSignature(bitmap: Bitmap): ByteArray {
        val gridW = 64
        val gridH = 48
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

    fun computeSignatureFromZoneCrop(
        crop: ZoneCropResult,
        overlayRectsInScreen: List<Rect>,
        screenWidth: Int,
        screenHeight: Int
    ): ByteArray {
        if (overlayRectsInScreen.isEmpty() || screenWidth <= 0 || screenHeight <= 0) {
            return computeLuminanceSignature(crop.bitmap)
        }
        val targetBitmap = if (crop.bitmap.isMutable) {
            crop.bitmap
        } else {
            crop.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        }
        val scaleX = crop.fullBitmapWidth.toFloat() / screenWidth.toFloat()
        val scaleY = crop.fullBitmapHeight.toFloat() / screenHeight.toFloat()
        val bw = targetBitmap.width.toFloat()
        val bh = targetBitmap.height.toFloat()
        val canvas = Canvas(targetBitmap)
        val paint = Paint().apply {
            color = Color.BLACK
            style = Paint.Style.FILL
        }
        overlayRectsInScreen.forEach { rect ->
            val left = (rect.left * scaleX - 4f).coerceIn(0f, bw)
            val top = (rect.top * scaleY - 4f - crop.cropTopPx).coerceIn(0f, bh)
            val right = (rect.right * scaleX + 4f).coerceIn(0f, bw)
            val bottom = (rect.bottom * scaleY + 4f - crop.cropTopPx).coerceIn(0f, bh)
            if (right > left && bottom > top) {
                canvas.drawRect(left, top, right, bottom, paint)
            }
        }
        return try {
            computeLuminanceSignature(targetBitmap)
        } finally {
            if (targetBitmap !== crop.bitmap && !targetBitmap.isRecycled) {
                targetBitmap.recycle()
            }
        }
    }

    fun isVisuallyDifferent(
        sigA: ByteArray?,
        sigB: ByteArray?,
        minMeanDelta: Float = 1.6f,
        minChangedFraction: Float = 0.008f
    ): Boolean {
        if (sigA == null || sigB == null || sigA.size != sigB.size) return true
        var sum = 0L
        var changedCells = 0
        for (i in sigA.indices) {
            val diff = abs((sigA[i].toInt() and 0xFF) - (sigB[i].toInt() and 0xFF))
            sum += diff
            if (diff > 11) changedCells++
        }
        val meanDelta = sum.toFloat() / sigA.size.toFloat()
        val thresholdCells = max(10, (sigA.size * minChangedFraction).roundToInt())
        return meanDelta >= minMeanDelta || changedCells >= thresholdCells
    }

    fun hasInPlaceBlocksChanged(
        prevStamps: List<BlockStamp>,
        currBlocks: List<RecognizedBlock>
    ): Boolean {
        if (prevStamps.size != currBlocks.size) return true
        if (currBlocks.isEmpty()) return false

        val matchedPrev = BooleanArray(prevStamps.size)
        for (block in currBlocks) {
            val normCurr = normalizeForComparison(block.text)
            if (normCurr.isBlank()) continue
            var foundMatch = false
            for (i in prevStamps.indices) {
                if (matchedPrev[i]) continue
                val prev = prevStamps[i]
                if (prev.normalizedText == normCurr && rectsAreClose(prev.screenRect, block.screenRect)) {
                    matchedPrev[i] = true
                    foundMatch = true
                    break
                }
            }
            if (!foundMatch) return true
        }
        return false
    }

    fun buildBlockStamps(blocks: List<RecognizedBlock>): List<BlockStamp> =
        blocks.map { BlockStamp(Rect(it.screenRect), normalizeForComparison(it.text)) }

    private fun rectsAreClose(a: Rect, b: Rect): Boolean {
        return abs(a.centerX() - b.centerX()) <= 34 &&
            abs(a.centerY() - b.centerY()) <= 34 &&
            abs(a.width() - b.width()) <= 48 &&
            abs(a.height() - b.height()) <= 36
    }

    private fun rectsHaveHighOverlap(a: Rect, b: Rect): Boolean {
        return abs(a.centerX() - b.centerX()) <= 16 &&
            abs(a.centerY() - b.centerY()) <= 16 &&
            abs(a.width() - b.width()) <= 20 &&
            abs(a.height() - b.height()) <= 18
    }

    fun rectsOverlapSubstantially(a: Rect, b: Rect): Boolean {
        if (rectsAreClose(a, b)) return true
        val left = max(a.left, b.left)
        val top = max(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return false
        val interArea = (right - left).toLong() * (bottom - top).toLong()
        val minArea = minOf(
            a.width().coerceAtLeast(1).toLong() * a.height().coerceAtLeast(1).toLong(),
            b.width().coerceAtLeast(1).toLong() * b.height().coerceAtLeast(1).toLong()
        )
        return interArea * 100L >= minArea * 35L
    }

    fun isBlockTextEquivalent(prevRaw: String, currRaw: String): Boolean {
        val normA = normalizeForComparison(prevRaw)
        val normB = normalizeForComparison(currRaw)
        if (normA.isBlank() || normB.isBlank()) return normA == normB
        if (normA == normB) return true

        val digitsA = extractDigitsSignature(prevRaw)
        val digitsB = extractDigitsSignature(currRaw)
        if (digitsA != digitsB) return false

        val spacelessA = normA.replace(" ", "")
        val spacelessB = normB.replace(" ", "")
        if (spacelessA == spacelessB) return true

        val minSpaceless = minOf(spacelessA.length, spacelessB.length)
        val maxSpaceless = max(spacelessA.length, spacelessB.length)
        if (minSpaceless >= 6) {
            val dist = boundedLevenshtein(spacelessA, spacelessB, maxAllowed = 2)
            if (dist in 0..1) return true
            if (dist == 2 && minSpaceless >= 12 && dist.toFloat() / maxSpaceless.toFloat() <= 0.15f) {
                return true
            }
        }

        val tokensA = normA.split(" ").filter { it.length >= 2 }
        val tokensB = normB.split(" ").filter { it.length >= 2 }
        if (tokensA.isNotEmpty() && tokensB.isNotEmpty() && abs(tokensA.size - tokensB.size) <= 1) {
            val usedB = BooleanArray(tokensB.size)
            var matched = 0
            for (ta in tokensA) {
                var hit = false
                for (j in tokensB.indices) {
                    if (usedB[j]) continue
                    val tb = tokensB[j]
                    if (ta == tb || (minOf(ta.length, tb.length) >= 4 && editDistanceAtMostOne(ta, tb))) {
                        usedB[j] = true
                        hit = true
                        break
                    }
                }
                if (hit) matched++
            }
            val denom = max(tokensA.size, tokensB.size)
            if (matched.toFloat() / denom.toFloat() >= 0.85f) return true
        }
        return false
    }

    private fun boundedLevenshtein(a: String, b: String, maxAllowed: Int): Int {
        if (abs(a.length - b.length) > maxAllowed) return maxAllowed + 1
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            var rowMin = curr[0]
            val ai = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ai == b[j - 1]) 0 else 1
                val v = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + cost
                )
                curr[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > maxAllowed) return maxAllowed + 1
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    private fun extractDigitsSignature(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw) {
            if (ch.isDigit()) sb.append(ch)
        }
        return sb.toString()
    }

    private fun editDistanceAtMostOne(a: String, b: String): Boolean {
        val lenDiff = abs(a.length - b.length)
        if (lenDiff > 1) return false
        var i = 0
        var j = 0
        var diffs = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) {
                i++
                j++
            } else {
                diffs++
                if (diffs > 1) return false
                when {
                    a.length > b.length -> i++
                    b.length > a.length -> j++
                    else -> {
                        i++
                        j++
                    }
                }
            }
        }
        if (i < a.length || j < b.length) diffs++
        return diffs <= 1
    }

    fun isTextSignificantlyDifferent(prev: String, curr: String): Boolean {
        val normPrev = normalizeForComparison(prev)
        val normCurr = normalizeForComparison(curr)
        if (normCurr.isBlank()) return false
        if (normPrev.isBlank()) return true
        if (normPrev == normCurr) return false
        if (isBlockTextEquivalent(prev, curr)) return false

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

    private fun hasMeaningfulWord(raw: String): Boolean {
        return WORD_PATTERN.containsMatchIn(raw)
    }

    private fun isAlreadyTargetScript(raw: String, targetLanguage: TargetLanguage): Boolean {
        return when (targetLanguage) {
            TargetLanguage.RUSSIAN, TargetLanguage.UKRAINIAN -> {
                val cyrillicCount = raw.count { it in '\u0400'..'\u04FF' }
                val totalLetters = raw.count { it.isLetter() }
                cyrillicCount > 0 && (cyrillicCount * 2 >= totalLetters || cyrillicCount >= 3)
            }
            TargetLanguage.ENGLISH,
            TargetLanguage.SPANISH,
            TargetLanguage.GERMAN,
            TargetLanguage.FRENCH -> false
        }
    }

    suspend fun recognizeLocalText(
        bitmap: Bitmap,
        script: ScriptType,
        targetLanguage: TargetLanguage? = null
    ): String {
        val blocks = recognizeTextBlocks(
            bitmap = bitmap,
            script = script,
            cropTopPx = 0,
            fullBitmapWidth = bitmap.width,
            fullBitmapHeight = bitmap.height,
            screenWidth = bitmap.width,
            screenHeight = bitmap.height,
            targetLanguage = targetLanguage
        )
        return blocks.joinToString("\n") { it.text }.trim()
    }

    suspend fun recognizeTextBlocks(
        bitmap: Bitmap,
        script: ScriptType,
        cropTopPx: Int,
        fullBitmapWidth: Int,
        fullBitmapHeight: Int,
        screenWidth: Int,
        screenHeight: Int,
        targetLanguage: TargetLanguage? = null
    ): List<RecognizedBlock> {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val recognizer = when (script) {
            ScriptType.LATIN -> latinRecognizer
            ScriptType.JAPANESE -> japaneseRecognizer
            ScriptType.KOREAN -> koreanRecognizer
            ScriptType.CHINESE -> chineseRecognizer
        }
        val visionText = recognizer.process(inputImage).awaitResult()
        val scaleX = if (fullBitmapWidth > 0) screenWidth.toFloat() / fullBitmapWidth.toFloat() else 1f
        val scaleY = if (fullBitmapHeight > 0) screenHeight.toFloat() / fullBitmapHeight.toFloat() else 1f

        return withContext(Dispatchers.Default) {
            visionText.textBlocks.mapNotNull { block ->
                val raw = block.text.trim()
                val baseBox = block.boundingBox ?: return@mapNotNull null
                if (raw.length < 2 || !hasMeaningfulWord(raw)) return@mapNotNull null
                if (targetLanguage != null && isAlreadyTargetScript(raw, targetLanguage)) return@mapNotNull null

                val box = Rect(baseBox)
                for (line in block.lines) {
                    line.boundingBox?.let { box.union(it) }
                    for (element in line.elements) {
                        element.boundingBox?.let { box.union(it) }
                    }
                }

                val padX = max(18, (box.height() * 0.55f).roundToInt()).coerceAtMost(48)
                val padY = max(9, (box.height() * 0.26f).roundToInt()).coerceAtMost(26)
                val screenRect = Rect(
                    ((box.left - padX) * scaleX).roundToInt().coerceIn(0, screenWidth),
                    ((box.top + cropTopPx - padY) * scaleY).roundToInt().coerceIn(0, screenHeight),
                    ((box.right + padX) * scaleX).roundToInt().coerceIn(0, screenWidth),
                    ((box.bottom + cropTopPx + padY) * scaleY).roundToInt().coerceIn(0, screenHeight)
                )
                if (screenRect.width() < 8 || screenRect.height() < 8) return@mapNotNull null

                RecognizedBlock(
                    text = raw,
                    zoneRect = box,
                    screenRect = screenRect,
                    sampledBgColor = Color.BLACK,
                    contrastTextColor = Color.WHITE
                )
            }
        }
    }

    suspend fun testProviderConnection(settings: HudSettings): String {
        return when (settings.provider) {
            TranslationProvider.OFFLINE_MLKIT -> "Офлайн-режим готов к работе без ключа."
            TranslationProvider.DEEPL -> {
                val res = translateStringsWithDeepL(listOf("New quest unlocked"), settings)
                val sample = res.second.firstOrNull()?.second.orEmpty()
                "Ключ DeepL работает! Пример: «$sample»"
            }
            TranslationProvider.OPENAI,
            TranslationProvider.GROQ,
            TranslationProvider.OPENROUTER,
            TranslationProvider.CUSTOM_OPENAI -> {
                val testBlock = RecognizedBlock(
                    text = "New quest unlocked",
                    zoneRect = Rect(),
                    screenRect = Rect(),
                    sampledBgColor = Color.BLACK,
                    contrastTextColor = Color.WHITE
                )
                val res = translateBlockBatchWithOpenAiCompatible(listOf(testBlock), settings)
                val sample = res.second[0].orEmpty()
                "Подключение к ${settings.provider.labelRu} успешно! Пример: «$sample»"
            }
        }
    }

    suspend fun translateBitmap(
        bitmap: Bitmap,
        settings: HudSettings,
        ocrHint: String? = null
    ): ScreenAnalysisOutcome {
        val hintText = ocrHint?.trim().orEmpty()
        if (hintText.isNotBlank()) {
            lookupSessionTranslation(hintText, settings)?.let { cached ->
                return ScreenAnalysisOutcome.Translated(
                    TranslationRecord(
                        id = UUID.randomUUID().toString(),
                        originalText = hintText,
                        translatedText = cached.translatedText,
                        detectedLang = cached.detectedLang,
                        targetLang = settings.targetLanguage.badge,
                        engineUsed = settings.provider.labelRu,
                        timestampMs = System.currentTimeMillis()
                    )
                )
            }
        }
        val downscaled = downscaleForInference(bitmap, maxSide = 1280)
        try {
            val outcome = when (settings.provider) {
                TranslationProvider.OPENAI -> {
                    translateImageWithOpenAi(downscaled, settings, ocrHint)
                }
                TranslationProvider.GROQ,
                TranslationProvider.OPENROUTER,
                TranslationProvider.CUSTOM_OPENAI -> {
                    val rawText = ocrHint?.takeIf { it.isNotBlank() }
                        ?: recognizeLocalText(downscaled, settings.sourceLanguage.script, settings.targetLanguage)
                    if (rawText.isBlank()) return ScreenAnalysisOutcome.NoTextFound
                    lookupSessionTranslation(rawText, settings)?.let { cached ->
                        return ScreenAnalysisOutcome.Translated(
                            TranslationRecord(
                                id = UUID.randomUUID().toString(),
                                originalText = rawText,
                                translatedText = cached.translatedText,
                                detectedLang = cached.detectedLang,
                                targetLang = settings.targetLanguage.badge,
                                engineUsed = settings.provider.labelRu,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                    }
                    translateTextViaOpenAiCompatible(rawText, settings)
                }
                TranslationProvider.DEEPL -> {
                    val rawText = ocrHint?.takeIf { it.isNotBlank() }
                        ?: recognizeLocalText(downscaled, settings.sourceLanguage.script, settings.targetLanguage)
                    if (rawText.isBlank()) return ScreenAnalysisOutcome.NoTextFound
                    lookupSessionTranslation(rawText, settings)?.let { cached ->
                        return ScreenAnalysisOutcome.Translated(
                            TranslationRecord(
                                id = UUID.randomUUID().toString(),
                                originalText = rawText,
                                translatedText = cached.translatedText,
                                detectedLang = cached.detectedLang,
                                targetLang = settings.targetLanguage.badge,
                                engineUsed = settings.provider.labelRu,
                                timestampMs = System.currentTimeMillis()
                            )
                        )
                    }
                    val (detectedLang, list) = translateStringsWithDeepL(listOf(rawText), settings)
                    val item = list.firstOrNull()
                    val itemLang = item?.first ?: detectedLang
                    val translated = item?.second?.trim().orEmpty()
                    if (translated.isBlank()) return ScreenAnalysisOutcome.NoTextFound
                    if (itemLang.equals(settings.targetLanguage.code, ignoreCase = true) ||
                        (detectedLang.equals(settings.targetLanguage.code, ignoreCase = true) &&
                            translated.equals(rawText, ignoreCase = true))
                    ) {
                        return ScreenAnalysisOutcome.SameLanguageSkipped
                    }
                    ScreenAnalysisOutcome.Translated(
                        TranslationRecord(
                            id = UUID.randomUUID().toString(),
                            originalText = rawText,
                            translatedText = translated,
                            detectedLang = itemLang.uppercase(),
                            targetLang = settings.targetLanguage.badge,
                            engineUsed = settings.provider.labelRu,
                            timestampMs = System.currentTimeMillis()
                        )
                    )
                }
                TranslationProvider.OFFLINE_MLKIT -> {
                    translateWithMlKitOffline(downscaled, settings, ocrHint)
                }
            }
            if (outcome is ScreenAnalysisOutcome.Translated) {
                val rec = outcome.record
                val cacheKeySource = if (hintText.isNotBlank()) hintText else rec.originalText
                putSessionTranslation(cacheKeySource, rec.translatedText, rec.detectedLang, settings)
                if (rec.originalText.isNotBlank() && rec.originalText != cacheKeySource) {
                    putSessionTranslation(rec.originalText, rec.translatedText, rec.detectedLang, settings)
                }
            }
            return outcome
        } finally {
            if (downscaled !== bitmap) {
                downscaled.recycle()
            }
        }
    }

    suspend fun translateInPlaceBlocks(
        blocks: List<RecognizedBlock>,
        settings: HudSettings
    ): InPlaceTranslationOutcome {
        if (blocks.isEmpty()) return InPlaceTranslationOutcome(emptyList(), null)

        val patches: List<InPlaceTextPatch>
        val detectedLangBadge: String

        when (settings.provider) {
            TranslationProvider.OPENAI,
            TranslationProvider.GROQ,
            TranslationProvider.OPENROUTER,
            TranslationProvider.CUSTOM_OPENAI -> {
                val batchResult = translateBlockBatchWithOpenAiCompatible(blocks, settings)
                detectedLangBadge = batchResult.first
                val map = batchResult.second
                patches = blocks.mapIndexedNotNull { index, block ->
                    val translated = map[index]?.trim().orEmpty()
                    if (translated.isBlank() || translated.equals(block.text, ignoreCase = true)) {
                        null
                    } else {
                        InPlaceTextPatch(
                            screenRect = block.screenRect,
                            backgroundColor = block.sampledBgColor,
                            textColor = block.contrastTextColor,
                            originalText = block.text,
                            translatedText = translated
                        )
                    }
                }
            }
            TranslationProvider.DEEPL -> {
                val (detected, translations) = translateStringsWithDeepL(
                    texts = blocks.map { it.text },
                    settings = settings
                )
                detectedLangBadge = detected.uppercase()
                patches = blocks.mapIndexedNotNull { index, block ->
                    val item = translations.getOrNull(index)
                    val itemLang = item?.first.orEmpty()
                    val translated = item?.second?.trim().orEmpty()
                    val isAlreadyTarget = itemLang.equals(settings.targetLanguage.code, ignoreCase = true) ||
                        itemLang.equals(settings.targetLanguage.deepLCode, ignoreCase = true)
                    if (isAlreadyTarget || translated.isBlank() || translated.equals(block.text, ignoreCase = true)) {
                        null
                    } else {
                        InPlaceTextPatch(
                            screenRect = block.screenRect,
                            backgroundColor = block.sampledBgColor,
                            textColor = block.contrastTextColor,
                            originalText = block.text,
                            translatedText = translated
                        )
                    }
                }
            }
            TranslationProvider.OFFLINE_MLKIT -> {
                val combinedSample = blocks.joinToString(" ") { it.text }.take(250)
                val resolvedSourceCode = resolveMlKitSourceCode(combinedSample, settings.sourceLanguage)
                val targetCode = settings.targetLanguage.mlkitTranslateCode
                if (resolvedSourceCode == targetCode) {
                    return InPlaceTranslationOutcome(emptyList(), null)
                }
                detectedLangBadge = resolvedSourceCode.uppercase()
                val translator = getOrCreateMlKitTranslator(resolvedSourceCode, targetCode)
                translator.downloadModelIfNeeded(DownloadConditions.Builder().build()).awaitResult()

                patches = blocks.mapNotNull { block ->
                    val blockLang = if (block.text.length >= 4) {
                        languageIdentifier.identifyLanguage(block.text).awaitResult()
                    } else {
                        "und"
                    }
                    if (blockLang.equals(settings.targetLanguage.code, ignoreCase = true)) {
                        null
                    } else {
                        val translated = translator.translate(block.text).awaitResult().trim()
                        if (translated.isBlank() || translated.equals(block.text, ignoreCase = true)) {
                            null
                        } else {
                            InPlaceTextPatch(
                                screenRect = block.screenRect,
                                backgroundColor = block.sampledBgColor,
                                textColor = block.contrastTextColor,
                                originalText = block.text,
                                translatedText = translated
                            )
                        }
                    }
                }
            }
        }

        val summary = if (patches.isNotEmpty()) {
            TranslationRecord(
                id = UUID.randomUUID().toString(),
                originalText = patches.joinToString("\n") { it.originalText },
                translatedText = patches.joinToString("\n") { it.translatedText },
                detectedLang = detectedLangBadge,
                targetLang = settings.targetLanguage.badge,
                engineUsed = settings.provider.labelRu,
                timestampMs = System.currentTimeMillis()
            )
        } else {
            null
        }

        return InPlaceTranslationOutcome(patches = patches, summaryRecord = summary)
    }

    suspend fun translateIncrementalInPlaceBlocks(
        currBlocks: List<RecognizedBlock>,
        activePatches: List<InPlaceTextPatch>,
        settings: HudSettings,
        forceAll: Boolean,
        preserveSingleFlicker: Boolean,
        onBeforeTranslate: () -> Unit = {}
    ): InPlaceTranslationOutcome? {
        if (currBlocks.isEmpty()) return InPlaceTranslationOutcome(emptyList(), null)

        val usedPrev = BooleanArray(activePatches.size)
        val reusedByIdx = HashMap<Int, InPlaceTextPatch>()
        val cachedByIdx = HashMap<Int, InPlaceTextPatch>()
        val uncachedItems = ArrayList<Pair<Int, RecognizedBlock>>()
        var anyRectMovedSignificantly = false

        currBlocks.forEachIndexed { idx, block ->
            if (!forceAll && activePatches.isNotEmpty()) {
                var matchIdx = -1
                for (pIdx in activePatches.indices) {
                    if (usedPrev[pIdx]) continue
                    val prev = activePatches[pIdx]
                    if (rectsOverlapSubstantially(prev.screenRect, block.screenRect) &&
                        isBlockTextEquivalent(prev.originalText, block.text)
                    ) {
                        matchIdx = pIdx
                        break
                    }
                }
                if (matchIdx >= 0) {
                    usedPrev[matchIdx] = true
                    val prev = activePatches[matchIdx]
                    val keepPrevRect = rectsHaveHighOverlap(prev.screenRect, block.screenRect)
                    if (!keepPrevRect) anyRectMovedSignificantly = true
                    reusedByIdx[idx] = if (keepPrevRect) prev else prev.copy(screenRect = block.screenRect)
                    return@forEachIndexed
                }
            }

            if (!forceAll) {
                val cached = lookupSessionTranslation(block.text, settings)
                if (cached != null) {
                    cachedByIdx[idx] = InPlaceTextPatch(
                        screenRect = block.screenRect,
                        backgroundColor = block.sampledBgColor,
                        textColor = block.contrastTextColor,
                        originalText = block.text,
                        translatedText = cached.translatedText
                    )
                    return@forEachIndexed
                }
            }

            uncachedItems.add(idx to block)
        }

        if (uncachedItems.isEmpty() && cachedByIdx.isEmpty()) {
            val missedCount = activePatches.size - reusedByIdx.size
            if (!forceAll && !anyRectMovedSignificantly &&
                (missedCount == 0 || (preserveSingleFlicker && activePatches.size >= 3 && missedCount == 1))
            ) {
                return null
            }
            if (activePatches.isNotEmpty()) {
                val surviving = currBlocks.indices.mapNotNull { reusedByIdx[it] }
                return InPlaceTranslationOutcome(patches = surviving, summaryRecord = null)
            }
        }

        if (uncachedItems.isEmpty()) {
            val merged = currBlocks.indices.mapNotNull { idx -> reusedByIdx[idx] ?: cachedByIdx[idx] }
            return InPlaceTranslationOutcome(patches = merged, summaryRecord = null)
        }

        onBeforeTranslate()
        val translatedOutcome = translateInPlaceBlocks(
            blocks = uncachedItems.map { it.second },
            settings = settings
        )
        val detectedBadge = translatedOutcome.summaryRecord?.detectedLang ?: settings.sourceLanguage.badge

        val translatedByIdx = HashMap<Int, InPlaceTextPatch>()
        val consumedNew = BooleanArray(translatedOutcome.patches.size)
        for ((origIdx, block) in uncachedItems) {
            for (nIdx in translatedOutcome.patches.indices) {
                if (consumedNew[nIdx]) continue
                val np = translatedOutcome.patches[nIdx]
                if (np.screenRect == block.screenRect && np.originalText == block.text) {
                    consumedNew[nIdx] = true
                    translatedByIdx[origIdx] = np
                    putSessionTranslation(np.originalText, np.translatedText, detectedBadge, settings)
                    break
                }
            }
        }

        val mergedPatches = currBlocks.indices.mapNotNull { idx ->
            reusedByIdx[idx] ?: cachedByIdx[idx] ?: translatedByIdx[idx]
        }
        return InPlaceTranslationOutcome(patches = mergedPatches, summaryRecord = null)
    }

    suspend fun translateNewVisibleBlocksAndMerge(
        newVisibleBlocks: List<RecognizedBlock>,
        activePatches: List<InPlaceTextPatch>,
        settings: HudSettings,
        onBeforeTranslate: () -> Unit = {}
    ): InPlaceTranslationOutcome? {
        if (newVisibleBlocks.isEmpty()) return null

        val cachedPatches = HashMap<Int, InPlaceTextPatch>()
        val uncachedItems = ArrayList<Pair<Int, RecognizedBlock>>()

        newVisibleBlocks.forEachIndexed { idx, block ->
            val cached = lookupSessionTranslation(block.text, settings)
            if (cached != null) {
                cachedPatches[idx] = InPlaceTextPatch(
                    screenRect = block.screenRect,
                    backgroundColor = block.sampledBgColor,
                    textColor = block.contrastTextColor,
                    originalText = block.text,
                    translatedText = cached.translatedText
                )
            } else {
                uncachedItems.add(idx to block)
            }
        }

        val translatedByIdx = HashMap<Int, InPlaceTextPatch>()
        if (uncachedItems.isNotEmpty()) {
            onBeforeTranslate()
            val translatedOutcome = translateInPlaceBlocks(
                blocks = uncachedItems.map { it.second },
                settings = settings
            )
            val detectedBadge = translatedOutcome.summaryRecord?.detectedLang ?: settings.sourceLanguage.badge
            val consumed = BooleanArray(translatedOutcome.patches.size)
            for ((origIdx, block) in uncachedItems) {
                for (nIdx in translatedOutcome.patches.indices) {
                    if (consumed[nIdx]) continue
                    val np = translatedOutcome.patches[nIdx]
                    if (np.screenRect == block.screenRect && np.originalText == block.text) {
                        consumed[nIdx] = true
                        translatedByIdx[origIdx] = np
                        putSessionTranslation(np.originalText, np.translatedText, detectedBadge, settings)
                        break
                    }
                }
            }
        }

        val appended = newVisibleBlocks.indices.mapNotNull { idx ->
            cachedPatches[idx] ?: translatedByIdx[idx]
        }
        if (appended.isEmpty()) return null

        return InPlaceTranslationOutcome(
            patches = activePatches + appended,
            summaryRecord = null
        )
    }

    private suspend fun translateImageWithOpenAi(
        bitmap: Bitmap,
        settings: HudSettings,
        ocrHint: String?
    ): ScreenAnalysisOutcome {
        val apiKey = requireKey(settings)
        val modelName = settings.activeModel()
        val endpoint = resolveEndpoint(settings)

        val base64Image = withContext(Dispatchers.Default) {
            val stream = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream)
            Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        }

        val sourceInstruction = if (settings.sourceLanguage == SourceLanguage.AUTO) {
            "Auto-detect the source language of the game text."
        } else {
            "The primary game text language is likely ${settings.sourceLanguage.labelRu} (${settings.sourceLanguage.code})."
        }
        val hintLine = if (!ocrHint.isNullOrBlank()) {
            "\nOCR hint (trust the image if OCR missed characters): \"$ocrHint\""
        } else ""

        val systemPrompt = """
            You are an expert video game localizer creating concise floating subtitles.
            Read the game screenshot and translate meaningful dialogue, quest descriptions, skill tooltips, or menu labels into ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}).
            CRITICAL: Completely IGNORE any text that is ALREADY written in ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}). Never repeat or rephrase ${settings.targetLanguage.labelRu} text.
            Ignore pure numbers, FPS counters, clocks, or percentages.
            $sourceInstruction
            Respond ONLY with valid JSON:
            {
              "hasGameText": boolean,
              "detectedLanguage": "two-letter ISO code like en, ja, ko, zh",
              "originalText": "extracted source text",
              "translatedText": "natural concise translation"
            }
            If all readable text is already in ${settings.targetLanguage.code} or no meaningful foreign text exists, set hasGameText to false.$hintLine
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", modelName)
            put("temperature", 0.0)
            put("response_format", JSONObject().put("type", "json_object"))
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(
                        JSONObject().put("role", "user").put(
                            "content",
                            JSONArray().apply {
                                put(
                                    JSONObject().put("type", "text")
                                        .put("text", "Translate the game text shown on this screen.")
                                )
                                put(
                                    JSONObject().put("type", "image_url").put(
                                        "image_url",
                                        JSONObject()
                                            .put("url", "data:image/jpeg;base64,$base64Image")
                                            .put("detail", "auto")
                                    )
                                )
                            }
                        )
                    )
                }
            )
        }

        val jsonString = extractCleanJson(executeChatRequest(endpoint, apiKey, payload, settings.provider))
        val json = JSONObject(jsonString)
        if (!json.optBoolean("hasGameText", false)) return ScreenAnalysisOutcome.NoTextFound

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
                engineUsed = settings.provider.labelRu,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun translateTextViaOpenAiCompatible(
        rawText: String,
        settings: HudSettings
    ): ScreenAnalysisOutcome {
        val apiKey = requireKey(settings)
        val modelName = settings.activeModel()
        val endpoint = resolveEndpoint(settings)

        val systemPrompt = """
            You are a video game translator. Translate the extracted game screen text into ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}).
            CRITICAL: Ignore any segments that are ALREADY in ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}) or garbled OCR of ${settings.targetLanguage.labelRu} words.
            Keep the translation concise and natural.
            Respond ONLY with valid JSON (no markdown fences):
            {
              "hasGameText": boolean,
              "detectedLanguage": "two-letter ISO code",
              "translatedText": "translated string"
            }
            If the text is already in ${settings.targetLanguage.code} or needs no translation, set hasGameText to false.
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", modelName)
            put("temperature", 0.0)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", rawText))
                }
            )
        }

        val jsonString = extractCleanJson(executeChatRequest(endpoint, apiKey, payload, settings.provider))
        val json = JSONObject(jsonString)
        if (!json.optBoolean("hasGameText", true)) return ScreenAnalysisOutcome.NoTextFound

        val detectedLang = json.optString("detectedLanguage", settings.sourceLanguage.code)
            .lowercase()
            .ifBlank { settings.sourceLanguage.code }
        val translatedText = json.optString("translatedText", "").trim()
        if (translatedText.isBlank()) return ScreenAnalysisOutcome.NoTextFound
        if (detectedLang == settings.targetLanguage.code &&
            rawText.equals(translatedText, ignoreCase = true)
        ) {
            return ScreenAnalysisOutcome.SameLanguageSkipped
        }

        return ScreenAnalysisOutcome.Translated(
            TranslationRecord(
                id = UUID.randomUUID().toString(),
                originalText = rawText,
                translatedText = translatedText,
                detectedLang = detectedLang.uppercase(),
                targetLang = settings.targetLanguage.badge,
                engineUsed = settings.provider.labelRu,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun translateBlockBatchWithOpenAiCompatible(
        blocks: List<RecognizedBlock>,
        settings: HudSettings
    ): Pair<String, Map<Int, String>> {
        val apiKey = requireKey(settings)
        val modelName = settings.activeModel()
        val endpoint = resolveEndpoint(settings)

        val itemsArray = JSONArray()
        blocks.forEachIndexed { idx, block ->
            itemsArray.put(
                JSONObject()
                    .put("id", idx)
                    .put("text", block.text)
            )
        }

        val systemPrompt = """
            You are a real-time video game UI and dialogue translator.
            Translate each foreign-language item into ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}).
            Keep translations SHORT and concise so they fit nicely inside the original UI bounds.
            CRITICAL: If an item is ALREADY in ${settings.targetLanguage.labelRu} (${settings.targetLanguage.code}), or looks like corrupted/garbled OCR of ${settings.targetLanguage.labelRu} words (e.g. Cyrillic misread as Latin), or is only numbers/symbols/units (like "1/1", "2/s", "150%"), return "" (empty string) for "translated" so it is skipped and NOT overlaid.
            Respond ONLY with valid JSON (no markdown fences):
            {
              "detectedLanguage": "two-letter ISO code like en, ja, ko",
              "items": [
                { "id": 0, "translated": "..." }
              ]
            }
        """.trimIndent()

        val payload = JSONObject().apply {
            put("model", modelName)
            put("temperature", 0.0)
            if (settings.provider == TranslationProvider.OPENAI || settings.provider == TranslationProvider.GROQ) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(
                        JSONObject().put("role", "user")
                            .put("content", "Translate these game text blocks:\n$itemsArray")
                    )
                }
            )
        }

        val rawContent = extractCleanJson(executeChatRequest(endpoint, apiKey, payload, settings.provider))
        val json = JSONObject(rawContent)
        val detected = json.optString("detectedLanguage", settings.sourceLanguage.code)
            .uppercase()
            .ifBlank { settings.sourceLanguage.badge }

        val resultMap = mutableMapOf<Int, String>()
        val items = json.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val id = obj.optInt("id", -1)
            val translated = obj.optString("translated", "").trim()
            if (id >= 0 && translated.isNotBlank()) {
                resultMap[id] = translated
            }
        }
        return detected to resultMap
    }

    private suspend fun translateStringsWithDeepL(
        texts: List<String>,
        settings: HudSettings
    ): Pair<String, List<Pair<String, String>>> {
        val apiKey = requireKey(settings)
        val endpoint = resolveEndpoint(settings)

        val payload = JSONObject().apply {
            put("text", JSONArray(texts))
            put("target_lang", settings.targetLanguage.deepLCode)
            settings.sourceLanguage.deepLCode?.let { put("source_lang", it) }
        }

        return withContext(Dispatchers.IO) {
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder()
                .url(endpoint)
                .addHeader("Authorization", "DeepL-Auth-Key $apiKey")
                .addHeader("Content-Type", "application/json")
                .post(body)
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = runCatching {
                            JSONObject(responseBody).optString("message")
                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}"
                        throw IOException("Ошибка DeepL: $detail")
                    }
                    val root = JSONObject(responseBody)
                    val arr = root.optJSONArray("translations") ?: JSONArray()
                    var detected = settings.sourceLanguage.badge
                    val translatedList = (0 until arr.length()).map { idx ->
                        val item = arr.getJSONObject(idx)
                        val itemLang = item.optString("detected_source_language", detected)
                        if (idx == 0) {
                            detected = itemLang
                        }
                        itemLang to item.optString("text", "")
                    }
                    detected to translatedList
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "DeepL request failed", e)
                throw e
            }
        }
    }

    private suspend fun executeChatRequest(
        endpoint: String,
        apiKey: String,
        payload: JSONObject,
        provider: TranslationProvider
    ): String {
        return withContext(Dispatchers.IO) {
            val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val builder = Request.Builder()
                .url(endpoint)
                .addHeader("Content-Type", "application/json")
                .post(body)
            if (apiKey.isNotBlank()) {
                builder.addHeader("Authorization", "Bearer $apiKey")
            }
            if (provider == TranslationProvider.OPENROUTER) {
                builder.addHeader("X-Title", "LinguaHUD")
            }

            try {
                httpClient.newCall(builder.build()).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val errMsg = runCatching {
                            JSONObject(responseBody).optJSONObject("error")?.optString("message")
                        }.getOrNull()
                        val detail = errMsg?.takeIf { it.isNotBlank() } ?: "HTTP ${response.code}"
                        throw IOException("Ошибка ${provider.labelRu}: $detail")
                    }
                    val root = JSONObject(responseBody)
                    val content = root.optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        .orEmpty()
                    if (content.isBlank()) {
                        throw IllegalStateException("${provider.labelRu} вернул пустой ответ.")
                    }
                    content
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "API request failed for ${provider.id}", e)
                throw e
            }
        }
    }

    private fun extractCleanJson(raw: String): String {
        val trimmed = raw.trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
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

        val resolvedSourceCode = resolveMlKitSourceCode(rawText, settings.sourceLanguage)
        val targetCode = settings.targetLanguage.mlkitTranslateCode
        if (resolvedSourceCode == targetCode) {
            return ScreenAnalysisOutcome.SameLanguageSkipped
        }

        val translator = getOrCreateMlKitTranslator(resolvedSourceCode, targetCode)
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
                engineUsed = settings.provider.labelRu,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun resolveMlKitSourceCode(rawText: String, sourceLang: SourceLanguage): String {
        return if (sourceLang.mlkitTranslateCode != null) {
            sourceLang.mlkitTranslateCode
        } else {
            val detected = languageIdentifier.identifyLanguage(rawText).awaitResult()
            if (detected == "und") {
                TranslateLanguage.ENGLISH
            } else {
                TranslateLanguage.fromLanguageTag(detected) ?: TranslateLanguage.ENGLISH
            }
        }
    }

    private fun getOrCreateMlKitTranslator(
        sourceCode: String,
        targetCode: String
    ): com.google.mlkit.nl.translate.Translator {
        val key = "${sourceCode}_$targetCode"
        return translatorCache.getOrPut(key) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceCode)
                .setTargetLanguage(targetCode)
                .build()
            Translation.getClient(options)
        }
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

    suspend fun ensureDefaultRussianAndEnglishModels(onUpdated: suspend (Set<String>) -> Unit = {}) {
        val current = runCatching { getDownloadedMlKitLanguageCodes() }.getOrDefault(emptySet())
        onUpdated(current)
        if (!current.contains(TranslateLanguage.RUSSIAN)) {
            runCatching { downloadOfflineLanguageModel(TranslateLanguage.RUSSIAN) }
                .onFailure { Log.w(TAG, "Auto-prepare Russian model deferred", it) }
            runCatching { getDownloadedMlKitLanguageCodes() }.onSuccess { onUpdated(it) }
        }
        if (!current.contains(TranslateLanguage.ENGLISH)) {
            runCatching { downloadOfflineLanguageModel(TranslateLanguage.ENGLISH) }
                .onFailure { Log.w(TAG, "Auto-prepare English model deferred", it) }
            runCatching { getDownloadedMlKitLanguageCodes() }.onSuccess { onUpdated(it) }
        }
    }

    fun clearTranslatorCache() {
        translatorCache.values.forEach { runCatching { it.close() } }
        translatorCache.clear()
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
        clearTranslatorCache()
        clearSessionTranslationCache()
    }
}
