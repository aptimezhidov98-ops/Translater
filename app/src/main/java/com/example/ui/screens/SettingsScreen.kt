package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.model.ApiKeyTestState
import com.example.model.HudSettings
import com.example.model.TranslationProvider
import com.example.ui.components.LiveHudPreviewCard
import com.google.mlkit.nl.translate.TranslateLanguage
import kotlin.math.roundToInt

private data class OfflinePackInfo(
    val code: String,
    val labelRu: String,
    val badge: String
)

private val offlineLanguagePacks = listOf(
    OfflinePackInfo(TranslateLanguage.RUSSIAN, "Русский", "RU"),
    OfflinePackInfo(TranslateLanguage.ENGLISH, "Английский", "EN"),
    OfflinePackInfo(TranslateLanguage.JAPANESE, "Японский", "JA"),
    OfflinePackInfo(TranslateLanguage.KOREAN, "Корейский", "KO"),
    OfflinePackInfo(TranslateLanguage.CHINESE, "Китайский", "ZH"),
    OfflinePackInfo(TranslateLanguage.SPANISH, "Испанский", "ES"),
    OfflinePackInfo(TranslateLanguage.GERMAN, "Немецкий", "DE"),
    OfflinePackInfo(TranslateLanguage.FRENCH, "Французский", "FR")
)

