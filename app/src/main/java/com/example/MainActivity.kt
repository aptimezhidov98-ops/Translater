package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.configureAppCheck
import com.example.ui.MainViewModel
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LinguaHudTheme
import kotlinx.coroutines.launch

private enum class AppTab(val labelRu: String) {
    HOME("Главная"),
    HISTORY("История"),
    SETTINGS("Настройки")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Configure Firebase App Check before Compose UI or ViewModel creation
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            LinguaHudTheme {
                LinguaHudApp()
            }
        }
    }
}

@Composable
private fun LinguaHudApp(viewModel: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val serviceStatus by viewModel.serviceStatus.collectAsStateWithLifecycle()
    val latestTranslation by viewModel.latestTranslation.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()
    val screenshotTestState by viewModel.screenshotTestState.collectAsStateWithLifecycle()
    val downloadedModels by viewModel.downloadedModelCodes.collectAsStateWithLifecycle()
    val downloadingModel by viewModel.downloadingModelCode.collectAsStateWithLifecycle()
    val modelMessage by viewModel.modelMessage.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(AppTab.HOME) }
    var hasOverlayPermission by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var hasNotificationPermission by remember {
        mutableStateOf(checkNotificationPermission(context))
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = Settings.canDrawOverlays(context)
                hasNotificationPermission = checkNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        if (!granted) {
            scope.launch {
                snackbarHostState.showSnackbar("Уведомления отключены — управление сервисом будет только через экран.")
            }
        }
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        hasOverlayPermission = Settings.canDrawOverlays(context)
        if (hasOverlayPermission) {
            scope.launch {
                snackbarHostState.showSnackbar("Разрешение получено! Теперь нажмите «Запустить автоперевод».")
            }
        }
    }

    val projectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            viewModel.startTranslatorService(result.resultCode, result.data!!)
            scope.launch {
                snackbarHostState.showSnackbar("Автоперевод запущен! Откройте нужную игру.")
            }
        } else {
            scope.launch {
                snackbarHostState.showSnackbar("Захват экрана отменён.")
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.translateScreenshotUri(it) }
    }

    fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        overlaySettingsLauncher.launch(intent)
    }

    fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun launchAutoTranslator() {
        if (!Settings.canDrawOverlays(context)) {
            requestOverlayPermission()
            return
        }
        val projectionManager = context.getSystemService(
            Context.MEDIA_PROJECTION_SERVICE
        ) as MediaProjectionManager
        projectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    BackHandler(enabled = selectedTab != AppTab.HOME) {
        selectedTab = AppTab.HOME
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            NavigationBar(windowInsets = WindowInsets.navigationBars) {
                AppTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    val (selectedIcon, unselectedIcon) = when (tab) {
                        AppTab.HOME -> Icons.Rounded.Home to Icons.Outlined.Home
                        AppTab.HISTORY -> Icons.Rounded.History to Icons.Outlined.History
                        AppTab.SETTINGS -> Icons.Rounded.Tune to Icons.Outlined.Tune
                    }
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = { selectedTab = tab },
                        icon = {
                            Icon(
                                imageVector = if (isSelected) selectedIcon else unselectedIcon,
                                contentDescription = tab.labelRu
                            )
                        },
                        label = { Text(tab.labelRu) },
                        modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(innerPadding)
        ) {
            when (selectedTab) {
                AppTab.HOME -> HomeScreen(
                    settings = settings,
                    serviceStatus = serviceStatus,
                    latestTranslation = latestTranslation,
                    screenshotTestState = screenshotTestState,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    onRequestOverlayPermission = ::requestOverlayPermission,
                    onRequestNotificationPermission = ::requestNotificationPermission,
                    onStartAutoTranslate = ::launchAutoTranslator,
                    onTogglePause = viewModel::togglePauseTranslator,
                    onStopAutoTranslate = viewModel::stopTranslatorService,
                    onPickScreenshot = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onDismissScreenshotResult = viewModel::dismissScreenshotResult,
                    onSourceLanguageSelected = viewModel::setSourceLanguage,
                    onTargetLanguageSelected = viewModel::setTargetLanguage,
                    onSwapLanguages = viewModel::swapLanguagesIfPossible,
                    onZoneSelected = viewModel::setCaptureZone,
                    onEngineSelected = viewModel::setEngine
                )
                AppTab.HISTORY -> HistoryScreen(
                    history = history,
                    onClearHistory = viewModel::clearHistory,
                    onCopiedNotice = { msg ->
                        scope.launch { snackbarHostState.showSnackbar(msg) }
                    }
                )
                AppTab.SETTINGS -> SettingsScreen(
                    settings = settings,
                    downloadedModelCodes = downloadedModels,
                    downloadingModelCode = downloadingModel,
                    modelMessage = modelMessage,
                    onScanIntervalChange = viewModel::setScanInterval,
                    onHudOpacityChange = viewModel::setHudOpacity,
                    onHudFontSizeChange = viewModel::setHudFontSize,
                    onShowOriginalChange = viewModel::setShowOriginal,
                    onGhostModeChange = viewModel::setGhostMode,
                    onDownloadModel = viewModel::downloadOfflineModel,
                    onDeleteModel = viewModel::deleteOfflineModel
                )
            }
        }
    }
}

private fun checkNotificationPermission(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}
