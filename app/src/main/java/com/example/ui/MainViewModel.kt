package com.example.ui

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LiveTranslatorHub
import com.example.data.SettingsRepository
import com.example.engine.ScreenAnalysisOutcome
import com.example.engine.TranslationEngineManager
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.ScreenshotTestState
import com.example.model.ServiceStatus
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationEngine
import com.example.model.TranslationRecord
import com.example.service.ScreenTranslatorService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "MainViewModel"

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepository = SettingsRepository(application)
    private val engineManager = TranslationEngineManager()

    val settings: StateFlow<HudSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HudSettings()
    )

    val serviceStatus: StateFlow<ServiceStatus> = LiveTranslatorHub.serviceStatus
    val latestTranslation: StateFlow<TranslationRecord?> = LiveTranslatorHub.latestTranslation
    val history: StateFlow<List<TranslationRecord>> = LiveTranslatorHub.history

    private val _screenshotTestState = MutableStateFlow<ScreenshotTestState>(ScreenshotTestState.Idle)
    val screenshotTestState: StateFlow<ScreenshotTestState> = _screenshotTestState.asStateFlow()

    private val _downloadedModelCodes = MutableStateFlow<Set<String>>(emptySet())
    val downloadedModelCodes: StateFlow<Set<String>> = _downloadedModelCodes.asStateFlow()

    private val _downloadingModelCode = MutableStateFlow<String?>(null)
    val downloadingModelCode: StateFlow<String?> = _downloadingModelCode.asStateFlow()

    private val _modelMessage = MutableStateFlow<String?>(null)
    val modelMessage: StateFlow<String?> = _modelMessage.asStateFlow()

    init {
        viewModelScope.launch {
            val savedHistory = settingsRepository.persistedHistoryFlow.first()
            LiveTranslatorHub.setInitialHistory(savedHistory)
        }
        refreshOfflineModels()
    }

    fun startTranslatorService(resultCode: Int, data: Intent) {
        ScreenTranslatorService.start(getApplication(), resultCode, data)
    }

    fun togglePauseTranslator() {
        ScreenTranslatorService.togglePause(getApplication())
    }

    fun stopTranslatorService() {
        ScreenTranslatorService.stop(getApplication())
    }

    fun setSourceLanguage(lang: SourceLanguage) {
        viewModelScope.launch { settingsRepository.updateSourceLanguage(lang) }
    }

    fun setTargetLanguage(lang: TargetLanguage) {
        viewModelScope.launch { settingsRepository.updateTargetLanguage(lang) }
    }

    fun swapLanguagesIfPossible() {
        val curr = settings.value
        val newSource = SourceLanguage.entries.firstOrNull { it.code == curr.targetLanguage.code }
        val newTarget = TargetLanguage.entries.firstOrNull { it.code == curr.sourceLanguage.code }
        if (newSource != null && newTarget != null) {
            viewModelScope.launch {
                settingsRepository.updateSourceLanguage(newSource)
                settingsRepository.updateTargetLanguage(newTarget)
            }
        }
    }

    fun setCaptureZone(zone: CaptureZone) {
        viewModelScope.launch { settingsRepository.updateCaptureZone(zone) }
    }

    fun setEngine(engine: TranslationEngine) {
        viewModelScope.launch { settingsRepository.updateEngine(engine) }
    }

    fun setScanInterval(intervalMs: Long) {
        viewModelScope.launch { settingsRepository.updateScanInterval(intervalMs) }
    }

    fun setHudOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepository.updateHudOpacity(opacity) }
    }

    fun setHudFontSize(fontSizeSp: Float) {
        viewModelScope.launch { settingsRepository.updateHudFontSize(fontSizeSp) }
    }

    fun setShowOriginal(show: Boolean) {
        viewModelScope.launch { settingsRepository.updateShowOriginal(show) }
    }

    fun setGhostMode(ghost: Boolean) {
        viewModelScope.launch { settingsRepository.updateGhostMode(ghost) }
    }

    fun clearHistory() {
        LiveTranslatorHub.clearHistory()
        viewModelScope.launch { settingsRepository.clearPersistedHistory() }
    }

    fun translateScreenshotUri(uri: Uri) {
        viewModelScope.launch {
            _screenshotTestState.value = ScreenshotTestState.Loading
            var bitmap: Bitmap? = null
            try {
                bitmap = withContext(Dispatchers.IO) {
                    loadBitmapFromUri(uri)
                }
                val currentSettings = settings.value
                val prepared = withContext(Dispatchers.Default) {
                    engineManager.prepareFrameForZone(
                        fullScreenBitmap = bitmap,
                        zone = currentSettings.captureZone,
                        overlayScreenRect = null,
                        screenWidth = bitmap.width,
                        screenHeight = bitmap.height
                    )
                }
                val localHint = engineManager.recognizeLocalText(
                    prepared,
                    currentSettings.sourceLanguage.script
                ).takeIf { it.isNotBlank() }

                val outcome = engineManager.translateBitmap(
                    bitmap = prepared,
                    settings = currentSettings,
                    ocrHint = localHint
                )
                if (prepared !== bitmap) prepared.recycle()

                when (outcome) {
                    is ScreenAnalysisOutcome.Translated -> {
                        LiveTranslatorHub.pushTranslation(outcome.record)
                        settingsRepository.saveHistory(LiveTranslatorHub.history.value)
                        _screenshotTestState.value = ScreenshotTestState.Success(outcome.record)
                    }
                    ScreenAnalysisOutcome.NoTextFound -> {
                        _screenshotTestState.value = ScreenshotTestState.Error(
                            "На изображении не найден текст для перевода в выбранной области."
                        )
                    }
                    ScreenAnalysisOutcome.SameLanguageSkipped -> {
                        _screenshotTestState.value = ScreenshotTestState.Error(
                            "Текст на скриншоте уже на целевом языке (${currentSettings.targetLanguage.labelRu})."
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Screenshot translation failed", e)
                _screenshotTestState.value = ScreenshotTestState.Error(
                    e.localizedMessage ?: "Не удалось перевести изображение."
                )
            } finally {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
            }
        }
    }

    fun dismissScreenshotResult() {
        _screenshotTestState.value = ScreenshotTestState.Idle
    }

    fun refreshOfflineModels() {
        viewModelScope.launch {
            runCatching { engineManager.getDownloadedMlKitLanguageCodes() }
                .onSuccess { _downloadedModelCodes.value = it }
                .onFailure { Log.w(TAG, "Could not list downloaded ML Kit models", it) }
        }
    }

    fun downloadOfflineModel(code: String) {
        if (_downloadingModelCode.value != null) return
        viewModelScope.launch {
            _downloadingModelCode.value = code
            _modelMessage.value = null
            try {
                engineManager.downloadOfflineLanguageModel(code)
                refreshOfflineModels()
                _modelMessage.value = "Пакет ${code.uppercase()} загружен для офлайн-перевода."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to download offline model $code", e)
                _modelMessage.value = "Ошибка загрузки пакета ${code.uppercase()}: ${e.localizedMessage}"
            } finally {
                _downloadingModelCode.value = null
            }
        }
    }

    fun deleteOfflineModel(code: String) {
        viewModelScope.launch {
            runCatching { engineManager.deleteOfflineLanguageModel(code) }
                .onSuccess { refreshOfflineModels() }
                .onFailure { Log.e(TAG, "Failed to delete offline model $code", it) }
        }
    }

    fun clearModelMessage() {
        _modelMessage.value = null
    }

    private fun loadBitmapFromUri(uri: Uri): Bitmap {
        val resolver = getApplication<Application>().contentResolver
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(resolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.isMutableRequired = true
            }
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Images.Media.getBitmap(resolver, uri)
        }
    }

    override fun onCleared() {
        super.onCleared()
        engineManager.release()
    }
}