@Composable
fun SettingsScreen(
    settings: HudSettings,
    apiKeyTestState: ApiKeyTestState,
    downloadedModelCodes: Set<String>,
    downloadingModelCode: String?,
    modelMessage: String?,
    onProviderSelected: (TranslationProvider) -> Unit,
    onApiKeyChange: (TranslationProvider, String) -> Unit,
    onProviderModelChange: (TranslationProvider, String) -> Unit,
    onCustomEndpointChange: (String) -> Unit,
    onTestConnection: () -> Unit,
    onScanIntervalChange: (Long) -> Unit,
    onHudOpacityChange: (Float) -> Unit,
    onInPlaceBgOpacityChange: (Float) -> Unit,
    onHudFontSizeChange: (Float) -> Unit,
    onShowOriginalChange: (Boolean) -> Unit,
    onGhostModeChange: (Boolean) -> Unit,
    onDownloadModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
    modifier: Modifier = Modifier
) {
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
                Text(
                    text = "Настройки ключей и HUD",
                    style = MaterialTheme.typography.headlineSmall
                )
            }

            item {
                ProviderApiKeysCard(
                    settings = settings,
                    apiKeyTestState = apiKeyTestState,
                    onProviderSelected = onProviderSelected,
                    onApiKeyChange = onApiKeyChange,
                    onProviderModelChange = onProviderModelChange,
                    onCustomEndpointChange = onCustomEndpointChange,
                    onTestConnection = onTestConnection
                )
            }

            item {
                LiveHudPreviewCard(settings = settings)
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Скорость авто-сканирования",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        val seconds = (settings.scanIntervalMs / 100f).roundToInt() / 10f
                        Text(
                            text = "Проверка экрана каждые ${seconds} с (только при изменении текста)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Slider(
                            value = settings.scanIntervalMs.toFloat().coerceIn(500f, 3000f),
                            onValueChange = { onScanIntervalChange(it.roundToInt().toLong()) },
                            valueRange = 500f..3000f,
                            steps = 9,
                            modifier = Modifier.testTag("scan_interval_slider")
                        )
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Внешний вид и поведение",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Непрозрачность отдельного окна: ${(settings.hudOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Slider(
                            value = settings.hudOpacity.coerceIn(0.70f, 1.0f),
                            onValueChange = onHudOpacityChange,
                            valueRange = 0.70f..1.0f,
                            modifier = Modifier.testTag("hud_opacity_slider")
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Непрозрачность чёрного фона (поверх текста): ${(settings.inPlaceBgOpacity * 100).roundToInt()}%",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Slider(
                            value = settings.inPlaceBgOpacity.coerceIn(0.40f, 1.0f),
                            onValueChange = onInPlaceBgOpacityChange,
                            valueRange = 0.40f..1.0f,
                            modifier = Modifier.testTag("in_place_opacity_slider")
                        )

                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Размер шрифта перевода: ${settings.hudFontSizeSp.roundToInt()} sp",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Slider(
                            value = settings.hudFontSizeSp,
                            onValueChange = onHudFontSizeChange,
                            valueRange = 12f..22f,
                            steps = 9,
                            modifier = Modifier.testTag("hud_font_size_slider")
                        )

                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Показывать оригинал",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = "В режиме отдельного окна показывать исходный текст над переводом",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.showOriginalText,
                                onCheckedChange = onShowOriginalChange,
                                modifier = Modifier.testTag("show_original_switch")
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Режим призрака (Ghost Mode)",
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = "Нажатия проходят сквозь отдельное окно HUD прямо в игру",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.ghostMode,
                                onCheckedChange = onGhostModeChange,
                                modifier = Modifier.testTag("ghost_mode_switch")
                            )
                        }
                    }
                }
            }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Офлайн-пакеты языков (бесплатно)",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Скачайте нужные языки один раз, чтобы переводить игры полностью без интернета и API-ключей.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (modelMessage != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                            ) {
                                Text(
                                    text = modelMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        offlineLanguagePacks.forEachIndexed { idx, pack ->
                            val isDownloaded = downloadedModelCodes.contains(pack.code)
                            val isDownloading = downloadingModelCode == pack.code
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant
                                ) {
                                    Text(
                                        text = pack.badge,
                                        style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = pack.labelRu,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier.weight(1f)
                                )
                                when {
                                    isDownloading -> {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            strokeWidth = 2.dp
                                        )
                                    }
                                    isDownloaded -> {
                                        val isPreinstalled = pack.code == TranslateLanguage.RUSSIAN ||
                                            pack.code == TranslateLanguage.ENGLISH
                                        if (isPreinstalled) {
                                            Text(
                                                text = "Предустановлен",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.tertiary
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                        }
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Загружено",
                                            tint = MaterialTheme.colorScheme.tertiary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        if (!isPreinstalled) {
                                            IconButton(
                                                onClick = { onDeleteModel(pack.code) },
                                                modifier = Modifier
                                                    .minimumInteractiveComponentSize()
                                                    .testTag("delete_model_${pack.code}")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.DeleteOutline,
                                                    contentDescription = "Удалить пакет ${pack.labelRu}",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    else -> {
                                        FilledTonalButton(
                                            onClick = { onDownloadModel(pack.code) },
                                            enabled = downloadingModelCode == null,
                                            modifier = Modifier.testTag("download_model_${pack.code}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.CloudDownload,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Скачать")
                                        }
                                    }
                                }
                            }
                            if (idx < offlineLanguagePacks.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProviderApiKeysCard(
    settings: HudSettings,
    apiKeyTestState: ApiKeyTestState,
    onProviderSelected: (TranslationProvider) -> Unit,
    onApiKeyChange: (TranslationProvider, String) -> Unit,
    onProviderModelChange: (TranslationProvider, String) -> Unit,
    onCustomEndpointChange: (String) -> Unit,
    onTestConnection: () -> Unit
) {
    val provider = settings.provider
    val ready = settings.isProviderReady()
    var keyVisible by remember(provider) { mutableStateOf(false) }

    var keyDraft by remember(provider) { mutableStateOf(settings.activeApiKey()) }
    LaunchedEffect(provider, settings.apiKeys) {
        val stored = settings.activeApiKey()
        if (stored != keyDraft.trim()) {
            keyDraft = stored
        }
    }

    var modelDraft by remember(provider) {
        mutableStateOf(settings.providerModels[provider.id].orEmpty())
    }
    LaunchedEffect(provider, settings.providerModels) {
        val stored = settings.providerModels[provider.id].orEmpty()
        if (stored != modelDraft.trim()) {
            modelDraft = stored
        }
    }

    var endpointDraft by remember { mutableStateOf(settings.customEndpointUrl) }
    LaunchedEffect(settings.customEndpointUrl) {
        if (settings.customEndpointUrl != endpointDraft.trim()) {
            endpointDraft = settings.customEndpointUrl
        }
    }

    val badgeLabel = when {
        provider == TranslationProvider.OFFLINE_MLKIT -> "Без ключа"
        ready -> "Готово"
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
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "API-ключи и провайдер перевода",
                    style = MaterialTheme.typography.titleMedium,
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
                        text = badgeLabel,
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

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Каждый пользователь вводит свой ключ — он сохраняется только на телефоне и не передаётся другим. Выберите удобный сервис:",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(TranslationProvider.entries) { item ->
                    val shortTitle = when (item) {
                        TranslationProvider.OPENAI -> "OpenAI"
                        TranslationProvider.DEEPL -> "DeepL"
                        TranslationProvider.GROQ -> "Groq"
                        TranslationProvider.OPENROUTER -> "OpenRouter"
                        TranslationProvider.CUSTOM_OPENAI -> "Свой URL"
                        TranslationProvider.OFFLINE_MLKIT -> "Офлайн"
                    }
                    FilterChip(
                        selected = item == provider,
                        onClick = { onProviderSelected(item) },
                        label = { Text(shortTitle) },
                        modifier = Modifier.testTag("settings_provider_chip_${item.id}")
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(
                        text = provider.labelRu,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = provider.subtitleRu,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (provider == TranslationProvider.OFFLINE_MLKIT) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Выбран офлайн-режим: скачайте нужные языки в блоке ниже, и перевод будет работать бесплатно без API-ключей и интернета.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary
                )
            } else {
                if (provider == TranslationProvider.CUSTOM_OPENAI) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = endpointDraft,
                        onValueChange = {
                            endpointDraft = it
                            onCustomEndpointChange(it)
                        },
                        label = { Text("Адрес API (Endpoint URL)") },
                        placeholder = { Text(TranslationProvider.CUSTOM_OPENAI.defaultEndpoint) },
                        leadingIcon = {
                            Icon(imageVector = Icons.Rounded.Link, contentDescription = null)
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("custom_endpoint_input")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedTextField(
                    value = keyDraft,
                    onValueChange = {
                        keyDraft = it
                        onApiKeyChange(provider, it)
                    },
                    label = {
                        Text(
                            if (provider.requiresApiKey) "Ваш API-ключ" else "API-ключ (если требуется)"
                        )
                    },
                    placeholder = { Text(provider.keyHint) },
                    visualTransformation = if (keyVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { keyVisible = !keyVisible },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("toggle_api_key_visibility")
                        ) {
                            Icon(
                                imageVector = if (keyVisible) {
                                    Icons.Rounded.VisibilityOff
                                } else {
                                    Icons.Rounded.Visibility
                                },
                                contentDescription = if (keyVisible) "Скрыть ключ" else "Показать ключ"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("api_key_input")
                )

                if (provider != TranslationProvider.DEEPL) {
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = modelDraft,
                        onValueChange = {
                            modelDraft = it
                            onProviderModelChange(provider, it)
                        },
                        label = { Text("Модель (необязательно)") },
                        placeholder = { Text(provider.defaultModel) },
                        supportingText = {
                            Text("По умолчанию: ${provider.defaultModel}")
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_model_input")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                FilledTonalButton(
                    onClick = onTestConnection,
                    enabled = ready && apiKeyTestState !is ApiKeyTestState.Testing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("test_api_key_button"),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    if (apiKeyTestState is ApiKeyTestState.Testing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Проверяем подключение…")
                    } else {
                        Text("Проверить ключ и перевод")
                    }
                }

                when (apiKeyTestState) {
                    ApiKeyTestState.Idle, ApiKeyTestState.Testing -> Unit
                    is ApiKeyTestState.Success -> {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = apiKeyTestState.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                    is ApiKeyTestState.Error -> {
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
                                    text = apiKeyTestState.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
