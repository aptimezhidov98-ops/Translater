package com.example.service

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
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
import android.provider.Settings
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.Log
import android.util.TypedValue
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
import com.example.engine.ScreenAnalysisOutcome
import com.example.engine.TranslationEngineManager
import com.example.model.HudSettings
import com.example.model.ServiceStatus
import com.example.model.TranslationEngine
import com.example.model.TranslationRecord
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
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

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var settingsRepository: SettingsRepository
    private val engineManager = TranslationEngineManager()

    private var windowManager: WindowManager? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var currentSettings = HudSettings()
    private var isPaused = false
    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = DisplayMetrics.DENSITY_HIGH
    private var captureWidth = 720
    private var captureHeight = 1280

    private var scanJob: Job? = null
    private var settingsJob: Job? = null

    // Floating HUD Overlay views
    private var overlayRoot: LinearLayout? = null
    private var overlayLayoutParams: WindowManager.LayoutParams? = null
    private var statusDotView: View? = null
    private var badgeTextView: TextView? = null
    private var pauseButtonView: ImageButton? = null
    private var originalTextView: TextView? = null
    private var translatedTextView: TextView? = null
    private var errorTextView: TextView? = null
    private var cardBackground: GradientDrawable? = null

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
        createNotificationChannel()

        settingsJob = serviceScope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                currentSettings = settings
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
                updateRunningState(isTranslating = false)
                updateOverlayForPauseState()
                updateNotification()
                return START_STICKY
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
                return START_STICKY
            }
            else -> return START_NOT_STICKY
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mediaProjection != null) {
            mainHandler.post {
                recreateVirtualDisplayForCurrentScreen()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        cleanupResources()
        serviceScope.cancel()
        engineManager.release()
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
        val projection = projectionManager.getMediaProjection(resultCode, resultData)
        if (projection == null) {
            LiveTranslatorHub.updateServiceStatus(
                ServiceStatus.Error("Не удалось инициализировать захват экрана.")
            )
            stopSelf()
            return
        }

        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        updateScreenDimensions()
        createVirtualDisplay()
        showFloatingOverlay()

        isPaused = false
        updateRunningState(isTranslating = false)
        startAutoScanLoop()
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

        val maxDim = 960f
        val scale = minOf(1f, maxDim / max(screenWidth, screenHeight).toFloat())
        captureWidth = max(240, (screenWidth * scale).roundToInt())
        captureHeight = max(240, (screenHeight * scale).roundToInt())
    }

    @SuppressLint("WrongConstant")
    private fun createVirtualDisplay() {
        val projection = mediaProjection ?: return
        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "LinguaHUD_VirtualDisplay",
            captureWidth,
            captureHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            mainHandler
        )
    }

    private fun recreateVirtualDisplayForCurrentScreen() {
        updateScreenDimensions()
        virtualDisplay?.release()
        imageReader?.close()
        createVirtualDisplay()
        // Keep overlay within bounds after orientation flip
        val params = overlayLayoutParams
        val root = overlayRoot
        if (params != null && root != null) {
            params.x = params.x.coerceIn(0, (screenWidth - 120).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (screenHeight - 160).coerceAtLeast(0))
            runCatching { windowManager?.updateViewLayout(root, params) }
        }
    }

    private fun startAutoScanLoop() {
        scanJob?.cancel()
        scanJob = serviceScope.launch {
            var lastVisualSig: ByteArray? = null
            var lastSeenRawText = ""
            var consecutiveErrors = 0

            while (isActive) {
                val interval = currentSettings.scanIntervalMs.coerceIn(700L, 4000L)
                if (isPaused) {
                    delay(450L)
                    continue
                }

                val capturedBitmap = captureLatestBitmap()
                if (capturedBitmap == null) {
                    delay(interval)
                    continue
                }

                var zoneBitmap: Bitmap? = null
                try {
                    val overlayRect = getOverlayScreenRect()
                    val settingsSnapshot = currentSettings

                    zoneBitmap = withContext(Dispatchers.Default) {
                        engineManager.prepareFrameForZone(
                            fullScreenBitmap = capturedBitmap,
                            zone = settingsSnapshot.captureZone,
                            overlayScreenRect = overlayRect,
                            screenWidth = screenWidth,
                            screenHeight = screenHeight
                        )
                    }
                    capturedBitmap.recycle()

                    val sig = withContext(Dispatchers.Default) {
                        engineManager.computeLuminanceSignature(zoneBitmap)
                    }

                    // 1. Visual check: if screen hasn't changed visually at all, skip OCR
                    if (!engineManager.isVisuallyDifferent(lastVisualSig, sig)) {
                        delay(interval)
                        continue
                    }

                    // 2. Brief settle delay so game typewriter text finishes rendering
                    delay(280L)
                    val settledBitmap = captureLatestBitmap()
                    if (settledBitmap != null) {
                        val settledZone = withContext(Dispatchers.Default) {
                            engineManager.prepareFrameForZone(
                                fullScreenBitmap = settledBitmap,
                                zone = settingsSnapshot.captureZone,
                                overlayScreenRect = getOverlayScreenRect(),
                                screenWidth = screenWidth,
                                screenHeight = screenHeight
                            )
                        }
                        settledBitmap.recycle()
                        zoneBitmap.recycle()
                        zoneBitmap = settledZone
                        lastVisualSig = withContext(Dispatchers.Default) {
                            engineManager.computeLuminanceSignature(zoneBitmap)
                        }
                    } else {
                        lastVisualSig = sig
                    }

                    // 3. Fast local OCR check: ignore moving 3D game backgrounds if text hasn't changed!
                    val localText = engineManager.recognizeLocalText(
                        zoneBitmap,
                        settingsSnapshot.sourceLanguage.script
                    )

                    val shouldTranslate = when {
                        localText.isNotBlank() ->
                            engineManager.isTextSignificantlyDifferent(lastSeenRawText, localText)
                        settingsSnapshot.engine != TranslationEngine.OFFLINE_MLKIT ->
                            // If stylized font wasn't caught by Latin/CJK OCR but visual changed strongly,
                            // allow occasional Gemini check only on strong visual delta
                            engineManager.isVisuallyDifferent(lastVisualSig, sig, minMeanDelta = 14f)
                        else -> false
                    }

                    if (!shouldTranslate) {
                        delay(interval)
                        continue
                    }

                    updateRunningState(isTranslating = true)
                    updateOverlayDot(isTranslating = true)

                    val outcome = engineManager.translateBitmap(
                        bitmap = zoneBitmap,
                        settings = settingsSnapshot,
                        ocrHint = localText.takeIf { it.isNotBlank() }
                    )

                    consecutiveErrors = 0
                    when (outcome) {
                        is ScreenAnalysisOutcome.Translated -> {
                            lastSeenRawText = outcome.record.originalText.ifBlank { localText }
                            LiveTranslatorHub.pushTranslation(outcome.record)
                            settingsRepository.saveHistory(LiveTranslatorHub.history.value)
                            showTranslationInOverlay(outcome.record)
                        }
                        ScreenAnalysisOutcome.NoTextFound -> {
                            if (localText.isNotBlank()) {
                                lastSeenRawText = localText
                            }
                        }
                        ScreenAnalysisOutcome.SameLanguageSkipped -> {
                            lastSeenRawText = localText
                        }
                    }
                    updateRunningState(isTranslating = false)
                    updateOverlayDot(isTranslating = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    consecutiveErrors++
                    Log.e(TAG, "Auto-translation cycle error", e)
                    val msg = e.localizedMessage ?: "Ошибка распознавания или перевода"
                    showErrorInOverlay(msg)
                    updateRunningState(isTranslating = false, customMsg = msg)
                    // Back off gently if repeated network errors occur
                    delay(minOf(5000L, 1200L * consecutiveErrors))
                } finally {
                    zoneBitmap?.let { if (!it.isRecycled) it.recycle() }
                    if (!capturedBitmap.isRecycled) capturedBitmap.recycle()
                }

                delay(interval)
            }
        }
    }

    private fun captureLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to acquire image from ImageReader", e)
            return null
        } ?: return null

        return try {
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val rawBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            if (rowPadding == 0) {
                rawBitmap
            } else {
                val cropped = Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height)
                rawBitmap.recycle()
                cropped
            }
        } catch (e: Exception) {
            Log.e(TAG, "Bitmap conversion failed", e)
            null
        } finally {
            image.close()
        }
    }

    private fun getOverlayScreenRect(): Rect? {
        val view = overlayRoot ?: return null
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return null
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + view.width, loc[1] + view.height)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showFloatingOverlay() {
        if (overlayRoot != null) return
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

        // Top HUD Header Row
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dot = View(this).apply {
            val size = dp(9)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginEnd = dp(8)
            }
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
            layoutParams = LinearLayout.LayoutParams(btnSize, btnSize).apply {
                marginEnd = dp(4)
            }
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
            setOnClickListener {
                stopTranslatorAndSelf()
            }
        }

        headerRow.addView(dot)
        headerRow.addView(badge)
        headerRow.addView(pauseBtn)
        headerRow.addView(closeBtn)

        val origTv = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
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
            ).apply {
                topMargin = dp(6)
            }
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
            ).apply {
                topMargin = dp(4)
            }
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

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (currentSettings.ghostMode) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }

        val maxCardWidth = minOf((screenWidth * 0.90f).roundToInt(), dp(420))
        val params = WindowManager.LayoutParams(
            maxCardWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screenWidth - maxCardWidth) / 2).coerceAtLeast(0)
            y = dp(48)
        }

        // Smooth dragging across the game screen
        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var dragging = false
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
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
                    params.x = (initialX + dx).coerceIn(0, (screenWidth - root.width).coerceAtLeast(0))
                    params.y = (initialY + dy).coerceIn(0, (screenHeight - root.height).coerceAtLeast(0))
                    runCatching { wm.updateViewLayout(root, params) }
                    true
                }
                MotionEvent.ACTION_UP -> dragging
                else -> false
            }
        }

        overlayRoot = root
        overlayLayoutParams = params
        runCatching { wm.addView(root, params) }
            .onFailure { Log.e(TAG, "Failed to attach floating overlay", it) }
    }

    private fun applyHudStyling(settings: HudSettings) {
        val alpha = (settings.hudOpacity.coerceIn(0.35f, 1f) * 255).roundToInt()
        cardBackground?.setColor(Color.argb(alpha, 15, 23, 42))
        translatedTextView?.setTextSize(TypedValue.COMPLEX_UNIT_SP, settings.hudFontSizeSp)
        badgeTextView?.text = "LINGUAHUD • ${settings.sourceLanguage.badge} → ${settings.targetLanguage.badge}"

        val orig = originalTextView
        if (orig != null) {
            orig.visibility = if (settings.showOriginalText && orig.text.isNotBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }

        val root = overlayRoot
        val params = overlayLayoutParams
        if (root != null && params != null && root.isAttachedToWindow) {
            var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            if (settings.ghostMode) {
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (params.flags != flags) {
                params.flags = flags
                runCatching { windowManager?.updateViewLayout(root, params) }
            }
        }
    }

    private fun showTranslationInOverlay(record: TranslationRecord) {
        errorTextView?.visibility = View.GONE
        translatedTextView?.text = record.translatedText
        val orig = originalTextView
        if (orig != null) {
            orig.text = record.originalText
            orig.visibility = if (currentSettings.showOriginalText && record.originalText.isNotBlank()) {
                View.VISIBLE
            } else {
                View.GONE
            }
        }
        badgeTextView?.text = "LINGUAHUD • ${record.detectedLang} → ${record.targetLang}"
    }

    private fun showErrorInOverlay(message: String) {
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
        (statusDotView?.background as? GradientDrawable)?.setColor(Color.parseColor(colorHex))
    }

    private fun updateOverlayForPauseState() {
        updateOverlayDot(isTranslating = false)
        pauseButtonView?.setImageResource(
            if (isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
        )
        badgeTextView?.text = if (isPaused) {
            "ПАУЗА • ${currentSettings.sourceLanguage.badge} → ${currentSettings.targetLanguage.badge}"
        } else {
            "LINGUAHUD • ${currentSettings.sourceLanguage.badge} → ${currentSettings.targetLanguage.badge}"
        }
    }

    private fun updateRunningState(isTranslating: Boolean, customMsg: String? = null) {
        val msg = customMsg ?: when {
            isPaused -> "Автоперевод на паузе"
            isTranslating -> "Распознавание и перевод…"
            else -> "Отслеживание экрана (${currentSettings.captureZone.labelRu})"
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
        cleanupResources()
        LiveTranslatorHub.updateServiceStatus(ServiceStatus.Idle)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupCaptureOnly() {
        scanJob?.cancel()
        scanJob = null
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
    }

    private fun cleanupResources() {
        cleanupCaptureOnly()
        overlayRoot?.let { view ->
            if (view.isAttachedToWindow) {
                runCatching { windowManager?.removeView(view) }
            }
        }
        overlayRoot = null
        overlayLayoutParams = null
    }
}
