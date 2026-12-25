package me.rerere.rikkahub.ui.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ModelAbility
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.service.companion.CompanionOptions
import me.rerere.rikkahub.service.companion.GitHubGrant
import me.rerere.rikkahub.service.companion.GitHubGrantStore
import me.rerere.rikkahub.service.companion.GitHubDeviceClient
import me.rerere.rikkahub.service.companion.GitHubDeviceCode
import me.rerere.rikkahub.service.companion.GitHubDeviceException
import me.rerere.rikkahub.service.companion.GitHubDeviceFailure
import me.rerere.rikkahub.service.companion.validGitHubAppClientId
import me.rerere.rikkahub.R
import me.rerere.rikkahub.service.companion.GitHubAuthorizationVerifier
import me.rerere.rikkahub.service.companion.GitHubAuthMode
import me.rerere.rikkahub.service.companion.GitHubProjectApp
import me.rerere.rikkahub.service.companion.GitHubVerificationResult
import me.rerere.rikkahub.service.companion.initialGitHubAuthMode
import me.rerere.rikkahub.service.companion.validGitHubInstallationUrl
import me.rerere.rikkahub.service.companion.parseRepositories
import me.rerere.rikkahub.service.companion.gitHubModelRoute
import me.rerere.rikkahub.ui.components.ui.CardGroup

