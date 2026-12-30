package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.UpdateInfo
import me.rerere.rikkahub.utils.UpdateDownload
import me.rerere.rikkahub.utils.UpdateRoute
import me.rerere.rikkahub.utils.VerifiedUpdateFile
import me.rerere.rikkahub.utils.updateFailureMessage
import me.rerere.rikkahub.utils.XUYAN_PUBLIC_REPOSITORY
import me.rerere.rikkahub.utils.normalizePublicUpdateRepository
import me.rerere.rikkahub.utils.openUrl
import org.koin.compose.koinInject

@Composable
fun UpdateCard(vm: ChatVM) {
    val state by vm.updateState.collectAsStateWithLifecycle()
    val info = (state as? UiState.Success<UpdateInfo?>)?.data ?: return
    val config by vm.updateChecker.preferences.collectAsStateWithLifecycle()
    if (!config.authorized || !config.automatic || info.sourceRepository != config.repository ||
        (info.metadataRoute == UpdateRoute.MIRROR && !config.usePublicMirror)) return
    var showDetail by remember(info.tag, config.revision) { mutableStateOf(false) }
    var dismissed by remember(info.tag, config.repository) { mutableStateOf(false) }
    if (!dismissed) {
        Card(onClick = { showDetail = true }) {
            Column(Modifier.fillMaxWidth().padding(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("续演 ${info.version}（${info.versionCode}）${if (info.prerelease) "开发测试版" else "正式版"}可更新",
                        modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { dismissed = true }) { Text("稍后") }
                }
                if (info.prerelease) Text("测试版可能存在问题，追求稳定的用户可先不更新。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                Text("检查来源：${info.metadataRoute.label}", style = MaterialTheme.typography.bodySmall)
                info.metadataNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary) }
                Text(info.changelog.ifBlank { "查看更新内容" }, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (showDetail) UpdateDetails(vm.updateChecker, info) { showDetail = false }
}

/** About → app update: credentials are independent of Agent GitHub plugin grants. */
@Composable
fun UpdateSettingsSection(checker: UpdateChecker = koinInject()) {
    if (!checker.supported) return
    val context = LocalContext.current
    val config by checker.preferences.collectAsStateWithLifecycle()
    val state by checker.updateState.collectAsStateWithLifecycle()
    var editToken by remember { mutableStateOf(false) }
    var editPublic by remember { mutableStateOf(false) }
    var publicSource by remember { mutableStateOf(XUYAN_PUBLIC_REPOSITORY) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var details by remember(config.revision) { mutableStateOf<UpdateInfo?>(null) }
    Card {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("续演应用更新", style = MaterialTheme.typography.titleMedium)
            Text(if (config.authorized) "更新源：${config.repository}" else "当前未连接更新源", style = MaterialTheme.typography.bodySmall)
            Text(when {
                config.publicRepository != null && config.authorized -> "公开 Release（匿名读取，无 Token；不代表已联网成功）"
                config.authorized -> "已保存私有更新专用 Token（不代表已联网成功）"
                else -> "未启用；可选择公开更新源，无需 Token 检查更新。"
            })
            if (!config.authorized || config.publicRepository != XUYAN_PUBLIC_REPOSITORY) {
                TextButton(onClick = {
                    runCatching { checker.useOfficialPublicSource() }
                        .onSuccess { error = null }
                        .onFailure { error = "无法保存官方公开更新源。" }
                }) { Text("使用官方公开源并检查更新") }
            } else {
                Text("已使用官方公开源。若曾保存私有 Token，点「断开」可清除。")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { publicSource = config.publicRepository ?: XUYAN_PUBLIC_REPOSITORY; error = null; editPublic = true }) {
                    Text("自定义公开源")
                }
                TextButton(onClick = { token = ""; error = null; editToken = true }) {
                    Text("私有 Token")
                }
                if (config.authorized) TextButton(onClick = {
                    runCatching { checker.disconnect() }.onFailure { error = "清除授权失败" }
                    details = null
                }) { Text("断开") }
            }
            TextButton(onClick = { context.openUrl(if (config.authorized || config.publicRepository != null) config.releasePage else "https://github.com/$XUYAN_PUBLIC_REPOSITORY/releases") }) { Text("Release 页面") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("自动检查并推荐更新", Modifier.weight(1f))
                Switch(config.automatic, checker::setAutomatic, enabled = config.authorized)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("包括开发测试版", Modifier.weight(1f))
                Switch(config.includePrerelease, checker::setPreview)
            }
            Text("只想接收正式稳定版，可关闭「包括开发测试版」。", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("官方公开源直连失败时使用镜像", Modifier.weight(1f))
                Switch(config.usePublicMirror, checker::setPublicMirror,
                    enabled = config.authorized && config.publicRepository == XUYAN_PUBLIC_REPOSITORY)
            }
            Text("仅官方公开仓库可尝试 gh-proxy.org（第三方镜像）；镜像可能未及时同步，不接收 Token 或自定义仓库。关闭后只使用 GitHub 直连。",
                style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = config.authorized && state != UiState.Loading, onClick = checker::refresh) { Text("立即检查") }
            when (val current = state) {
                UiState.Idle -> Unit
                UiState.Loading -> Text("正在检查…")
                is UiState.Error -> Text(updateFailureMessage(current.error,
                    if (config.publicRepository != null) "检查失败，请确认仓库已公开且地址正确。"
                    else "检查失败。请检查网络及 Token 的仓库读取权限。"), color = MaterialTheme.colorScheme.error)
                is UiState.Success -> {
                    val info = current.data
                    if (info == null) Text("GitHub 直连：没有符合所选频道和设备架构的更高版本。")
                    else if (info.sourceRepository == config.repository &&
                        (info.metadataRoute != UpdateRoute.MIRROR || config.usePublicMirror)) {
                        Text("检查来源：${info.metadataRoute.label}", style = MaterialTheme.typography.bodySmall)
                        info.metadataNotice?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
                        TextButton(onClick = { details = info }) {
                            Text("可更新：${info.version} (${info.versionCode})${if (info.prerelease) " · 开发测试版" else " · 正式版"}")
                        }
                    }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (editPublic) AlertDialog(
        onDismissRequest = { editPublic = false },
        title = { Text("公开 Release 更新源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("请仅填写你信任的续演 GitHub 公开仓库。支持 owner/repo 或仓库／Releases HTTPS 链接；切换后清除私有更新 Token。仍会校验 APK 的摘要、包名、版本与原签名。")
                OutlinedTextField(publicSource, { publicSource = it.take(200) }, label = { Text("GitHub 仓库") }, singleLine = true)
                if (normalizePublicUpdateRepository(publicSource) == null) Text("请输入有效的 GitHub 仓库名或链接", color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = normalizePublicUpdateRepository(publicSource) != null, onClick = {
                runCatching { checker.usePublicSource(publicSource) }.onSuccess {
                    editPublic = false; error = null
                }.onFailure { error = "无法保存公开更新源。" }
            }) { Text("启用并检查") }
        },
        dismissButton = { TextButton(onClick = { editPublic = false }) { Text("取消") } },
    )
    if (editToken) AlertDialog(
        onDismissRequest = { token = ""; editToken = false },
        title = { Text("更新专用授权") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("创建一个只允许读取 a01284614505-web/xuyan 的细粒度 Token（Contents: Read-only）。仅保存在本机，不进入备份或助手工具。")
                TextButton(onClick = { context.openUrl("https://github.com/settings/personal-access-tokens/new") }) { Text("创建 Token（浏览器）") }
                OutlinedTextField(token, { token = it.take(1024) }, label = { Text("GitHub Token") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = token.isNotBlank(), onClick = {
                runCatching { checker.authorize(token) }.onSuccess {
                    token = ""; editToken = false; error = null
                }.onFailure { error = "保存失败，请核对 Token 格式与设备安全存储。" }
            }) { Text("保存并检查") }
        },
        dismissButton = { TextButton(onClick = { token = ""; editToken = false }) { Text("取消") } },
    )
    details?.let { info -> UpdateDetails(checker, info) { details = null } }
}

@Composable
private fun UpdateDetails(checker: UpdateChecker, info: UpdateInfo, dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val config by checker.preferences.collectAsStateWithLifecycle()
    var busy by remember(info.tag, config.revision) { mutableStateOf(false) }
    var verified by remember(info.tag, config.revision) { mutableStateOf<Pair<VerifiedUpdateFile, UpdateDownload>?>(null) }
    var downloadJob by remember(info.tag, config.revision) { mutableStateOf<Job?>(null) }
    var status by remember(info.tag, config.revision) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("续演 ${info.version}（${info.versionCode}）") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (info.prerelease) "开发测试版 · 非正式稳定版" else "正式版")
                if (info.prerelease) Text("可能存在未发现的问题。追求稳定的用户可先不更新；建议先备份再安装。", color = MaterialTheme.colorScheme.tertiary)
                Text("检查来源：${info.metadataRoute.label}", style = MaterialTheme.typography.bodySmall)
                info.metadataNotice?.let { Text(it, color = MaterialTheme.colorScheme.tertiary) }
                // Treat release notes as plain text, not remote images or executable markup.
                Text(info.changelog.ifBlank { "暂无更新说明" })
                info.downloads.forEach { download ->
                    TextButton(enabled = config.authorized && config.repository == info.sourceRepository && !busy, onClick = {
                        downloadJob = scope.launch {
                            busy = true
                            verified = null
                            status = "正在下载并检查 SHA-256、架构、包名、版本及签名…"
                            try {
                                val result = checker.downloadVerified(info, download)
                                verified = result to download
                                status = "下载来源：${result.route.label}。${result.notice.orEmpty()}校验通过。建议备份聊天记录后再打开系统安装器。"
                            } catch (e: CancellationException) {
                                status = "下载已取消。"
                                throw e
                            } catch (e: Exception) {
                                status = updateFailureMessage(e, "下载或校验失败，未提供安装包。请重新检查网络、版本及签名。")
                            } finally { busy = false; downloadJob = null }
                        }
                    }) { Text("${download.name} · ${download.bytes / 1024} KiB") }
                }
                if (downloadJob != null) TextButton(onClick = { downloadJob?.cancel() }) { Text("取消下载") }
                if (status.isNotBlank()) Text(status)
            }
        },
        confirmButton = {
            TextButton(enabled = verified != null && config.authorized && config.repository == info.sourceRepository && !busy, onClick = {
                val current = verified ?: return@TextButton
                scope.launch {
                    busy = true
                    try { checker.openVerifiedInstaller(context, current.first.file, info, current.second) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        status = "无法打开安装器或安装包二次校验未通过。请检查安装未知应用权限，必要时重新下载。"
                    } finally { busy = false }
                }
            }) { Text("打开安装器") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = dismiss) { Text(if (info.prerelease) "暂不更新" else "关闭") } },
    )
}
