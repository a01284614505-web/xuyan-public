package me.rerere.rikkahub.ui.components.message

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import java.io.File
import java.util.UUID
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.repository.WorkspaceLink
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import org.koin.compose.koinInject

@Composable
internal fun workspaceHandler(chat: Uuid?, message: Uuid, id: String?): UriHandler = key(chat, message, id) {
    val service: ChatService = koinInject()
    val nav = LocalNavController.current
    val prompt = remember { mutableStateOf<OpenPrompt?>(null) }
    prompt.value?.let { request ->
        AlertDialog(
            onDismissRequest = { request.answer.complete(false) },
            title = { Text(if (request.remote) "SSH 文件" else "允许外部应用读取副本？") },
            text = { Text(request.target + if (request.remote) {
                "\n无法保证远端文件未被替换，已停止导出。可前往工作区查看。"
            } else {
                "\n所选应用可在 5 分钟内打开此只读副本，也可能自行保存内容。"
            }, modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = { request.answer.complete(true) }) {
                    Text(if (request.remote) "前往工作区" else "选择外部应用")
                }
            },
            dismissButton = { TextButton(onClick = { request.answer.complete(false) }) { Text("取消") } },
        )
    }
    val scope = rememberCoroutineScope()
    val fallback = LocalUriHandler.current
    val context = LocalContext.current
    val toast = LocalToaster.current
    val repo: WorkspaceRepository = koinInject()
    remember(scope, fallback, context, toast, repo, nav, service) {
        object : UriHandler {
            private var opening: Job? = null

            override fun openUri(uri: String) {
                if (':' in uri && uri.substringBefore(':').lowercase() in setOf("https", "http", "mailto", "tel")) {
                    fallback.openUri(uri)
                    return
                }
                if (id == null || chat == null) {
                    toast.show("请先绑定工作区", type = ToastType.Warning)
                    return
                }
                if (opening?.isActive == true) return
                opening = scope.launch {
                    var snapshot: ParcelFileDescriptor? = null
                    val progress = toast.showProgress("正在检查工作区文件")
                    try {
                        val workspace = requireNotNull(repo.getById(id))
                        val selected = requireNotNull(service.getConversation(chat)?.currentMessages?.firstOrNull { it.id == message })
                        suspend fun verify() {
                            val current = requireNotNull(service.getConversation(chat))
                            check(!current.isolatedStory && current.config?.workspaceId?.toString() == id)
                            check(current.currentMessages.any { it.id == message && it.parts == selected.parts })
                            check(repo.getById(id) == workspace)
                            currentCoroutineContext().ensureActive()
                        }
                        verify()
                        val path = WorkspaceLink.relative(uri, workspace.workspaceDir())
                        if (!workspace.isSsh()) {
                            withContext(Dispatchers.IO) {
                                val temp = File(context.cacheDir, "workspace-" + UUID.randomUUID())
                                val fd = Os.open(temp.path, OsConstants.O_RDWR or OsConstants.O_CREAT or
                                    OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
                                try {
                                    Os.remove(temp.path)
                                    val writer = ParcelFileDescriptor.dup(fd)
                                    ParcelFileDescriptor.AutoCloseOutputStream(writer).use { output ->
                                        repo.exportMessageFile(workspace, path, output)
                                        snapshot = ParcelFileDescriptor.open(
                                            File("/proc/self/fd/${writer.fd}"), ParcelFileDescriptor.MODE_READ_ONLY,
                                        )
                                    }
                                } finally {
                                    Os.close(fd)
                                }
                            }
                        }
                        verify()
                        progress.dismiss()
                        val request = OpenPrompt(workspace.name + "\n" + WorkspaceLink.path(uri), workspace.isSsh())
                        prompt.value = request
                        if (kotlinx.coroutines.withTimeoutOrNull(120_000L) { request.answer.await() } != true) return@launch
                        prompt.value = null
                        verify()
                        if (workspace.isSsh()) {
                            nav.navigate(Screen.WorkspaceDetail(id))
                        } else {
                            WorkspaceViewer.open(context, path.substringAfterLast('/'), checkNotNull(snapshot)) {
                                verify()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        toast.show("无法打开，请检查工作区路径、读取权限和文件大小（最多 32 MB）", type = ToastType.Warning)
                    } finally {
                        prompt.value = null
                        snapshot?.close()
                        progress.dismiss()
                    }
                }
            }
        }
    }
}

private class OpenPrompt(val target: String, val remote: Boolean) {
    val answer = CompletableDeferred<Boolean>()
}
