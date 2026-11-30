package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ImageSearch
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.CaptureZone
import com.example.model.HudSettings
import com.example.model.OverlayDisplayMode
import com.example.model.ScreenshotTestState
import com.example.model.ServiceStatus
import com.example.model.SourceLanguage
import com.example.model.TargetLanguage
import com.example.model.TranslationProvider
import com.example.model.TranslationRecord
import com.example.ui.components.CaptureZoneSelectorCard
import com.example.ui.components.LanguagePairCard
import com.example.ui.components.OverlayModeSelectorCard
import com.example.ui.components.SourceLanguageSheet
import com.example.ui.components.TargetLanguageSheet

@Composable
fun HomeScreen(
    settings: HudSettings,
    serviceStatus: ServiceStatus,
    latestTranslation: TranslationRecord?,
    screenshotTestState: ScreenshotTestState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartAutoTranslate: () -> Unit,
    onTogglePause: () -> Unit,
    onStopAutoTranslate: () -> Unit,
    onPickScreenshot: () -> Unit,
    onDismissScreenshotResult: () -> Unit,
    onOverlayModeSelected: (OverlayDisplayMode) -> Unit,
    onSourceLanguageSelected: (SourceLanguage) -> Unit,
    onTargetLanguageSelected: (TargetLanguage) -> Unit,
    onSwapLanguages: () -> Unit,
    onZoneSelected: (CaptureZone) -> Unit,
    onProviderSelected: (TranslationProvider) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showSourceSheet by remember { mutableStateOf(false) }
    var showTargetSheet by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                HeroBannerCard(serviceStatus = serviceStatus)
            }

            item {
                ControlLauncherCard(
                    serviceStatus = serviceStatus,
                    hasOverlayPermission = hasOverlayPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onStartAutoTranslate = onStartAutoTranslate,
                    onTogglePause = onTogglePause,
                    onStopAutoTranslate = onStopAutoTranslate
                )
            }

            if (!settings.isProviderReady()) {
                item {
                    ProviderSetupNoticeCard(
                        provider = settings.provider,
                        onOpenSettings = onOpenSettings,
                        onSwitchToOffline = { onProviderSelected(TranslationProvider.OFFLINE_MLKIT) }
                    )
                }
            }

            item {
                OverlayModeSelectorCard(
                    selectedMode = settings.overlayDisplayMode,
                    onModeSelected = onOverlayModeSelected
                )
            }

            if (latestTranslation != null) {
                item {
                    LiveLastTranslationCard(record = latestTranslation)
                }
            }

            item {
                LanguagePairCard(
                    sourceLanguage = settings.sourceLanguage,
                    targetLanguage = settings.targetLanguage,
                    onOpenSourcePicker = { showSourceSheet = true },
                    onOpenTargetPicker = { showTargetSheet = true },
                    onSwapClick = onSwapLanguages
                )
            }

            item {
                CaptureZoneSelectorCard(
                    selectedZone = settings.captureZone,
                    onZoneSelected = onZoneSelected
                )
            }

            item {
                ProviderSelectionCard(
                    settings = settings,
                    onProviderSelected = onProviderSelected,
                    onOpenSettings = onOpenSettings
                )
            }

            item {
                ScreenshotTestCard(
                    state = screenshotTestState,
                    onPickScreenshot = onPickScreenshot,
                    onDismiss = onDismissScreenshotResult
                )
            }
        }
    }

    if (showSourceSheet) {
        SourceLanguageSheet(
            selected = settings.sourceLanguage,
            onSelect = onSourceLanguageSelected,
            onDismiss = { showSourceSheet = false }
        )
    }

    if (showTargetSheet) {
        TargetLanguageSheet(
            selected = settings.targetLanguage,
            onSelect = onTargetLanguageSelected,
            onDismiss = { showTargetSheet = false }
        )
    }
}

