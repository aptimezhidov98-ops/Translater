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
import com.example.model.ApiKeyTestState
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.OverlayDisplayMode
import com.example.model.ScreenshotTestState
import com.example.model.ServiceStatus
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationProvider
import com.example.service.ScreenTranslatorService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    private val _apiKeyTestState = MutableStateFlow<ApiKeyTestState>(ApiKeyTestState.Idle)
    val apiKeyTestState: StateFlow<ApiKeyTestState> = _apiKeyTestState.asStateFlow()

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
            engineManager.ensureDefaultRussianAndEnglishModels { codes ->
                _downloadedModelCodes.value = codes
            }
        }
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

    fun setOverlayDisplayMode(mode: OverlayDisplayMode) {
        viewModelScope.launch { settingsRepository.updateOverlayDisplayMode(mode) }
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

    fun setProvider(provider: TranslationProvider) {
        _apiKeyTestState.value = ApiKeyTestState.Idle
        viewModelScope.launch { settingsRepository.updateProvider(provider) }
    }

    fun setApiKey(provider: TranslationProvider, key: String) {
        _apiKeyTestState.value = ApiKeyTestState.Idle
        viewModelScope.launch { settingsRepository.updateApiKey(provider, key) }
    }

    fun setProviderModel(provider: TranslationProvider, model: String) {
        _apiKeyTestState.value = ApiKeyTestState.Idle
        viewModelScope.launch { settingsRepository.updateProviderModel(provider, model) }
    }

    fun setCustomEndpoint(url: String) {
        _apiKeyTestState.value = ApiKeyTestState.Idle
        viewModelScope.launch { settingsRepository.updateCustomEndpoint(url) }
    }

    fun testProviderConnection() {
        if (_apiKeyTestState.value is ApiKeyTestState.Testing) return
        viewModelScope.launch {
            _apiKeyTestState.value = ApiKeyTestState.Testing
            try {
                val message = engineManager.testProviderConnection(settings.value)
                _apiKeyTestState.value = ApiKeyTestState.Success(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Provider connection test failed", e)
                _apiKeyTestState.value = ApiKeyTestState.Error(
                    e.localizedMessage ?: "Не удалось подключиться к провайдеру."
                )
            }
        }
    }

    fun resetApiKeyTest() {
        _apiKeyTestState.value = ApiKeyTestState.Idle
    }

    fun setScanInterval(intervalMs: Long) {
        viewModelScope.launch { settingsRepository.updateScanInterval(intervalMs) }
    }

    fun setHudOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepository.updateHudOpacity(opacity) }
    }

    fun setInPlaceBgOpacity(opacity: Float) {
        viewModelScope.launch { settingsRepository.updateInPlaceBgOpacity(opacity) }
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

    fun translateScreenshotUri(uri: Uri) {
        viewModelScope.launch {
            _screenshotTestState.value = ScreenshotTestState.Loading
            var bitmap: Bitmap? = null
            try {
                bitmap = withContext(Dispatchers.IO) {
                    loadBitmapFromUri(uri)
                }
                val currentSettings = settings.value
                val cropResult = withContext(Dispatchers.Default) {
                    engineManager.prepareFrameForZone(
                        fullScreenBitmap = bitmap,
                        zone = currentSettings.captureZone,
                        overlayRectsInScreen = emptyList(),
                        screenWidth = bitmap.width,
                        screenHeight = bitmap.height
                    )
                }
                val localHint = engineManager.recognizeLocalText(
                    bitmap = cropResult.bitmap,
                    script = currentSettings.sourceLanguage.script,
                    targetLanguage = currentSettings.targetLanguage
                ).takeIf { it.isNotBlank() }

                val outcome = engineManager.translateBitmap(
                    bitmap = cropResult.bitmap,
                    settings = currentSettings,
                    ocrHint = localHint
                )
                if (cropResult.bitmap !== bitmap) cropResult.bitmap.recycle()

                when (outcome) {
                    is ScreenAnalysisOutcome.Translated -> {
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