@Composable
internal fun CompanionGitHubSettings(settings: Settings, options: CompanionOptions) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var connected by remember { mutableStateOf<GitHubGrant?>(null) }
    var editing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    LaunchedEffect(context) { connected = withContext(Dispatchers.IO) { GitHubGrantStore.get(context) } }
    val toolModels = settings.providers.filter { it.enabled }.flatMap { provider ->
        provider.models.filter { ModelAbility.TOOL in it.abilities }.map { it.id.toString() to "${provider.name} · ${it.displayName.ifBlank { it.modelId }}" }
    }.toMap()
    val planner = options.planner?.takeIf { it in toolModels }
    val writer = options.writer?.takeIf { it in toolModels }
    fun route(id: String?): String? = settings.providers.flatMap { it.models }.firstOrNull { it.id.toString() == id }
        ?.let { model -> model.findProvider(settings.providers)?.takeIf { it.enabled }?.let { gitHubModelRoute(model, it) } }
    val plannerRoute = route(planner)
    val writerRoute = route(writer)
    val valid = connected?.let { it.planner == planner && it.writer == writer && it.plannerRoute == plannerRoute &&
        it.writerRoute == writerRoute && settings.assistants.any { a -> a.id.toString() == it.assistant } } == true
    CardGroup(title = { Text("插件 · GitHub") }) {
        item(onClick = { if (!pending) editing = true }, supportingContent = {
            Text(when {
                connected == null -> "未连接 · 仅限主动陪伴，只读"
                !valid -> "授权已失效 · 模型或助手已变更，请重新授权"
                else -> "已保存 · ${if (connected?.browserAuthorized == true) "浏览器授权" else "Token"} · ${connected?.repositories?.size} 个授权仓库"
            })
        }) { Text(if (connected == null) "连接 GitHub" else "管理 GitHub 授权") }
        if (connected != null) item(onClick = {
            if (!pending) scope.launch {
                pending = true
                try {
                    withContext(Dispatchers.IO) { GitHubGrantStore.disconnect(context) }
                    connected = null
                    status = "已删除本地授权；如需彻底撤销，请在 GitHub 账户设置中解除对应 App 或令牌。"
                } catch (e: CancellationException) { throw e } catch (_: Exception) { status = "无法删除本地凭据，请重试" }
                finally { pending = false }
            }
        }) { Text("解除连接", color = MaterialTheme.colorScheme.error) }
        if (status.isNotBlank()) formItem { Text(status) }
    }
    if (editing) {
        var token by remember { mutableStateOf("") }
        val projectApp = GitHubProjectApp.fromResources(
            stringResource(R.string.xuyan_github_app_client_id),
            stringResource(R.string.xuyan_github_app_installation_url),
        )
        var mode by remember { mutableStateOf(initialGitHubAuthMode(projectApp, connected)) }
        var advanced by remember { mutableStateOf(mode == GitHubAuthMode.CUSTOM_BROWSER) }
        var customClientId by remember { mutableStateOf(connected?.oauthClientId?.takeIf { it != projectApp?.clientId }.orEmpty()) }
        var customInstallationUrl by remember { mutableStateOf("") }
        val browserMode = mode != GitHubAuthMode.TOKEN
        val clientId = when (mode) {
            GitHubAuthMode.PROJECT_BROWSER -> projectApp?.clientId.orEmpty()
            GitHubAuthMode.CUSTOM_BROWSER -> customClientId.trim()
            GitHubAuthMode.TOKEN -> ""
        }
        val installationUrl = when (mode) {
            GitHubAuthMode.PROJECT_BROWSER -> projectApp?.installationUrl
            GitHubAuthMode.CUSTOM_BROWSER -> customInstallationUrl.trim().takeIf(::validGitHubInstallationUrl)
            GitHubAuthMode.TOKEN -> null
        }
        var deviceCode by remember { mutableStateOf<GitHubDeviceCode?>(null) }
        var authJob by remember { mutableStateOf<Job?>(null) }
        val uri = LocalUriHandler.current
        val clipboard = LocalClipboardManager.current
        var repositories by remember { mutableStateOf(connected?.repositories?.sorted()?.joinToString("\n").orEmpty()) }
        var assistant by remember { mutableStateOf(connected?.assistant.orEmpty()) }
        var showAssistants by remember { mutableStateOf(false) }
        val repoList = parseRepositories(repositories)
        val chosen = settings.assistants.firstOrNull { it.id.toString() == assistant }
        val reuse = connected != null && browserMode == connected?.browserAuthorized &&
            (!browserMode || clientId.trim() == connected?.oauthClientId)
        val canConnect = if (browserMode) {
            validGitHubAppClientId(clientId) && (mode != GitHubAuthMode.CUSTOM_BROWSER ||
                customInstallationUrl.isBlank() || installationUrl != null)
        } else token.isNotBlank() || reuse
        val validSelection = repoList != null && chosen != null && planner != null && writer != null &&
            plannerRoute != null && writerRoute != null

        fun cancelAuthorization() {
            authJob?.cancel()
            deviceCode = null
            editing = false
            status = "已取消，原授权未变更。"
        }

        fun connect(reuseBrowser: Boolean = false) {
            val repos = checkNotNull(repoList)
            val assistantId = assistant
            val plannerId = checkNotNull(planner)
            val writerId = checkNotNull(writer)
            val plannerHash = checkNotNull(plannerRoute)
            val writerHash = checkNotNull(writerRoute)
            val selectedToken = token.trim()
            val appId = clientId
            val projectMode = mode == GitHubAuthMode.PROJECT_BROWSER
            val previous = connected
            pending = true
            status = if (browserMode && !reuseBrowser) "正在向 GitHub 申请验证码…" else "正在验证授权…"
            authJob = scope.launch {
                try {
                    val source = if (browserMode && !reuseBrowser) {
                        val api = GitHubDeviceClient()
                        val code = api.start(appId)
                        deviceCode = code
                        status = "请复制验证码并打开 GitHub，完成授权后自动继续。"
                        val credential = api.await(appId, code)
                        deviceCode = null
                        GitHubGrant(credential.accessToken, repos, assistantId, plannerId, writerId, plannerHash, writerHash)
                            .withOAuth(appId, credential)
                    } else if (selectedToken.isNotEmpty() && !browserMode) {
                        GitHubGrant(selectedToken, repos, assistantId, plannerId, writerId, plannerHash, writerHash)
                    } else {
                        val saved = checkNotNull(previous)
                        val active = withContext(Dispatchers.IO) { GitHubGrantStore.usable(context, saved.id) }
                            ?: error("Credential expired")
                        // Editing the grant invalidates any in-flight run holding its old ID.
                        active.copy(repositories = repos, assistant = assistantId, planner = plannerId,
                            writer = writerId, plannerRoute = plannerHash, writerRoute = writerHash,
                            id = kotlin.uuid.Uuid.random().toString())
                    }
                    status = "正在验证 GitHub 账号及所有目标仓库…"
                    val result = withContext(Dispatchers.IO) {
                        val expectedSlug = installationUrl?.substringAfter("/apps/")?.substringBefore('/')
                        val validation = GitHubAuthorizationVerifier().verify(source, expectedSlug)
                        currentCoroutineContext().ensureActive()
                        if (validation == GitHubVerificationResult.OK) GitHubGrantStore.save(context, source)
                        validation
                    }
                    if (result == GitHubVerificationResult.OK) {
                        connected = source
                        status = "GitHub 账号和全部目标仓库读取授权已验证"
                        token = ""
                        editing = false
                    } else status = when (result) {
                        GitHubVerificationResult.ACCOUNT -> "账号验证失败，请检查登录凭据和网络。原授权未变更。"
                        GitHubVerificationResult.INSTALLATION -> "GitHub App 未安装到所有目标仓库，或读取权限不足。请返回安装入口，选择目标仓库并授权 Metadata、Contents、Issues 读取后重试。原授权未变更。"
                        GitHubVerificationResult.REPOSITORY -> "至少一个目标仓库无法验证，请检查仓库名称、授权和网络。原授权未变更。"
                        GitHubVerificationResult.OK -> error("Unexpected verification result")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GitHubDeviceException) {
                    status = when (e.reason) {
                        GitHubDeviceFailure.BAD_CLIENT -> if (projectMode)
                            "续演项目的 GitHub App 配置暂不可用。请联系项目维护者或改用手动 Token，无须自行注册 App。"
                        else "自有 GitHub App 的 Client ID 无效，请检查配置。"
                        GitHubDeviceFailure.DISABLED -> if (projectMode)
                            "续演 GitHub App 暂未启用设备授权。请联系项目维护者或改用手动 Token。"
                        else "自有 GitHub App 未开启 Device Flow，请由 App 管理员启用。"
                        GitHubDeviceFailure.NETWORK -> "浏览器授权请求失败，请检查与 GitHub 的网络连接后重试。"
                        GitHubDeviceFailure.DENIED -> "已拒绝 GitHub 授权，原授权未变更。"
                        GitHubDeviceFailure.EXPIRED -> "验证码或登录凭据已过期，请重新授权。"
                        GitHubDeviceFailure.UNSUPPORTED_CREDENTIAL -> "请使用 GitHub App（不是传统 OAuth App），仅限细粒度用户授权。"
                        GitHubDeviceFailure.INVALID_RESPONSE -> "GitHub 授权返回无效，请重新尝试。"
                    }
                } catch (_: Exception) {
                    status = "验证或本地保存失败，请重新授权，未启用新连接。"
                } finally {
                    deviceCode = null
                    pending = false
                }
            }
        }

        AlertDialog(
            onDismissRequest = { if (!pending) editing = false },
            title = { Text("GitHub 只读授权") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (projectApp != null) {
                        TextButton(onClick = { mode = GitHubAuthMode.PROJECT_BROWSER }, enabled = !pending) {
                            Text(if (mode == GitHubAuthMode.PROJECT_BROWSER) "● 使用 GitHub 浏览器授权（推荐）" else "○ 使用 GitHub 浏览器授权")
                        }
                    } else {
                        Text("本版本暂未配置续演项目的 GitHub App，普通用户目前可用手动 Token；无需注册开发者 App。", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { mode = GitHubAuthMode.TOKEN }, enabled = !pending) {
                        Text(if (!browserMode) "● 手动 Token" else "○ 手动 Token")
                    }
                    TextButton(onClick = {
                        advanced = !advanced
                        if (!advanced && mode == GitHubAuthMode.CUSTOM_BROWSER) {
                            mode = if (projectApp != null) GitHubAuthMode.PROJECT_BROWSER else GitHubAuthMode.TOKEN
                        }
                    }, enabled = !pending) { Text(if (advanced) "收起高级配置" else "高级配置（已有自有 GitHub App）") }
                    if (advanced) TextButton(onClick = { mode = GitHubAuthMode.CUSTOM_BROWSER }, enabled = !pending) {
                        Text(if (mode == GitHubAuthMode.CUSTOM_BROWSER) "● 自有 GitHub App 设备授权" else "○ 自有 GitHub App 设备授权")
                    }
                    if (browserMode) {
                        Text("仅在 GitHub 官方网页登录与授权；续演不收集账户密码或 Client Secret。", style = MaterialTheme.typography.bodySmall)
                        if (mode == GitHubAuthMode.CUSTOM_BROWSER) {
                            Text("高级功能仅供已经拥有、安装并启用 Device Flow 的 GitHub App 的管理员。普通用户不需要此设置。", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(customClientId, { customClientId = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("自有 App Client ID") }, singleLine = true, enabled = !pending)
                            OutlinedTextField(customInstallationUrl, { customInstallationUrl = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("官方安装链接（选填，已安装可留空）") }, singleLine = true, enabled = !pending,
                                isError = customInstallationUrl.isNotBlank() && installationUrl == null)
                        }
                        Text("1. 在下方填写目标仓库。安装 App 时选择 Only select repositories，仅勾选这些仓库。安装权限应为 Metadata、Contents、Issues 只读。已安装并选好仓库可跳过。", style = MaterialTheme.typography.bodySmall)
                        if (installationUrl != null) TextButton(enabled = !pending && repoList != null, onClick = {
                            runCatching { uri.openUri(installationUrl) }
                                .onFailure { status = "无法打开 GitHub 官方安装入口，请重试。" }
                        }) { Text(if (mode == GitHubAuthMode.PROJECT_BROWSER) "打开续演 GitHub App 安装入口" else "打开自有 GitHub App 安装入口") }
                        Text("2. 返回本页，点击开始浏览器授权。申请成功后会显示一次性验证码，再打开 GitHub 设备授权页输入验证码。", style = MaterialTheme.typography.bodySmall)
                        deviceCode?.let { code ->
                            Text("验证码：${code.userCode}", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(code.userCode))
                                status = "已复制验证码，请只在 GitHub 官方设备授权页输入。"
                            }) { Text("复制验证码") }
                            TextButton(onClick = {
                                runCatching {
                                    clipboard.setText(AnnotatedString(code.userCode))
                                    uri.openUri(GitHubDeviceCode.VERIFICATION_URL)
                                }.onFailure { status = "无法打开浏览器，请访问 https://github.com/login/device 并输入上方验证码。" }
                            }) { Text("复制验证码并打开 GitHub 设备授权页") }
                            Text("授权后回到本页，自动获取凭据。请只在 GitHub 官方页面输入此次验证码。", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text("建议使用细粒度访问令牌，仅授权指定仓库 Metadata、Contents、Issues 读取权限。插件不会写入仓库。", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(token, { token = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (!reuse) "GitHub Token" else "新 Token（留空保留原值）") },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !pending)
                    }
                    OutlinedTextField(repositories, { repositories = it }, modifier = Modifier.fillMaxWidth(),
                        label = { Text("授权仓库 owner/repo（每行一个）") }, minLines = 2, maxLines = 4, enabled = !pending)
                    TextButton(onClick = { showAssistants = true }, enabled = !pending) {
                        Text(chosen?.name?.ifBlank { "默认助手" } ?: "选择一个允许使用插件的助手")
                    }
                    Text(if (planner == null || writer == null) "请先在主动陪伴设置中明确指定支持工具调用的判断和表达模型。" else
                        "判断：${toolModels[planner]}\n表达：${toolModels[writer]}", style = MaterialTheme.typography.bodySmall)
                    Text("授权后，后台 Agent 可读取以上仓库，并将部分内容发送给这两个模型提供商处理。令牌仅保存在本设备加密存储，不会发送给模型。RP/IF 故事始终不使用此插件。", style = MaterialTheme.typography.bodySmall)
                    if (browserMode && reuse && validSelection && !pending) TextButton(onClick = { connect(reuseBrowser = true) }) { Text("保留当前浏览器授权并验证") }
                    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(enabled = !pending && validSelection && canConnect, onClick = { connect() }) {
                    Text(if (browserMode) "开始浏览器授权" else "验证并授权")
                }
            },
            dismissButton = {
                TextButton(onClick = { if (pending) cancelAuthorization() else editing = false },
                    enabled = true) { Text("取消") }
            },
        )
        if (showAssistants) AlertDialog(
            onDismissRequest = { showAssistants = false }, title = { Text("授权助手") },
            text = { androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(settings.assistants.size) { index ->
                    val a = settings.assistants[index]
                    TextButton(onClick = { assistant = a.id.toString(); showAssistants = false }) { Text(a.name.ifBlank { "默认助手" }) }
                }
            } }, confirmButton = { TextButton(onClick = { showAssistants = false }) { Text("关闭") } },
        )
    }
}