@Composable
private fun HeroBannerCard(serviceStatus: ServiceStatus) {
    Card(
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(160.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_hero_translator),
                contentDescription = stringResource(id = R.string.hero_banner_desc),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.background.copy(alpha = 0.25f),
                                MaterialTheme.colorScheme.background.copy(alpha = 0.92f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                StatusPill(serviceStatus = serviceStatus)
                Column {
                    Text(
                        text = "LinguaHUD",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Автоперевод игр: отдельным окном или прямо поверх текста",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(serviceStatus: ServiceStatus) {
    val (dotColor, label) = when (serviceStatus) {
        ServiceStatus.Idle -> MaterialTheme.colorScheme.onSurfaceVariant to "Готов к запуску"
        is ServiceStatus.Running -> if (serviceStatus.isPaused) {
            MaterialTheme.colorScheme.secondary to "На паузе"
        } else {
            MaterialTheme.colorScheme.tertiary to serviceStatus.statusMessage
        }
        is ServiceStatus.Error -> MaterialTheme.colorScheme.error to "Требуется внимание"
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun ProviderSetupNoticeCard(
    provider: TranslationProvider,
    onOpenSettings: () -> Unit,
    onSwitchToOffline: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (provider == TranslationProvider.CUSTOM_OPENAI) {
                        "Укажите адрес сервера"
                    } else {
                        "Нужен ваш ключ для ${provider.labelRu}"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Каждый пользователь вводит свой API-ключ в Настройках — чужие ключи не вшиты в приложение. Или переключитесь на бесплатный офлайн-перевод без ключа.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("open_settings_notice_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Настроить ключ")
                }
                TextButton(
                    onClick = onSwitchToOffline,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("switch_offline_notice_button")
                ) {
                    Text("Офлайн-режим")
                }
            }
        }
    }
}

@Composable
private fun ControlLauncherCard(
    serviceStatus: ServiceStatus,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartAutoTranslate: () -> Unit,
    onTogglePause: () -> Unit,
    onStopAutoTranslate: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PermissionStatusChip(
                    icon = Icons.Rounded.Layers,
                    label = "Поверх окон",
                    granted = hasOverlayPermission,
                    onClick = onRequestOverlayPermission,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("overlay_permission_chip")
                )
                PermissionStatusChip(
                    icon = Icons.Rounded.NotificationsActive,
                    label = "Уведомления",
                    granted = hasNotificationPermission,
                    onClick = onRequestNotificationPermission,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("notification_permission_chip")
                )
            }

            if (serviceStatus is ServiceStatus.Error) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = serviceStatus.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            when (serviceStatus) {
                is ServiceStatus.Running -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onTogglePause,
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("pause_translator_button"),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(
                                imageVector = if (serviceStatus.isPaused) {
                                    Icons.Rounded.PlayArrow
                                } else {
                                    Icons.Rounded.Pause
                                },
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (serviceStatus.isPaused) "Продолжить" else "Пауза")
                        }

                        Button(
                            onClick = onStopAutoTranslate,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .height(52.dp)
                                .testTag("stop_translator_button"),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Icon(imageVector = Icons.Rounded.Stop, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Остановить")
                        }
                    }
                }
                else -> {
                    Button(
                        onClick = onStartAutoTranslate,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .testTag("start_auto_translate_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(imageVector = Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (hasOverlayPermission) {
                                "Запустить автоперевод"
                            } else {
                                "Разрешить показ поверх игр"
                            },
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionStatusChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    granted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !granted, onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        color = if (granted) {
            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = BorderStroke(
            1.dp,
            if (granted) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.outline
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
                contentDescription = null,
                tint = if (granted) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (granted) "$label: ОК" else label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LiveLastTranslationCard(record: TranslationRecord) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Последний перевод с экрана",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Text(
                        text = "${record.detectedLang} → ${record.targetLang}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = record.translatedText,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            if (record.originalText.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = record.originalText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ProviderSelectionCard(
    settings: HudSettings,
    onProviderSelected: (TranslationProvider) -> Unit,
    onOpenSettings: () -> Unit
) {
    val selectedProvider = settings.provider
    val ready = settings.isProviderReady()
    val badgeText = when {
        selectedProvider == TranslationProvider.OFFLINE_MLKIT -> "Без ключа"
        ready -> "Ключ готов"
        else -> "Нужен ключ"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Сервис перевода",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (ready) {
                        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)
                    }
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ready) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.secondary
                        },
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            TranslationProvider.entries.forEach { provider ->
                val isSelected = provider == selectedProvider
                val hasKeyForProvider = !settings.apiKeys[provider.id].isNullOrBlank()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onProviderSelected(provider) }
                        .padding(vertical = 8.dp, horizontal = 4.dp)
                        .testTag("provider_${provider.id}_row"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = { onProviderSelected(provider) }
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = provider.labelRu,
                                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            if (provider.requiresApiKey && hasKeyForProvider) {
                                Text(
                                    text = "ключ задан",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                        }
                        Text(
                            text = provider.subtitleRu,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("open_provider_settings_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Настроить свои API-ключи и модели")
            }
        }
    }
}

@Composable
private fun ScreenshotTestCard(
    state: ScreenshotTestState,
    onPickScreenshot: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Проверить на скриншоте игры",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Выберите любой скриншот из галереи, чтобы проверить точность перевода до запуска игры.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onPickScreenshot,
                enabled = state !is ScreenshotTestState.Loading,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("pick_screenshot_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                Icon(imageVector = Icons.Rounded.ImageSearch, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Выбрать скриншот")
            }

            AnimatedVisibility(visible = state !is ScreenshotTestState.Idle) {
                Column(modifier = Modifier.padding(top = 12.dp)) {
                    when (state) {
                        ScreenshotTestState.Idle -> Unit
                        ScreenshotTestState.Loading -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "Распознавание и перевод текста…",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                        is ScreenshotTestState.Success -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "Результат (${state.record.detectedLang} → ${state.record.targetLang})",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        IconButton(
                                            onClick = onDismiss,
                                            modifier = Modifier.minimumInteractiveComponentSize()
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Закрыть результат"
                                            )
                                        }
                                    }
                                    Text(
                                        text = state.record.translatedText,
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                    if (state.record.originalText.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = state.record.originalText,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        is ScreenshotTestState.Error -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = state.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = onDismiss,
                                        modifier = Modifier.minimumInteractiveComponentSize()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Закрыть ошибку"
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
