package me.rerere.rikkahub.ui.pages.chat.live

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** Deliberately isolated: no chat history, provider key, or existing ASR/TTS is sent. */
@Composable
internal fun GptLiveCallDialog(blockedByOtherAudio: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { LiveCallController(context, scope) }
    val state by controller.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var endpoint by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }
    var pendingPermission by remember { mutableStateOf(false) }

    LaunchedEffect(blockedByOtherAudio) {
        if (blockedByOtherAudio && state.busy) controller.hangup()
    }
    if (state.busy) {
        val view = LocalView.current
        DisposableEffect(view) {
            val previous = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = previous }
        }
    }
    fun connect() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || blockedByOtherAudio) {
            formError = "请先结束已有聊天生成、语音识别或朗读。"
            return
        }
        try {
            controller.start(endpoint, token)
            // The controller holds the short-lived credential only for this connection.
            token = ""
            formError = null
        } catch (e: Exception) {
            formError = if (e is IllegalArgumentException) e.message?.take(150) else "无法开始通话"
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (pendingPermission) {
            pendingPermission = false
            if (granted) connect() else formError = "未授予麦克风权限，未建立通话。"
        }
    }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                pendingPermission = false
                controller.abort()
                token = ""
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.abort()
        }
    }
    AlertDialog(
        onDismissRequest = { controller.abort(); onDismiss() },
        title = { Text("GPT-Live 实时语音通话") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("原生全双工 · gpt-live-1.2", style = MaterialTheme.typography.titleSmall)
                Text("独立通话，不发送当前聊天记录、RP、已有 API Key 或附件；音频和临时字幕不保存。此功能需要你自己可信的 GPT-Live WSS 中继。")
                Text("计费提示：官方语音活跃时 \$0.05/分钟，待机时 \$0.02/分钟；实际费用由 API 账户决定。静音仍可能计费，挂断停止。单次最多 10 分钟。")
                if (!state.busy) {
                    OutlinedTextField(
                        value = endpoint, onValueChange = { endpoint = it; formError = null },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("可信中继 WSS 地址") },
                        placeholder = { Text("wss://…/v1/live/sessions") },
                    )
                    OutlinedTextField(
                        value = token, onValueChange = { token = it; formError = null },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("中继临时访问令牌") },
                        supportingText = { Text("不是 OpenAI API Key，每次通话输入，不写入应用设置。") },
                    )
                }
                Text(when (state.phase) {
                    LivePhase.Idle -> "尚未连接"
                    LivePhase.Connecting -> "正在连接中继…"
                    LivePhase.Connected -> "已接通 · ${state.elapsedSeconds}s · " + if (state.muted) "麦克风静音" else "麦克风开启（可同时说话）"
                    LivePhase.Closing -> "正在挂断并等待服务器确认…"
                    LivePhase.Ended -> "通话已结束"
                    LivePhase.Error -> "连接失败或中断"
                }, style = MaterialTheme.typography.titleSmall)
                if (state.callerCaption.isNotEmpty()) {
                    Text("你的字幕", style = MaterialTheme.typography.labelMedium)
                    Text(state.callerCaption.takeLast(1200))
                }
                if (state.assistantCaption.isNotEmpty()) {
                    Text("AI 字幕", style = MaterialTheme.typography.labelMedium)
                    Text(state.assistantCaption.takeLast(1200))
                }
                state.finalUsageSeconds?.let { Text("服务器最终记录：${it} 秒") }
                state.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                formError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (state.busy) {
                Row {
                    TextButton(enabled = state.phase == LivePhase.Connected, onClick = { controller.setMuted(!state.muted) }) {
                        Text(if (state.muted) "取消静音" else "静音")
                    }
                    TextButton(enabled = state.phase != LivePhase.Closing, onClick = controller::hangup) { Text("挂断") }
                }
            } else {
                TextButton(enabled = endpoint.isNotBlank() && token.isNotBlank() && !pendingPermission && !blockedByOtherAudio, onClick = {
                    try {
                        LiveProtocol.relayEndpoint(endpoint)
                        LiveProtocol.relayToken(token)
                        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) connect()
                        else { pendingPermission = true; permission.launch(Manifest.permission.RECORD_AUDIO) }
                    } catch (_: Exception) { formError = "地址或中继令牌无效，请检查 WSS 格式，勿输入 API Key。" }
                }) { Text("拨号（开始计费）") }
            }
        },
        dismissButton = {
            TextButton(onClick = { controller.abort(); onDismiss() }) { Text("关闭") }
        },
    )
}
