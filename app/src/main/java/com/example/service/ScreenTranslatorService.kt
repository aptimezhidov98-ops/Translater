package com.example.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.LiveTranslatorHub
import com.example.data.SettingsRepository
import com.example.engine.BlockStamp
import com.example.engine.ScreenAnalysisOutcome
import com.example.engine.TranslationEngineManager
import com.example.engine.ZoneCropResult
import com.example.model.HudSettings
import com.example.model.InPlaceTextPatch
import com.example.model.OverlayDisplayMode
import com.example.model.ServiceStatus
import com.example.model.TranslationProvider
import com.example.model.TranslationRecord
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ScreenTranslatorSvc"
private const val CHANNEL_ID = "linguahud_capture_channel"
private const val NOTIFICATION_ID = 4201

class ScreenTranslatorService : Service() {

    companion object {
        const val ACTION_START = "com.example.action.START_TRANSLATOR"
        const val ACTION_STOP = "com.example.action.STOP_TRANSLATOR"
        const val ACTION_TOGGLE_PAUSE = "com.example.action.TOGGLE_PAUSE"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"

        fun start(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, ScreenTranslatorService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun togglePause(context: Context) {
            val intent = Intent(context, ScreenTranslatorService::class.java).apply {
                action = ACTION_TOGGLE_PAUSE
            }
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, ScreenTranslatorService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Uncaught coroutine error in ScreenTranslatorService", throwable)
    }
    private val serviceScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate + scopeExceptionHandler
    )
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var settingsRepository: SettingsRepository
    private val engineManager = TranslationEngineManager()

    private var windowManager: WindowManager? = null
    private var displayManager: DisplayManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val readerLock = Any()

    private var currentSettings = HudSettings()
    private var isPaused = false
    @Volatile private var forceRescanRequested = false
    @Volatile private var orientationChangedResetPending = false
    @Volatile private var pendingTapRescanAtMs = 0L
    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = DisplayMetrics.DENSITY_HIGH
    private var captureWidth = 720
    private var captureHeight = 1280

    private var scanJob: Job? = null
    private var settingsJob: Job? = null

    // Mode 1: Floating Card HUD views
    private var floatingCardRoot: LinearLayout? = null
    private var floatingCardParams: WindowManager.LayoutParams? = null
    private var statusDotView: View? = null
    private var badgeTextView: TextView? = null
    private var pauseButtonView: ImageButton? = null
    private var originalTextView: TextView? = null
    private var translatedTextView: TextView? = null
    private var errorTextView: TextView? = null
    private var cardBackground: GradientDrawable? = null

    // Mode 2: In-Place Text Replacement layer + Mini Control Pill
    private var inPlaceOverlayView: InPlaceOverlayView? = null
    private var inPlaceOverlayParams: WindowManager.LayoutParams? = null
    private var miniPillRoot: LinearLayout? = null
    private var miniPillParams: WindowManager.LayoutParams? = null
    private var miniDotView: View? = null
    private var miniPauseBtn: ImageButton? = null
    private var activePatchRects: List<Rect> = emptyList()
    private var activePatches: List<InPlaceTextPatch> = emptyList()

    private val resizeRunnable = Runnable {
        if (mediaProjection != null) {
            resizeVirtualDisplayForCurrentScreen()
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && mediaProjection != null) {
                mainHandler.removeCallbacks(resizeRunnable)
                mainHandler.postDelayed(resizeRunnable, 70L)
            }
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.d(TAG, "MediaProjection stopped by system")
            stopTranslatorAndSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        settingsRepository = SettingsRepository(applicationContext)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(DISPLAY_SERVICE) as DisplayManager
        createNotificationChannel()

        serviceScope.launch {
            runCatching { engineManager.ensureDefaultRussianAndEnglishModels() }
        }

        settingsJob = serviceScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                val modeChanged = settings.overlayDisplayMode != currentSettings.overlayDisplayMode
                val translationConfigChanged = settings.sourceLanguage != currentSettings.sourceLanguage ||
                    settings.targetLanguage != currentSettings.targetLanguage ||
                    settings.captureZone != currentSettings.captureZone ||
                    settings.provider != currentSettings.provider
                currentSettings = settings
                if (mediaProjection != null && modeChanged) {
                    switchOverlayMode(settings.overlayDisplayMode)
                    orientationChangedResetPending = true
                    forceRescanRequested = true
                } else if (mediaProjection != null && translationConfigChanged) {
                    activePatches = emptyList()
                    activePatchRects = emptyList()
                    inPlaceOverlayView?.clearPatches()
                    engineManager.clearSessionTranslationCache()
                    orientationChangedResetPending = true
                    forceRescanRequested = true
                }
                applyHudStyling(settings)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTranslatorAndSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                isPaused = !isPaused
                if (isPaused) {
                    activePatches = emptyList()
                    activePatchRects = emptyList()
                    inPlaceOverlayView?.clearPatches()
                    engineManager.clearSessionTranslationCache()
                } else {
                    forceRescanRequested = true
                }
                updateRunningState(isTranslating = false)
                updateOverlayForPauseState()
                updateNotification()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    LiveTranslatorHub.updateServiceStatus(
                        ServiceStatus.Error("Не получено разрешение на захват экрана.")
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundWithType(buildNotification())

                if (!Settings.canDrawOverlays(this)) {
                    LiveTranslatorHub.updateServiceStatus(
                        ServiceStatus.Error("Требуется разрешение «Поверх других окон».")
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                startCaptureSession(resultCode, resultData)
                return START_NOT_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        stopTranslatorAndSelf()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mediaProjection != null) {
            mainHandler.removeCallbacks(resizeRunnable)
            mainHandler.post(resizeRunnable)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            engineManager.clearTranslatorCache()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        cleanupResources()
        LiveTranslatorHub.updateServiceStatus(ServiceStatus.Idle)
        serviceScope.cancel()
        engineManager.release()
        super.onDestroy()
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCaptureSession(resultCode: Int, resultData: Intent) {
        cleanupCaptureOnly()
        val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = runCatching {
            projectionManager.getMediaProjection(resultCode, resultData)
        }.getOrNull()
        if (projection == null) {
            LiveTranslatorHub.updateServiceStatus(
                ServiceStatus.Error("Не удалось инициализировать захват экрана.")
            )
            stopSelf()
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        try {
            updateScreenDimensions()
            createVirtualDisplay()
            displayManager?.registerDisplayListener(displayListener, mainHandler)
            switchOverlayMode(currentSettings.overlayDisplayMode)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start capture session", t)
            LiveTranslatorHub.updateServiceStatus(
                ServiceStatus.Error("Ошибка запуска захвата: ${t.localizedMessage ?: "недостаточно памяти"}")
            )
            stopTranslatorAndSelf()
            return
        }

        isPaused = false
        forceRescanRequested = true
        orientationChangedResetPending = false
        pendingTapRescanAtMs = 0L
        updateRunningState(isTranslating = false)
        startAutoScanLoop()
    }

    private fun switchOverlayMode(mode: OverlayDisplayMode) {
        removeFloatingCard()
        removeInPlaceOverlay()
        when (mode) {
            OverlayDisplayMode.FLOATING_CARD -> showFloatingCardOverlay()
            OverlayDisplayMode.IN_PLACE_REPLACE -> showInPlaceReplacementOverlays()
        }
    }

    private fun updateScreenDimensions() {
        val wm = windowManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            screenWidth = bounds.width().coerceAtLeast(360)
            screenHeight = bounds.height().coerceAtLeast(360)
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels.coerceAtLeast(360)
            screenHeight = metrics.heightPixels.coerceAtLeast(360)
        }
        screenDensity = resources.displayMetrics.densityDpi

        val maxDim = 1440f
        val scale = minOf(1f, maxDim / max(screenWidth, screenHeight).toFloat())
        captureWidth = max(240, (screenWidth * scale).roundToInt())
        captureHeight = max(240, (screenHeight * scale).roundToInt())
    }

    @SuppressLint("WrongConstant")
    private fun createVirtualDisplay() {
        val projection = mediaProjection ?: return
        val reader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 3)
        synchronized(readerLock) {
            imageReader = reader
        }
        virtualDisplay = projection.createVirtualDisplay(
            "LinguaHUD_VirtualDisplay",
            captureWidth,
            captureHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    @SuppressLint("WrongConstant")
    private fun resizeVirtualDisplayForCurrentScreen() {
        val prevScreenW = screenWidth
        val prevScreenH = screenHeight
        val prevCapW = captureWidth
        val prevCapH = captureHeight
        val prevDensity = screenDensity

        updateScreenDimensions()

        val sizeChanged = screenWidth != prevScreenW || screenHeight != prevScreenH
        val captureChanged = captureWidth != prevCapW ||
            captureHeight != prevCapH ||
            screenDensity != prevDensity

        if (!sizeChanged && !captureChanged) return

        activePatches = emptyList()
        activePatchRects = emptyList()
        inPlaceOverlayView?.clearPatches()
        orientationChangedResetPending = true
        forceRescanRequested = true

        if (captureChanged) {
            val vd = virtualDisplay
            if (vd != null) {
                try {
                    val newReader = ImageReader.newInstance(
                        captureWidth,
                        captureHeight,
                        PixelFormat.RGBA_8888,
                        3
                    )
                    val oldReader: ImageReader?
                    synchronized(readerLock) {
                        oldReader = imageReader
                        imageReader = newReader
                        vd.setSurface(newReader.surface)
                        vd.resize(captureWidth, captureHeight, screenDensity)
                    }
                    runCatching { oldReader?.close() }
                } catch (t: Throwable) {
                    Log.e(TAG, "Failed to resize VirtualDisplay on orientation change", t)
                }
            }
        }

        val density = resources.displayMetrics.density
        floatingCardParams?.let { params ->
            floatingCardRoot?.let { root ->
                val maxCardWidth = minOf((screenWidth * 0.90f).roundToInt(), (420 * density).roundToInt())
                params.width = maxCardWidth
                params.x = params.x.coerceIn(0, (screenWidth - maxCardWidth).coerceAtLeast(0))
                params.y = params.y.coerceIn(0, (screenHeight - max(120, root.height)).coerceAtLeast(0))
                runCatching { windowManager?.updateViewLayout(root, params) }
            }
        }
        miniPillParams?.let { params ->
            miniPillRoot?.let { root ->
                params.x = params.x.coerceIn(0, (screenWidth - max(100, root.width)).coerceAtLeast(0))
                params.y = params.y.coerceIn(0, (screenHeight - max(60, root.height)).coerceAtLeast(0))
                runCatching { windowManager?.updateViewLayout(root, params) }
            }
        }
        inPlaceOverlayView?.postInvalidate()
    }

    private fun startAutoScanLoop() {
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            var lastVisualSig: ByteArray? = null
            var lastSeenRawText = ""
            var lastBlockStamps: List<BlockStamp> = emptyList()
            var consecutiveErrors = 0

            while (isActive) {
                if (isPaused) {
                    lastVisualSig = null
                    lastSeenRawText = ""
                    lastBlockStamps = emptyList()
                    pendingTapRescanAtMs = 0L
                    delay(250L)
                    continue
                }

                if (orientationChangedResetPending) {
                    orientationChangedResetPending = false
                    lastVisualSig = null
                    lastSeenRawText = ""
                    lastBlockStamps = emptyList()
                }

                val settingsSnapshot = currentSettings
                val forced = forceRescanRequested
                forceRescanRequested = false

                val now = SystemClock.uptimeMillis()
                val tapDue = pendingTapRescanAtMs in 1..now
                if (tapDue) {
                    pendingTapRescanAtMs = 0L
                }

                if (settingsSnapshot.overlayDisplayMode == OverlayDisplayMode.IN_PLACE_REPLACE) {
                    val outcome = runInPlaceCycle(
                        settingsSnapshot = settingsSnapshot,
                        lastVisualSig = lastVisualSig,
                        lastBlockStamps = lastBlockStamps,
                        manualForce = forced,
                        probeTrigger = tapDue
                    )
                    if (outcome.error != null) {
                        consecutiveErrors++
                        updateRunningState(isTranslating = false, customMsg = outcome.error)
                        delay(minOf(5000L, 1200L * consecutiveErrors))
                    } else {
                        consecutiveErrors = 0
                        if (outcome.newVisualSig != null) lastVisualSig = outcome.newVisualSig
                        if (outcome.newBlockStamps != null) lastBlockStamps = outcome.newBlockStamps
                        updateRunningState(isTranslating = false)
                        updateOverlayDot(isTranslating = false)
                    }
                } else {
                    val outcome = runFloatingCardCycle(
                        settingsSnapshot = settingsSnapshot,
                        lastVisualSig = lastVisualSig,
                        lastSeenRawText = lastSeenRawText,
                        manualForce = forced,
                        probeTrigger = tapDue
                    )
                    if (outcome.error != null) {
                        consecutiveErrors++
                        showErrorInFloatingCard(outcome.error)
                        updateRunningState(isTranslating = false, customMsg = outcome.error)
                        delay(minOf(5000L, 1200L * consecutiveErrors))
                    } else {
                        consecutiveErrors = 0
                        if (outcome.newVisualSig != null) lastVisualSig = outcome.newVisualSig
                        if (outcome.newRawText != null) lastSeenRawText = outcome.newRawText
                        updateRunningState(isTranslating = false)
                        updateOverlayDot(isTranslating = false)
                    }
                }

                waitForNextImmediatePoll()
            }
        }
    }

    private suspend fun waitForNextImmediatePoll() {
        var remaining = 140L
        while (remaining > 0L && serviceScope.isActive && !isPaused) {
            if (forceRescanRequested) return
            val tapAt = pendingTapRescanAtMs
            if (tapAt in 1..SystemClock.uptimeMillis()) return
            val step = minOf(remaining, 45L)
            delay(step)
            remaining -= step
        }
    }

    private data class CycleResult(
        val newVisualSig: ByteArray? = null,
        val newRawText: String? = null,
        val newBlockStamps: List<BlockStamp>? = null,
        val performedCleanCheck: Boolean = false,
        val error: String? = null
    )

    private suspend fun runFloatingCardCycle(
        settingsSnapshot: HudSettings,
        lastVisualSig: ByteArray?,
        lastSeenRawText: String,
        manualForce: Boolean,
        probeTrigger: Boolean
    ): CycleResult {
        var capturedBitmap: Bitmap? = null
        var cropResult: ZoneCropResult? = null
        try {
            capturedBitmap = captureLatestBitmap() ?: return CycleResult()
            if (isOrientationMismatched(capturedBitmap)) {
                capturedBitmap.recycle()
                capturedBitmap = null
                return CycleResult()
            }
            val maskRects = listOfNotNull(getViewScreenRect(floatingCardRoot))
            cropResult = withContext(Dispatchers.Default) {
                engineManager.prepareFrameForZone(
                    fullScreenBitmap = capturedBitmap,
                    zone = settingsSnapshot.captureZone,
                    overlayRectsInScreen = maskRects,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            }
            capturedBitmap.recycle()
            capturedBitmap = null

            val sig = withContext(Dispatchers.Default) {
                engineManager.computeLuminanceSignature(cropResult.bitmap)
            }

            if (!manualForce && !probeTrigger && !engineManager.isVisuallyDifferent(lastVisualSig, sig)) {
                return CycleResult()
            }

            // Short settle delay so UI transition completes quickly
            delay(55L)
            val settledBitmap = captureLatestBitmap()
            if (settledBitmap != null) {
                val settledCrop = withContext(Dispatchers.Default) {
                    engineManager.prepareFrameForZone(
                        fullScreenBitmap = settledBitmap,
                        zone = settingsSnapshot.captureZone,
                        overlayRectsInScreen = listOfNotNull(getViewScreenRect(floatingCardRoot)),
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                }
                settledBitmap.recycle()
                cropResult.bitmap.recycle()
                cropResult = settledCrop
            }
            val finalSig = withContext(Dispatchers.Default) {
                engineManager.computeLuminanceSignature(cropResult.bitmap)
            }

            val localText = engineManager.recognizeLocalText(
                bitmap = cropResult.bitmap,
                script = settingsSnapshot.sourceLanguage.script,
                targetLanguage = settingsSnapshot.targetLanguage
            )

            val shouldTranslate = when {
                manualForce -> true
                localText.isNotBlank() ->
                    engineManager.isTextSignificantlyDifferent(lastSeenRawText, localText)
                settingsSnapshot.provider == TranslationProvider.OPENAI ->
                    engineManager.isVisuallyDifferent(lastVisualSig, finalSig, minMeanDelta = 14f)
                else -> false
            }

            if (!shouldTranslate) {
                return CycleResult(newVisualSig = finalSig)
            }

            updateRunningState(isTranslating = true)
            updateOverlayDot(isTranslating = true)

            val outcome = engineManager.translateBitmap(
                bitmap = cropResult.bitmap,
                settings = settingsSnapshot,
                ocrHint = localText.takeIf { it.isNotBlank() }
            )

            return when (outcome) {
                is ScreenAnalysisOutcome.Translated -> {
                    showTranslationInFloatingCard(outcome.record)
                    CycleResult(
                        newVisualSig = finalSig,
                        newRawText = outcome.record.originalText.ifBlank { localText }
                    )
                }
                ScreenAnalysisOutcome.NoTextFound -> {
                    CycleResult(newVisualSig = finalSig, newRawText = localText.ifBlank { null })
                }
                ScreenAnalysisOutcome.SameLanguageSkipped -> {
                    CycleResult(newVisualSig = finalSig, newRawText = localText)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (oom: OutOfMemoryError) {
            Log.e(TAG, "Low memory during floating card translation", oom)
            engineManager.clearTranslatorCache()
            return CycleResult()
        } catch (t: Throwable) {
            Log.e(TAG, "Floating card translation cycle error", t)
            return CycleResult(error = t.localizedMessage ?: "Ошибка перевода")
        } finally {
            cropResult?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            capturedBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private suspend fun runInPlaceCycle(
        settingsSnapshot: HudSettings,
        lastVisualSig: ByteArray?,
        lastBlockStamps: List<BlockStamp>,
        manualForce: Boolean,
        probeTrigger: Boolean
    ): CycleResult {
        var probeBitmap: Bitmap? = null
        var probeCrop: ZoneCropResult? = null
        var cleanCrop: ZoneCropResult? = null
        var probeSig: ByteArray? = null

        var visualChanged = false

        try {
            var cleanBitmap: Bitmap? = null

            if (!manualForce && !probeTrigger) {
                probeBitmap = captureLatestBitmap() ?: return CycleResult()
                if (isOrientationMismatched(probeBitmap)) {
                    probeBitmap.recycle()
                    probeBitmap = null
                    return CycleResult()
                }
                val maskRects = buildList {
                    getViewScreenRect(miniPillRoot)?.let { add(it) }
                    addAll(activePatchRects)
                }
                probeCrop = withContext(Dispatchers.Default) {
                    engineManager.prepareFrameForZone(
                        fullScreenBitmap = probeBitmap,
                        zone = settingsSnapshot.captureZone,
                        overlayRectsInScreen = maskRects,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                }
                probeBitmap.recycle()
                probeBitmap = null

                probeSig = withContext(Dispatchers.Default) {
                    engineManager.computeLuminanceSignature(probeCrop.bitmap)
                }

                val hasActive = activePatchRects.isNotEmpty()
                val minDelta = if (hasActive) 3.2f else 1.5f
                val minFraction = if (hasActive) 0.025f else 0.008f
                visualChanged = engineManager.isVisuallyDifferent(
                    lastVisualSig,
                    probeSig,
                    minMeanDelta = minDelta,
                    minChangedFraction = minFraction
                )
                if (!visualChanged) {
                    return CycleResult()
                }

                if (hasActive) {
                    // Inspect visible regions outside existing patches WITHOUT hiding the overlay first
                    val majorSceneJump = engineManager.isVisuallyDifferent(
                        lastVisualSig,
                        probeSig,
                        minMeanDelta = 18f,
                        minChangedFraction = 0.38f
                    )
                    if (!majorSceneJump) {
                        val visibleBlocks = engineManager.recognizeTextBlocks(
                            bitmap = probeCrop.bitmap,
                            script = settingsSnapshot.sourceLanguage.script,
                            cropTopPx = probeCrop.cropTopPx,
                            fullBitmapWidth = probeCrop.fullBitmapWidth,
                            fullBitmapHeight = probeCrop.fullBitmapHeight,
                            screenWidth = screenWidth,
                            screenHeight = screenHeight,
                            targetLanguage = settingsSnapshot.targetLanguage
                        )
                        val newVisibleBlocks = visibleBlocks.filter { nb ->
                            activePatchRects.none { pr ->
                                engineManager.rectsOverlapSubstantially(pr, nb.screenRect)
                            }
                        }
                        if (newVisibleBlocks.isEmpty()) {
                            return CycleResult(newVisualSig = probeSig)
                        }
                        val partialOutcome = engineManager.translateNewVisibleBlocksAndMerge(
                            newVisibleBlocks = newVisibleBlocks,
                            activePatches = activePatches,
                            settings = settingsSnapshot,
                            onBeforeTranslate = {
                                updateRunningState(isTranslating = true)
                                updateOverlayDot(isTranslating = true)
                            }
                        ) ?: return CycleResult(newVisualSig = probeSig)

                        activePatches = partialOutcome.patches
                        activePatchRects = partialOutcome.patches.map { it.screenRect }
                        inPlaceOverlayView?.setPatches(partialOutcome.patches)

                        val updatedSig = withContext(Dispatchers.Default) {
                            engineManager.computeSignatureFromZoneCrop(
                                crop = probeCrop,
                                overlayRectsInScreen = activePatchRects,
                                screenWidth = screenWidth,
                                screenHeight = screenHeight
                            )
                        }
                        return CycleResult(newVisualSig = updatedSig)
                    }
                }

                probeCrop.bitmap.recycle()
                probeCrop = null
            }

            if (activePatches.isEmpty()) {
                cleanBitmap = captureLatestBitmap()
            } else {
                try {
                    synchronized(readerLock) {
                        runCatching { imageReader?.acquireLatestImage()?.close() }
                    }
                    inPlaceOverlayView?.visibility = View.INVISIBLE
                    delay(28L)
                    cleanBitmap = captureLatestBitmap()
                    if (cleanBitmap == null) {
                        delay(18L)
                        cleanBitmap = captureLatestBitmap()
                    }
                } finally {
                    inPlaceOverlayView?.visibility = View.VISIBLE
                }
            }

            if (!serviceScope.isActive || isPaused || mediaProjection == null) {
                activePatches = emptyList()
                activePatchRects = emptyList()
                inPlaceOverlayView?.clearPatches()
                cleanBitmap?.recycle()
                return CycleResult(newBlockStamps = emptyList())
            }

            if (cleanBitmap == null) return CycleResult()
            if (isOrientationMismatched(cleanBitmap)) {
                cleanBitmap.recycle()
                return CycleResult()
            }

            val pillOnly = listOfNotNull(getViewScreenRect(miniPillRoot))
            cleanCrop = withContext(Dispatchers.Default) {
                engineManager.prepareFrameForZone(
                    fullScreenBitmap = cleanBitmap,
                    zone = settingsSnapshot.captureZone,
                    overlayRectsInScreen = pillOnly,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            }
            cleanBitmap.recycle()

            val blocks = engineManager.recognizeTextBlocks(
                bitmap = cleanCrop.bitmap,
                script = settingsSnapshot.sourceLanguage.script,
                cropTopPx = cleanCrop.cropTopPx,
                fullBitmapWidth = cleanCrop.fullBitmapWidth,
                fullBitmapHeight = cleanCrop.fullBitmapHeight,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                targetLanguage = settingsSnapshot.targetLanguage
            )

            if (blocks.isEmpty()) {
                activePatches = emptyList()
                activePatchRects = emptyList()
                inPlaceOverlayView?.clearPatches()
                val emptySig = probeSig ?: withContext(Dispatchers.Default) {
                    engineManager.computeSignatureFromZoneCrop(
                        crop = cleanCrop,
                        overlayRectsInScreen = emptyList(),
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                }
                return CycleResult(
                    newVisualSig = emptySig,
                    newBlockStamps = emptyList(),
                    performedCleanCheck = true
                )
            }

            val inPlaceOutcome = engineManager.translateIncrementalInPlaceBlocks(
                currBlocks = blocks,
                activePatches = activePatches,
                settings = settingsSnapshot,
                forceAll = manualForce,
                preserveSingleFlicker = !visualChanged && !manualForce,
                onBeforeTranslate = {
                    updateRunningState(isTranslating = true)
                    updateOverlayDot(isTranslating = true)
                }
            )

            if (inPlaceOutcome == null) {
                val steadySig = probeSig ?: withContext(Dispatchers.Default) {
                    engineManager.computeSignatureFromZoneCrop(
                        crop = cleanCrop,
                        overlayRectsInScreen = activePatchRects,
                        screenWidth = screenWidth,
                        screenHeight = screenHeight
                    )
                }
                return CycleResult(
                    newVisualSig = steadySig,
                    performedCleanCheck = true
                )
            }

            activePatches = inPlaceOutcome.patches
            activePatchRects = inPlaceOutcome.patches.map { it.screenRect }
            inPlaceOverlayView?.setPatches(inPlaceOutcome.patches)

            val nextProbeSig = withContext(Dispatchers.Default) {
                engineManager.computeSignatureFromZoneCrop(
                    crop = cleanCrop,
                    overlayRectsInScreen = activePatchRects,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight
                )
            }

            return CycleResult(
                newVisualSig = nextProbeSig,
                newBlockStamps = engineManager.buildBlockStamps(blocks),
                performedCleanCheck = true
            )
        } catch (e: CancellationException) {
            throw e
        } catch (oom: OutOfMemoryError) {
            inPlaceOverlayView?.visibility = View.VISIBLE
            Log.e(TAG, "Low memory during in-place translation", oom)
            engineManager.clearTranslatorCache()
            return CycleResult(performedCleanCheck = true)
        } catch (t: Throwable) {
            inPlaceOverlayView?.visibility = View.VISIBLE
            Log.e(TAG, "In-place translation cycle error", t)
            return CycleResult(
                performedCleanCheck = true,
                error = t.localizedMessage ?: "Ошибка перевода"
            )
        } finally {
            probeCrop?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            cleanCrop?.bitmap?.let { if (!it.isRecycled) it.recycle() }
            probeBitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun isOrientationMismatched(bitmap: Bitmap): Boolean {
        if (screenWidth == screenHeight || bitmap.width == bitmap.height) return false
        return (bitmap.width > bitmap.height) != (screenWidth > screenHeight)
    }

    private fun captureLatestBitmap(): Bitmap? {
        synchronized(readerLock) {
            val reader = imageReader ?: return null
            val image = try {
                reader.acquireLatestImage()
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to acquire image from ImageReader", t)
                return null
            } ?: return null

            var rawBitmap: Bitmap? = null
            return try {
                val planes = image.planes
                if (planes.isEmpty()) return null
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * image.width

                rawBitmap = Bitmap.createBitmap(
                    image.width + rowPadding / pixelStride,
                    image.height,
                    Bitmap.Config.ARGB_8888
                )
                rawBitmap.copyPixelsFromBuffer(buffer)
                if (rowPadding == 0) {
                    val res = rawBitmap
                    rawBitmap = null
                    res
                } else {
                    val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
                    rawBitmap.recycle()
                    rawBitmap = null
                    cropped
                }
            } catch (oom: OutOfMemoryError) {
                Log.e(TAG, "OutOfMemoryError during screen capture", oom)
                rawBitmap?.let { if (!it.isRecycled) it.recycle() }
                engineManager.clearTranslatorCache()
                null
            } catch (t: Throwable) {
                Log.e(TAG, "Bitmap conversion failed", t)
                rawBitmap?.let { if (!it.isRecycled) it.recycle() }
                null
            } finally {
                runCatching { image.close() }
            }
        }
    }

    private fun getViewScreenRect(view: View?): Rect? {
        if (view == null || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
            return null
        }
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingCardOverlay() {
        if (floatingCardRoot != null) return
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(12))
            elevation = dp(8).toFloat()
        }

        val bgDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(18).toFloat()
            setColor(Color.argb((currentSettings.hudOpacity * 255).toInt(), 15, 23, 42))
            setStroke(dp(1), Color.argb(165, 56, 189, 248))
        }
        cardBackground = bgDrawable
        root.background = bgDrawable

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            val size = dp(9)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(8) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#34D399"))
            }
        }
        statusDotView = dot

        val badge = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            text = "LINGUAHUD • ${currentSettings.sourceLanguage.badge} → ${currentSettings.targetLanguage.badge}"
            setTextColor(Color.parseColor("#7DD3FC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        badgeTextView = badge

        val pauseBtn = ImageButton(this).apply {
            val btnSize = dp(32)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = dp(4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(40, 255, 255, 255))
            }
            setImageResource(android.R.drawable.ic_media_pause)
            setColorFilter(Color.parseColor("#F1F5F9"))
            contentDescription = "Пауза автоперевода"
            setOnClickListener {
                isPaused = !isPaused
                updateRunningState(isTranslating = false)
                updateOverlayForPauseState()
                updateNotification()
            }
        }
        pauseButtonView = pauseBtn

        val closeBtn = ImageButton(this).apply {
            val btnSize = dp(32)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(45, 248, 113, 113))
            }
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.parseColor("#FCA5A5"))
            contentDescription = "Остановить переводчик"
            setOnClickListener { stopTranslatorAndSelf() }
        }

        headerRow.addView(dot)
        headerRow.addView(badge)
        headerRow.addView(pauseBtn)
        headerRow.addView(closeBtn)

        val origTv = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            visibility = View.GONE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        originalTextView = origTv

        val transTv = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
            text = "Автоперевод готов. Откройте игру — текст появится здесь сам."
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, currentSettings.hudFontSizeSp)
            setLineSpacing(dp(2).toFloat(), 1.15f)
            maxLines = 6
            ellipsize = TextUtils.TruncateAt.END
        }
        translatedTextView = transTv

        val errTv = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            setTextColor(Color.parseColor("#FCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            visibility = View.GONE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        errorTextView = errTv

        root.addView(headerRow)
        root.addView(origTv)
        root.addView(transTv)
        root.addView(errTv)

        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (currentSettings.ghostMode) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }

        val maxCardWidth = minOf((screenWidth * 0.90f).roundToInt(), dp(420))
        val params = WindowManager.LayoutParams(
            maxCardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenWidth - maxCardWidth) / 2).coerceAtLeast(0)
            y = dp(48)
        }

        attachDragListener(root, params, wm)
        floatingCardRoot = root
        floatingCardParams = params
        runCatching { wm.addView(root, params) }
            .onFailure { Log.e(TAG, "Failed to attach floating overlay", it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showInPlaceReplacementOverlays() {
        val wm = windowManager ?: return
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).roundToInt()

        // 1. Full-screen pass-through canvas drawing translated patches directly over game text
        val canvasView = InPlaceOverlayView(this).apply {
            updateStyle(currentSettings.inPlaceBgOpacity, currentSettings.hudFontSizeSp)
        }
        val fullParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        inPlaceOverlayView = canvasView
        inPlaceOverlayParams = fullParams
        runCatching { wm.addView(canvasView, fullParams) }
            .onFailure { Log.e(TAG, "Failed to attach in-place canvas overlay", it) }

        // 2. Compact draggable mini-pill for Refresh / Pause / Stop controls
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(6), dp(8), dp(6))
            elevation = dp(8).toFloat()
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(50).toFloat()
                setColor(Color.argb(225, 15, 23, 42))
                setStroke(dp(1), Color.argb(175, 56, 189, 248))
            }
        }

        val dot = View(this).apply {
            val size = dp(9)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(6) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#34D399"))
            }
        }
        miniDotView = dot

        val refreshBtn = ImageButton(this).apply {
            val btnSize = dp(30)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = dp(4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(40, 56, 189, 248))
            }
            setImageResource(android.R.drawable.ic_popup_sync)
            setColorFilter(Color.parseColor("#7DD3FC"))
            contentDescription = "Обновить перевод экрана"
            setOnClickListener { forceRescanRequested = true }
        }

        val pauseBtn = ImageButton(this).apply {
            val btnSize = dp(30)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply { marginEnd = dp(4) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(40, 255, 255, 255))
            }
            setImageResource(android.R.drawable.ic_media_pause)
            setColorFilter(Color.parseColor("#F1F5F9"))
            contentDescription = "Пауза автоперевода"
            setOnClickListener {
                isPaused = !isPaused
                if (isPaused) {
                    activePatches = emptyList()
                    activePatchRects = emptyList()
                    inPlaceOverlayView?.clearPatches()
                    engineManager.clearSessionTranslationCache()
                } else {
                    forceRescanRequested = true
                }
                updateRunningState(isTranslating = false)
                updateOverlayForPauseState()
                updateNotification()
            }
        }
        miniPauseBtn = pauseBtn

        val closeBtn = ImageButton(this).apply {
            val btnSize = dp(30)
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(45, 248, 113, 113))
            }
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setColorFilter(Color.parseColor("#FCA5A5"))
            contentDescription = "Остановить переводчик"
            setOnClickListener { stopTranslatorAndSelf() }
        }

        pill.addView(dot)
        pill.addView(refreshBtn)
        pill.addView(pauseBtn)
        pill.addView(closeBtn)

        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(14)
            y = dp(42)
        }

        attachDragListener(pill, pillParams, wm)
        miniPillRoot = pill
        miniPillParams = pillParams
        runCatching { wm.addView(pill, pillParams) }
            .onFailure { Log.e(TAG, "Failed to attach mini pill", it) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachDragListener(
        view: View,
        params: WindowManager.LayoutParams,
        wm: WindowManager
    ) {
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> {
                    if (!isPaused) {
                        pendingTapRescanAtMs = SystemClock.uptimeMillis() + 320L
                    }
                    false
                }
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).roundToInt()
                    val dy = (event.rawY - touchY).roundToInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragging = true
                    params.x = (initialX + dx).coerceIn(0, (screenWidth - view.width).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (screenHeight - view.height).coerceAtLeast(0))
                    runCatching { wm.updateViewLayout(view, params) }
                    true
                }
                MotionEvent.ACTION_UP -> dragging
                else -> false
            }
        }
    }

    private fun applyHudStyling(settings: HudSettings) {
        val alpha = (settings.hudOpacity.coerceIn(0.70f, 1f) * 255).roundToInt()
        cardBackground?.setColor(Color.argb(alpha, 15, 23, 42))
        translatedTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.hudFontSizeSp)
        badgeTextView?.text = "LINGUAHUD • ${settings.sourceLanguage.badge} → ${settings.targetLanguage.badge}"

        originalTextView?.let { orig ->
            orig.visibility = if (settings.showOriginalText && orig.text.isNotBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }

        val root = floatingCardRoot
        val params = floatingCardParams
        if (root != null && params != null && root.isAttachedToWindow) {
            var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            if (settings.ghostMode) {
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            } else {
                flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            }
            if (params.flags != flags) {
                params.flags = flags
                runCatching { windowManager?.updateViewLayout(root, params) }
            }
        }

        inPlaceOverlayView?.updateStyle(settings.inPlaceBgOpacity, settings.hudFontSizeSp)
    }

    private fun showTranslationInFloatingCard(record: TranslationRecord) {
        errorTextView?.visibility = View.GONE
        translatedTextView?.text = record.translatedText
        originalTextView?.let { orig ->
            orig.text = record.originalText
            orig.visibility = if (currentSettings.showOriginalText && record.originalText.isNotBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }
        badgeTextView?.text = "LINGUAHUD • ${record.detectedLang} → ${record.targetLang}"
    }

    private fun showErrorInFloatingCard(message: String) {
        errorTextView?.apply {
            text = message
            visibility = View.VISIBLE
        }
    }

    private fun updateOverlayDot(isTranslating: Boolean) {
        val colorHex = when {
            isPaused -> "#94A3B8"
            isTranslating -> "#FBBF24"
            else -> "#34D399"
        }
        val parsed = Color.parseColor(colorHex)
        (statusDotView?.background as? GradientDrawable)?.setColor(parsed)
        (miniDotView?.background as? GradientDrawable)?.setColor(parsed)
    }

    private fun updateOverlayForPauseState() {
        updateOverlayDot(isTranslating = false)
        val iconRes = if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        pauseButtonView?.setImageResource(iconRes)
        miniPauseBtn?.setImageResource(iconRes)
        badgeTextView?.text = if (isPaused) {
            "ПАУЗА • ${currentSettings.sourceLanguage.badge} → ${currentSettings.targetLanguage.badge}"
        } else {
            "LINGUAHUD • ${currentSettings.sourceLanguage.badge} → ${currentSettings.targetLanguage.badge}"
        }
    }

    private fun updateRunningState(isTranslating: Boolean, customMsg: String? = null) {
        val modeTag = currentSettings.overlayDisplayMode.labelRu
        val msg = customMsg ?: when {
            isPaused -> "Автоперевод на паузе"
            isTranslating -> "Перевод экрана…"
            else -> "$modeTag (${currentSettings.captureZone.labelRu})"
        }
        LiveTranslatorHub.updateServiceStatus(
            ServiceStatus.Running(
                isPaused = isPaused,
                statusMessage = msg,
                isTranslating = isTranslating
            )
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenTranslatorService::class.java).apply { action = ACTION_TOGGLE_PAUSE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenTranslatorService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = if (isPaused) getString(R.string.notif_title_paused) else getString(R.string.notif_title_active)
        val text = if (isPaused) getString(R.string.notif_text_paused) else getString(R.string.notif_text_watching)
        val pauseActionLabel = if (isPaused) getString(R.string.notif_action_resume) else getString(R.string.notif_action_pause)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, pauseActionLabel, pauseIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)
            .build()
    }

    private fun stopTranslatorAndSelf() {
        mainHandler.removeCallbacksAndMessages(null)
        cleanupResources()
        LiveTranslatorHub.updateServiceStatus(ServiceStatus.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun removeFloatingCard() {
        floatingCardRoot?.let { view ->
            view.visibility = View.GONE
            runCatching { windowManager?.removeViewImmediate(view) }
                .onFailure { runCatching { windowManager?.removeView(view) } }
        }
        floatingCardRoot = null
        floatingCardParams = null
        statusDotView = null
        badgeTextView = null
        pauseButtonView = null
        originalTextView = null
        translatedTextView = null
        errorTextView = null
        cardBackground = null
    }

    private fun removeInPlaceOverlay() {
        activePatches = emptyList()
        activePatchRects = emptyList()
        inPlaceOverlayView?.let { view ->
            view.clearPatches()
            view.visibility = View.GONE
            runCatching { windowManager?.removeViewImmediate(view) }
                .onFailure { runCatching { windowManager?.removeView(view) } }
        }
        inPlaceOverlayView = null
        inPlaceOverlayParams = null

        miniPillRoot?.let { view ->
            view.visibility = View.GONE
            runCatching { windowManager?.removeViewImmediate(view) }
                .onFailure { runCatching { windowManager?.removeView(view) } }
        }
        miniPillRoot = null
        miniPillParams = null
        miniDotView = null
        miniPauseBtn = null
    }

    private fun cleanupCaptureOnly() {
        mainHandler.removeCallbacks(resizeRunnable)
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        scanJob?.cancel()
        scanJob = null
        virtualDisplay?.release()
        virtualDisplay = null
        synchronized(readerLock) {
            runCatching { imageReader?.close() }
            imageReader = null
        }
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
        engineManager.clearSessionTranslationCache()
    }

    private fun cleanupResources() {
        cleanupCaptureOnly()
        removeFloatingCard()
        removeInPlaceOverlay()
    }
}
