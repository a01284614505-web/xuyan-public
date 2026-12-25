package me.rerere.rikkahub.ui.pages.setting.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.DEEPSEEK_PROVIDER_ID
import me.rerere.rikkahub.data.datastore.DEFAULT_PROVIDERS
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.theme.readingBackdrop
import me.rerere.rikkahub.ui.theme.readingPageContainer
import me.rerere.rikkahub.ui.theme.readingPageTopBarColors
import me.rerere.rikkahub.ui.theme.readingTitleStyle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

private enum class ConnectionProvider(val label: String) {
    DEEPSEEK("DeepSeek"),
    COMPATIBLE("OpenAI 兼容"),
}

private val deepSeekTemplate: ProviderSetting.OpenAI
    get() = DEFAULT_PROVIDERS.filterIsInstance<ProviderSetting.OpenAI>().first { it.id == DEEPSEEK_PROVIDER_ID }

@Composable
internal fun QuickModelConnection(
    onConnected: (Model) -> Unit,
    onManageProviders: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val manager: ProviderManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var selected by rememberSaveable { mutableStateOf(ConnectionProvider.DEEPSEEK) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var compatibleUrl by rememberSaveable { mutableStateOf("") }
    var compatibleModel by rememberSaveable { mutableStateOf("") }
    var deepSeekModel by rememberSaveable { mutableStateOf("deepseek-chat") }
    // The credential stays in memory until the provider responds and avoids the saved-state bundle.
    val keys = remember { mutableStateMapOf<ConnectionProvider, String>() }
    var showKey by remember(selected) { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val custom = selected == ConnectionProvider.COMPATIBLE
    val url = if (custom) compatibleUrl.trim().toHttpUrlOrNull() else deepSeekTemplate.baseUrl.toHttpUrlOrNull()
    val endpointValid = url != null && url.username.isEmpty() && url.password.isEmpty() &&
        url.query == null && url.fragment == null &&
        !url.encodedPath.trimEnd('/').endsWith("/chat/completions", ignoreCase = true)
    val modelId = (if (custom) compatibleModel else deepSeekModel).trim()
    val key = keys[selected].orEmpty()
    val enabled = !connecting && endpointValid && modelId.isNotBlank() && key.isNotBlank()

    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("连接模型", style = readingTitleStyle(MaterialTheme.typography.titleLarge)) },
                navigationIcon = {
                    if (onBack == null) {
                        BackButton()
                    } else {
                        IconButton(onClick = onBack) {
                            Icon(HugeIcons.ArrowLeft01, stringResource(R.string.back))
                        }
                    }
                },
                colors = readingPageTopBarColors(),
            )
        },
        modifier = Modifier.readingBackdrop(),
        containerColor = readingPageContainer(),
    ) { insets ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(insets)
                .consumeWindowInsets(insets)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ConnectedChoiceButtons(
                options = ConnectionProvider.entries,
                selected = selected,
                onSelect = {
                    if (!connecting) {
                        selected = it
                        error = null
                    }
                },
            ) { provider, active -> ConnectedChoiceLabel(provider.label, active) }
            OutlinedTextField(
                value = key,
                onValueChange = {
                    keys[selected] = it
                    error = null
                },
                label = { Text(stringResource(R.string.setting_provider_page_api_key)) },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }, enabled = !connecting) {
                        Icon(
                            imageVector = if (showKey) HugeIcons.ViewOff else HugeIcons.View,
                            contentDescription = if (showKey) "隐藏 API Key" else "显示 API Key",
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                enabled = !connecting,
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            )
            if (custom) {
                OutlinedTextField(
                    value = compatibleUrl,
                    onValueChange = {
                        compatibleUrl = it
                        error = null
                    },
                    label = { Text("API 基础地址") },
                    placeholder = { Text("https://example.com/v1") },
                    singleLine = true,
                    isError = compatibleUrl.isNotBlank() && !endpointValid,
                    supportingText = if (compatibleUrl.isNotBlank() && !endpointValid) {
                        { Text("请填写基础地址，例如 https://example.com/v1，不含 /chat/completions。") }
                    } else null,
                    enabled = !connecting,
                    shape = MaterialTheme.shapes.large,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (custom || advanced) {
                OutlinedTextField(
                    value = if (custom) compatibleModel else deepSeekModel,
                    onValueChange = {
                        if (custom) compatibleModel = it else deepSeekModel = it
                        error = null
                    },
                    label = { Text("模型 ID") },
                    singleLine = true,
                    enabled = !connecting,
                    shape = MaterialTheme.shapes.large,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Button(
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (connecting) return@Button
                    val endpoint = url ?: return@Button
                    val baseUrl = endpoint.toString().trimEnd('/')
                    val model = Model(
                        modelId = modelId,
                        displayName = modelId,
                        inputModalities = ModelRegistry.MODEL_INPUT_MODALITIES.getData(modelId),
                        outputModalities = ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(modelId),
                        abilities = ModelRegistry.MODEL_ABILITIES.getData(modelId),
                    )
                    val provider = if (custom) {
                        ProviderSetting.OpenAI(name = endpoint.host, baseUrl = baseUrl, apiKey = key.trim(), models = listOf(model))
                    } else {
                        deepSeekTemplate.copy(id = Uuid.random(), apiKey = key.trim(), models = listOf(model), enabled = true)
                    }
                    connecting = true
                    showKey = false
                    error = null
                    focusManager.clearFocus()
                    scope.launch {
                        try {
                            var receivedText = false
                            var finishedNormally = false
                            withTimeout(45_000) {
                                manager.getProviderByType(provider).streamText(
                                    providerSetting = provider,
                                    messages = listOf(UIMessage.user("Reply with OK.")),
                                    params = TextGenerationParams(model = model),
                                ).collect { chunk ->
                                    when (chunk) {
                                        is StreamChunk.TextDelta -> if (chunk.text.isNotBlank()) receivedText = true
                                        is StreamChunk.Finish -> finishedNormally = chunk.finishReason in setOf("stop", "length")
                                        else -> Unit
                                    }
                                }
                            }
                            if (!receivedText) {
                                error = "连接未返回正文，请检查模型 ID 后重试。"
                                return@launch
                            }
                            if (!finishedNormally) {
                                error = "连接未完整结束，原有设置未变更。请重试。"
                                return@launch
                            }
                            settingsStore.update { latest ->
                                val unusedDeepSeek = latest.providers
                                    .filterIsInstance<ProviderSetting.OpenAI>()
                                    .firstOrNull { it == deepSeekTemplate && it.apiKey.isBlank() && it.models.isEmpty() }
                                    .takeUnless { custom }
                                val providers = if (unusedDeepSeek != null) {
                                    latest.providers.map { if (it.id == unusedDeepSeek.id) provider.copy(id = it.id) else it }
                                } else {
                                    listOf(provider) + latest.providers
                                }
                                latest.copy(
                                    providers = providers,
                                    chatModelId = latest.findModelById(latest.chatModelId)?.id ?: model.id,
                                    fastModelId = latest.findModelById(latest.fastModelId)?.id ?: model.id,
                                    translateModeId = latest.findModelById(latest.translateModeId)?.id ?: model.id,
                                )
                            }
                            keys.remove(selected)
                            onConnected(model)
                        } catch (_: TimeoutCancellationException) {
                            error = "连接超时，请重试。"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = "连接或保存失败，请检查 API 地址、密钥和模型 ID。"
                        } finally {
                            connecting = false
                        }
                    }
                },
            ) {
                Text(if (connecting) "正在连接…" else "连接")
            }
            if (connecting) LinearWavyProgressIndicator(modifier = Modifier.fillMaxWidth())
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            if (!custom) {
                TextButton(onClick = { advanced = !advanced }, enabled = !connecting) {
                    Text(if (advanced) "收起高级连接设置" else "高级连接设置")
                }
            }
            TextButton(onClick = onManageProviders, enabled = !connecting) {
                Text("管理服务商")
            }
        }
    }
}
