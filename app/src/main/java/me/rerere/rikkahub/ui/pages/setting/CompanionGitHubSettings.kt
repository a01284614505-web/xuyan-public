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
import me.rerere.rikkahub.service.companion.GitHubRepositoryDiscovery
import me.rerere.rikkahub.service.companion.MAX_GITHUB_GRANT_REPOSITORIES
import me.rerere.rikkahub.service.companion.selectDiscoveredRepositories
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
        var browserDraft by remember { mutableStateOf<GitHubGrant?>(null) }
        var reusedDraftId by remember { mutableStateOf<String?>(null) }
        var discovery by remember { mutableStateOf<GitHubRepositoryDiscovery?>(null) }
        var pickedRepositories by remember { mutableStateOf<Set<String>>(emptySet()) }
        var repositoryQuery by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        val allowedRepositories = discovery?.repositories.orEmpty()
        val repoList = if (browserMode) pickedRepositories.takeIf { browserDraft != null &&
            it.isNotEmpty() && it.size <= MAX_GITHUB_GRANT_REPOSITORIES && allowedRepositories.containsAll(it) }
            else parseRepositories(repositories)
        val chosen = settings.assistants.firstOrNull { it.id.toString() == assistant }
        val reuse = connected != null && browserMode == connected?.browserAuthorized &&
            (!browserMode || clientId.trim() == connected?.oauthClientId)
        val canStartBrowser = validGitHubAppClientId(clientId) && (mode != GitHubAuthMode.CUSTOM_BROWSER ||
            customInstallationUrl.isBlank() || installationUrl != null)
        val validSelection = repoList != null && chosen != null && planner != null && writer != null &&
            plannerRoute != null && writerRoute != null
        val canSave = validSelection && (if (browserMode) browserDraft?.oauthClientId == clientId && canStartBrowser
            else token.isNotBlank() || reuse)

        fun clearBrowserDraft() {
            browserDraft = null
            reusedDraftId = null
            discovery = null
            pickedRepositories = emptySet()
            repositoryQuery = ""
        }

        fun cancelAuthorization() {
            if (saving) return
            authJob?.cancel()
            deviceCode = null
            clearBrowserDraft()
            token = ""
            editing = false
            status = "已取消，原授权未变更。"
        }

        fun deviceFailure(e: GitHubDeviceException, projectMode: Boolean) = when (e.reason) {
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

        fun expectedSlug() = installationUrl?.substringAfter("/apps/")?.substringBefore('/')

        fun fetchRepositories(reuseBrowser: Boolean = false, refreshList: Boolean = false) {
            if (pending || !browserMode || !canStartBrowser) return
            val appId = clientId
            val slug = expectedSlug()
            val projectMode = mode == GitHubAuthMode.PROJECT_BROWSER
            val previous = connected
            val draft = browserDraft
            val reuseId = reusedDraftId
            val previousPicked = pickedRepositories
            // In-memory credential only. No assistant/model selection required for browser login.
            if (!refreshList) clearBrowserDraft()
            pending = true
            status = if (!reuseBrowser && !refreshList) "正在向 GitHub 申请验证码…" else "正在读取已授权仓库…"
            authJob = scope.launch {
                try {
                    val source = when {
                        refreshList && reuseId != null -> withContext(Dispatchers.IO) { GitHubGrantStore.usable(context, reuseId) }
                            ?: error("Credential expired")
                        refreshList -> checkNotNull(draft)
                        reuseBrowser -> {
                            val saved = checkNotNull(previous)
                            require(saved.oauthClientId == appId)
                            withContext(Dispatchers.IO) { GitHubGrantStore.usable(context, saved.id) }
                                ?: error("Credential expired")
                        }
                        else -> {
                            val api = GitHubDeviceClient()
                            val code = api.start(appId)
                            deviceCode = code
                            status = "请复制验证码并打开 GitHub，完成授权后自动列出仓库。"
                            val credential = api.await(appId, code)
                            deviceCode = null
                            GitHubGrant(credential.accessToken, emptySet(), "", "", "", "", "")
                                .withOAuth(appId, credential)
                        }
                    }
                    status = "正在读取 GitHub App 与当前用户共同授权的仓库…"
                    val list = withContext(Dispatchers.IO) {
                        GitHubAuthorizationVerifier().discoverRepositories(source.token, slug)
                    }
                    currentCoroutineContext().ensureActive()
                    if (list.status == GitHubVerificationResult.OK) {
                        browserDraft = source
                        reusedDraftId = if (reuseBrowser) previous?.id else if (refreshList) reuseId else null
                        discovery = list
                        pickedRepositories = when {
                            refreshList -> previousPicked.intersect(list.repositories)
                            reuseBrowser -> previous?.repositories.orEmpty().intersect(list.repositories)
                            else -> emptySet()
                        }
                        status = when {
                            list.repositories.isEmpty() -> "未找到可读取仓库。请通过安装入口授权至少一个只读仓库，再刷新列表。"
                            !list.complete -> "已取得部分授权仓库（达到查询上限），可在已列出的仓库中选择。"
                            else -> "登录成功，请选择允许插件读取的仓库。未保存任何新授权。"
                        }
                    } else {
                        // Do not save or replace the old grant. Keep the draft for an installation retry.
                        browserDraft = source
                        reusedDraftId = if (reuseBrowser) previous?.id else if (refreshList) reuseId else null
                        discovery = null
                        pickedRepositories = emptySet()
                        status = if (list.status == GitHubVerificationResult.ACCOUNT)
                            "账号验证失败，请重新登录。原授权未变更。"
                            else "无法读取 App 的已授权仓库，请检查安装与网络后刷新。原授权未变更。"
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GitHubDeviceException) {
                    status = deviceFailure(e, projectMode)
                } catch (_: Exception) {
                    status = "登录或读取仓库失败，请重试，原授权未变更。"
                } finally {
                    deviceCode = null
                    pending = false
                }
            }
        }

        fun saveGrant() {
            if (pending || !canSave) return
            val repos = checkNotNull(repoList)
            val assistantId = assistant
            val plannerId = checkNotNull(planner)
            val writerId = checkNotNull(writer)
            val plannerHash = checkNotNull(plannerRoute)
            val writerHash = checkNotNull(writerRoute)
            val selectedToken = token.trim()
            val previous = connected
            val draft = browserDraft
            val reuseId = if (browserMode) reusedDraftId else if (selectedToken.isEmpty()) previous?.id else null
            val slug = expectedSlug()
            pending = true
            status = "正在验证 GitHub 账号及所有目标仓库…"
            authJob = scope.launch {
                try {
                    val source = when {
                        browserMode -> {
                            val active = if (reuseId != null) withContext(Dispatchers.IO) {
                                GitHubGrantStore.usable(context, reuseId)
                            } ?: error("Credential expired") else checkNotNull(draft)
                            active.copy(repositories = repos, assistant = assistantId,
                                planner = plannerId, writer = writerId, plannerRoute = plannerHash,
                                writerRoute = writerHash, id = kotlin.uuid.Uuid.random().toString())
                        }
                        selectedToken.isNotEmpty() -> GitHubGrant(selectedToken, repos, assistantId,
                            plannerId, writerId, plannerHash, writerHash)
                        else -> {
                            val saved = checkNotNull(previous)
                            val active = withContext(Dispatchers.IO) { GitHubGrantStore.usable(context, saved.id) }
                                ?: error("Credential expired")
                            active.copy(repositories = repos, assistant = assistantId, planner = plannerId,
                                writer = writerId, plannerRoute = plannerHash, writerRoute = writerHash,
                                id = kotlin.uuid.Uuid.random().toString())
                        }
                    }
                    val result = withContext(Dispatchers.IO) {
                        GitHubAuthorizationVerifier().verify(source, slug)
                    }
                    currentCoroutineContext().ensureActive()
                    if (result == GitHubVerificationResult.OK) {
                        // Once committing, do not offer a cancel button implying the old grant will survive.
                        saving = true
                        connected = withContext(Dispatchers.IO) {
                            if (reuseId == null) GitHubGrantStore.save(context, source)
                            else check(GitHubGrantStore.saveReusing(context, reuseId, source)) { "Grant changed" }
                            // When refresh happened after verification, show the committed binding, not the stale draft.
                            checkNotNull(GitHubGrantStore.get(context))
                        }
                        status = "GitHub 账号和全部目标仓库读取授权已验证"
                        token = ""
                        clearBrowserDraft()
                        editing = false
                    } else status = when (result) {
                        GitHubVerificationResult.ACCOUNT -> "账号验证失败，请检查登录凭据和网络。原授权未变更。"
                        GitHubVerificationResult.INSTALLATION -> "GitHub App 未安装到所有目标仓库，或读取权限不足，请刷新仓库列表。原授权未变更。"
                        GitHubVerificationResult.REPOSITORY -> "至少一个目标仓库无法验证，请检查授权和网络。原授权未变更。"
                        GitHubVerificationResult.OK -> error("Unexpected verification result")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = "验证或本地保存失败，请重新授权，未启用新连接。"
                } finally {
                    saving = false
                    pending = false
                }
            }
        }

        AlertDialog(
            onDismissRequest = { if (!pending) cancelAuthorization() },
            title = { Text("GitHub 只读授权") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (projectApp != null) {
                        TextButton(onClick = { if (mode != GitHubAuthMode.PROJECT_BROWSER) { clearBrowserDraft(); mode = GitHubAuthMode.PROJECT_BROWSER } }, enabled = !pending) {
                            Text(if (mode == GitHubAuthMode.PROJECT_BROWSER) "● 使用 GitHub 浏览器授权（推荐）" else "○ 使用 GitHub 浏览器授权")
                        }
                    } else {
                        Text("本版本暂未配置续演项目的 GitHub App，普通用户目前可用手动 Token；无需注册开发者 App。", style = MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick = { if (mode != GitHubAuthMode.TOKEN) { clearBrowserDraft(); mode = GitHubAuthMode.TOKEN } }, enabled = !pending) {
                        Text(if (!browserMode) "● 手动 Token" else "○ 手动 Token")
                    }
                    TextButton(onClick = {
                        advanced = !advanced
                        if (!advanced && mode == GitHubAuthMode.CUSTOM_BROWSER) {
                            clearBrowserDraft()
                            mode = if (projectApp != null) GitHubAuthMode.PROJECT_BROWSER else GitHubAuthMode.TOKEN
                        }
                    }, enabled = !pending) { Text(if (advanced) "收起高级配置" else "高级配置（已有自有 GitHub App）") }
                    if (advanced) TextButton(onClick = { if (mode != GitHubAuthMode.CUSTOM_BROWSER) { clearBrowserDraft(); mode = GitHubAuthMode.CUSTOM_BROWSER } }, enabled = !pending) {
                        Text(if (mode == GitHubAuthMode.CUSTOM_BROWSER) "● 自有 GitHub App 设备授权" else "○ 自有 GitHub App 设备授权")
                    }
                    if (browserMode) {
                        Text("仅在 GitHub 官方网页登录与授权；续演不收集账户密码或 Client Secret。", style = MaterialTheme.typography.bodySmall)
                        if (mode == GitHubAuthMode.CUSTOM_BROWSER) {
                            Text("高级功能仅供已经拥有、安装并启用 Device Flow 的 GitHub App 的管理员。普通用户不需要此设置。", style = MaterialTheme.typography.bodySmall)
                            OutlinedTextField(customClientId, { clearBrowserDraft(); customClientId = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("自有 App Client ID") }, singleLine = true, enabled = !pending)
                            OutlinedTextField(customInstallationUrl, { clearBrowserDraft(); customInstallationUrl = it }, modifier = Modifier.fillMaxWidth(),
                                label = { Text("官方安装链接（选填，已安装可留空）") }, singleLine = true, enabled = !pending,
                                isError = customInstallationUrl.isNotBlank() && installationUrl == null)
                        }
                        Text("1. 安装 App 时选择需要读取的仓库（Only select repositories），权限仅 Metadata、Contents、Issues 读取。已安装可跳过，也可先登录。", style = MaterialTheme.typography.bodySmall)
                        if (installationUrl != null) TextButton(enabled = !pending, onClick = {
                            runCatching { uri.openUri(installationUrl) }
                                .onFailure { status = "无法打开 GitHub 官方安装入口，请重试。" }
                        }) { Text(if (mode == GitHubAuthMode.PROJECT_BROWSER) "打开续演 GitHub App 安装入口" else "打开自有 GitHub App 安装入口") }
                        Text("2. 点击开始浏览器授权获取一次性验证码。在已登录 GitHub 的任意设备打开设备授权页并输入验证码即可，无需在本机浏览器登录。", style = MaterialTheme.typography.bodySmall)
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
                            Text("授权后自动列出当前账号可读取的 App 仓库。请只在 GitHub 官方页面输入验证码。", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        Text("建议使用细粒度访问令牌，仅授权指定仓库 Metadata、Contents、Issues 读取权限。插件不会写入仓库。", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(token, { token = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text(if (!reuse) "GitHub Token" else "新 Token（留空保留原值）") },
                            singleLine = true, visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !pending)
                    }
                    if (browserMode) {
                        if (browserDraft != null) {
                            Text("3. 选择仓库（已选 ${pickedRepositories.size}/$MAX_GITHUB_GRANT_REPOSITORIES）")
                            Text("仅列出当前 App 与账号共同拥有读取权限的仓库；不会自动纳入未来新仓库。", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { fetchRepositories(refreshList = true) }, enabled = !pending) { Text("刷新授权仓库列表") }
                            TextButton(onClick = { fetchRepositories() }, enabled = !pending && canStartBrowser) { Text("使用其他账号重新授权") }
                            if (allowedRepositories.isNotEmpty()) {
                                OutlinedTextField(repositoryQuery, { repositoryQuery = it }, modifier = Modifier.fillMaxWidth(),
                                    label = { Text("搜索仓库") }, singleLine = true, enabled = !pending)
                                if (allowedRepositories.size <= MAX_GITHUB_GRANT_REPOSITORIES && discovery?.complete == true)
                                    TextButton(onClick = {
                                        pickedRepositories = selectDiscoveredRepositories(pickedRepositories, allowedRepositories, true)
                                    }, enabled = !pending) { Text("全选当前授权仓库") }
                                else Text(if (allowedRepositories.size > MAX_GITHUB_GRANT_REPOSITORIES)
                                    "最多授权 $MAX_GITHUB_GRANT_REPOSITORIES 个仓库，请逐个选择。"
                                    else "当前列表不完整，请逐个选择。", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { pickedRepositories = selectDiscoveredRepositories(pickedRepositories, allowedRepositories, false) },
                                    enabled = !pending && pickedRepositories.isNotEmpty()) { Text("取消全选") }
                                val visible = allowedRepositories.sorted().filter { it.contains(repositoryQuery.trim(), ignoreCase = true) }
                                androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                                    items(visible.size) { index ->
                                        val repo = visible[index]
                                        val checked = repo in pickedRepositories
                                        TextButton(modifier = Modifier.fillMaxWidth(), enabled = !pending &&
                                            (checked || pickedRepositories.size < MAX_GITHUB_GRANT_REPOSITORIES), onClick = {
                                            pickedRepositories = if (checked) pickedRepositories - repo else pickedRepositories + repo
                                        }) { Text(if (checked) "✓ $repo" else "○ $repo") }
                                    }
                                }
                                if (visible.isEmpty()) Text("没有匹配的仓库。")
                            }
                        } else if (reuse && !pending && canStartBrowser) {
                            TextButton(onClick = { fetchRepositories(reuseBrowser = true) }) { Text("保留当前登录并读取仓库") }
                        }
                    } else {
                        OutlinedTextField(repositories, { repositories = it }, modifier = Modifier.fillMaxWidth(),
                            label = { Text("授权仓库 owner/repo（每行一个）") }, minLines = 2, maxLines = 4, enabled = !pending)
                    }
                    TextButton(onClick = { showAssistants = true }, enabled = !pending) {
                        Text(chosen?.name?.ifBlank { "默认助手" } ?: "选择一个允许使用插件的助手")
                    }
                    Text(if (planner == null || writer == null) "请先在主动陪伴设置中明确指定支持工具调用的判断和表达模型。" else
                        "判断：${toolModels[planner]}\n表达：${toolModels[writer]}", style = MaterialTheme.typography.bodySmall)
                    Text("授权后，后台 Agent 可读取以上仓库，并将部分内容发送给这两个模型提供商处理。令牌仅保存在本设备加密存储，不会发送给模型。RP/IF 故事始终不使用此插件。", style = MaterialTheme.typography.bodySmall)
                    if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                val needsLogin = browserMode && browserDraft == null
                Button(enabled = !pending && (if (needsLogin) canStartBrowser else canSave),
                    onClick = { if (needsLogin) fetchRepositories() else saveGrant() }) {
                    Text(if (needsLogin) "开始浏览器授权" else "验证并保存授权")
                }
            },
            dismissButton = {
                TextButton(onClick = { cancelAuthorization() },
                    enabled = !saving) { Text("取消") }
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
