package me.rerere.rikkahub.ui.pages.setting

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.ModelType
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.data.model.MessageDeliveryOptions
import me.rerere.rikkahub.service.companion.Digest
import me.rerere.rikkahub.service.companion.DigestIndex
import me.rerere.rikkahub.service.companion.ProactiveScheduler
import me.rerere.rikkahub.service.companion.todayStart
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupScope
import me.rerere.rikkahub.ui.components.ui.switchItem
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private fun stamp(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))

@Composable
fun SettingCompanionPage(vm: SettingVM = koinViewModel()) {
    val scheduler = ProactiveScheduler
    val o by scheduler.options.collectAsStateWithLifecycle()
    val ledger by scheduler.ledger.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val settingsStore = koinInject<SettingsStore>()
    val repo = koinInject<ConversationRepository>()
    val chat = koinInject<ChatService>()
    val navigator = LocalNavController.current
    val scope = rememberCoroutineScope()
    var bindingPicker by rememberSaveable { mutableStateOf(false) }
    var companionAssistant by rememberSaveable { mutableStateOf<String?>(null) }
    var bindingBusy by remember { mutableStateOf(false) }
    var bindingError by remember { mutableStateOf<String?>(null) }
    var dedicated by remember { mutableStateOf<Conversation?>(null) }
    var bindingLoaded by remember { mutableStateOf(false) }
    val chosenAssistant = settings.assistants.firstOrNull { it.id.toString() == companionAssistant && DedicatedCompanionBinding.eligible(it) }
    val eligibleAssistants = settings.assistants.filter { DedicatedCompanionBinding.eligible(it) }
    val validDedicated = dedicated?.takeIf { DedicatedCompanionBinding.matches(o, it, settings) }
    val boundAssistant = validDedicated?.let { c -> settings.assistants.firstOrNull { it.id == c.assistantId } }

    LaunchedEffect(o.eventDriven, o.dedicatedConversationId, o.dedicatedAssistantId, settings.assistants) {
        bindingLoaded = false
        try {
            dedicated = DedicatedCompanionBinding.resolve(o, settings, repo, chat)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            dedicated = null
            bindingError = "无法读取专属会话。可以稍后重试。"
        } finally {
            bindingLoaded = true
        }
    }

    fun chooseCompanion() {
        companionAssistant = boundAssistant?.id?.toString()
        bindingError = null
        bindingPicker = true
    }

    fun openDedicated() {
        if (bindingBusy) return
        scope.launch {
            bindingBusy = true
            try {
                val latest = DedicatedCompanionBinding.resolve(
                    scheduler.options.value, settingsStore.awaitLoaded(), repo, chat,
                )
                dedicated = latest
                if (latest == null) {
                    chooseCompanion()
                    bindingError = "专属会话已失效。请重新选择助手并创建新会话。"
                } else {
                    navigateToChatPage(navigator, latest.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                bindingError = "无法打开专属会话，请稍后重试。"
            } finally {
                bindingBusy = false
            }
        }
    }

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var picker by rememberSaveable { mutableStateOf<String?>(null) }
    var deliveryPicker by rememberSaveable { mutableStateOf(false) }
    var deliveryAssistant by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedAssistant = settings.assistants.firstOrNull { it.id.toString() == deliveryAssistant }
        ?: settings.assistants.firstOrNull { it.id == settings.assistantId }
        ?: settings.assistants.firstOrNull()
    val models = remember(settings.providers) {
        settings.providers.filter { it.enabled }.flatMap { provider ->
            provider.models.filter { it.type == ModelType.CHAT }.map {
                it.id.toString() to "${provider.name} · ${it.displayName.ifBlank { it.modelId }}"
            }
        }.toMap()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        scheduler.configure(scheduler.options.value.copy(notifyUser = it))
    }
    val events = ledger.history.asReversed()
    val recentEvent = events.firstOrNull { it.time >= o.eventModeSince }
    val status = when {
        !bindingLoaded -> "正在检查会话"
        validDedicated == null -> if (o.dedicatedConversationId != null) "专属会话失效" else "尚未设置助手"
        !o.enabled -> "未开启"
        o.paused -> "已暂停"
        !o.active -> "未选择话题方向"
        !o.share -> "未开启事件来源"
        boundAssistant?.let { it.enableMemory && it.enableRecentChatsReference } != true -> "助手记忆权限未开启"
        recentEvent?.status in setOf("正在分析", "正在生成消息", "正在发送") -> recentEvent!!.status
        ledger.pendingEvents.isEmpty() -> "等待事件"
        else -> "等待处理"
    }
    val scheme = MaterialTheme.colorScheme
    val warm = if (androidx.compose.foundation.isSystemInDarkTheme()) Color(0xFF302D29) else Color(0xFFF4F1EB)
    Scaffold(
        topBar = { TopAppBar(title = { Text("主动陪伴") }, navigationIcon = { BackButton() }) },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Surface(shape = RoundedCornerShape(26.dp), color = warm, contentColor = if (androidx.compose.foundation.isSystemInDarkTheme()) Color.White else Color(0xFF292821)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(status, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
                                Switch(
                                    checked = o.enabled && validDedicated != null,
                                    enabled = validDedicated != null && !bindingBusy,
                                    onCheckedChange = { scheduler.configure(scheduler.options.value.copy(
                                        enabled = it, paused = false, eventDriven = true,
                                    )) },
                                    modifier = Modifier.semantics { contentDescription = "允许主动联系" },
                                )
                            }
                            Text("仅在经授权的普通会话出现新增摘要、进展、决定或待办等事件时判断是否联系你。消息只发送到下方专属会话；无事件不调用模型。后台唤醒可能延迟。", style = MaterialTheme.typography.bodySmall)
                            if (o.enabled && validDedicated != null) {
                                Text("待处理事件  ${ledger.pendingEvents.size} 条", style = MaterialTheme.typography.labelMedium)
                                if (ledger.pendingEvents.isNotEmpty() && ledger.planned > 0)
                                    Text("待处理事件最早检查  ${stamp(ledger.planned)}", style = MaterialTheme.typography.labelMedium)
                                if (ledger.eventChecked > 0)
                                    Text("上次处理  ${stamp(ledger.eventChecked)}", style = MaterialTheme.typography.labelMedium)
                                recentEvent?.let { last ->
                                    Text("最近记录 · ${last.status}" + if (last.detail.isNotBlank()) " · ${last.detail}" else "",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (o.enabled) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(onClick = { scheduler.configure(o.copy(paused = !o.paused)) }) {
                                        Text(if (o.paused) "继续" else "暂停")
                                    }
                                    TextButton(onClick = { scheduler.configure(o.copy(enabled = false, paused = false)) }) {
                                        Text("立即停止", color = scheme.error)
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    CardGroup(title = { Text("专属陪伴助手") }) {
                        item(
                            onClick = {
                                if (bindingBusy || !bindingLoaded) Unit
                                else if (validDedicated == null) chooseCompanion() else openDedicated()
                            },
                            supportingContent = {
                                Text(when {
                                    bindingBusy || !bindingLoaded -> "正在检查…"
                                    validDedicated == null && o.dedicatedConversationId != null -> "会话或助手不再可用。重新创建前不会向其他会话发送消息。"
                                    validDedicated == null -> "选择已有的普通助手，新建一个专属普通会话。不会导入旧聊天，也不会自动开启主动联系。"
                                    else -> "只在此会话交流，所有主动消息都进入这里。侧栏也可直接打开。"
                                })
                            },
                            trailingContent = if (validDedicated != null) ({
                                TextButton(enabled = !bindingBusy, onClick = { chooseCompanion() }) { Text("更换") }
                            }) else null,
                        ) {
                            Text(if (boundAssistant != null) "打开 · ${boundAssistant.name.ifBlank { "未命名助手" }}" else "选择助手并创建")
                        }
                    }
                    bindingError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("偏好", "今日", "历史").forEachIndexed { i, label ->
                            Surface(
                                onClick = { tab = i }, shape = RoundedCornerShape(50),
                                color = if (tab == i) scheme.secondaryContainer else scheme.surfaceContainer,
                                modifier = Modifier.weight(1f),
                            ) {
                                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                                    Text(label, style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                    }
                }
                if (tab == 0) {
                    item { CreativeModeSettingsPanel(settings.assistants) }
                    item {
                        CardGroup(title = { Text("联系节奏") }) {
                            number("事件冷却", o.eventCooldownMinutes.coerceIn(5, 720), 5..720, 5, "分钟") {
                                scheduler.configure(scheduler.options.value.copy(eventCooldownMinutes = it))
                            }
                            number("专属会话空闲等待（0 关闭）", o.eventIdleMinutes.coerceIn(0, 120), 0..120, 5, "分钟") {
                                scheduler.configure(scheduler.options.value.copy(eventIdleMinutes = it))
                            }
                            switchItem(o.eventPeriodicCheck, { scheduler.configure(scheduler.options.value.copy(eventPeriodicCheck = it)) },
                                supportingContent = { Text("只检查待处理事件。关闭后不定期巡检，已接收事件的调度仍可继续处理。没有事件不调用模型。") }) {
                                Text("后台巡检待处理事件")
                            }
                            number("免打扰开始", o.start, 0..23, 1, "时") { scheduler.configure(scheduler.options.value.copy(start = it)) }
                            number("免打扰结束", o.end, 0..23, 1, "时") { scheduler.configure(scheduler.options.value.copy(end = it)) }
                        }
                        Text("不设每日联系次数上限。你可以继续使用其他聊天；不会因此取消专属助手的事件。专属会话正在输入或生成时会等待安全处理。起止相同即关闭免打扰，最短 5 分钟冷却避免重复请求。", Modifier.padding(10.dp), style = MaterialTheme.typography.bodySmall)
                    }
                    item {
                        CardGroup(title = { Text("话题与权限") }) {
                            switchItem(o.follow, { scheduler.configure(o.copy(follow = it)) }) { Text("跟进未完话题") }
                            switchItem(o.explore, { scheduler.configure(o.copy(explore = it)) }) { Text("新话题与分享") }
                            switchItem(o.share, { scheduler.configure(o.copy(share = it)) }, supportingContent = {
                                Text("事件模式需明确开启此项才会接收事件。来源与陪伴助手都须在助手设置中开启记忆及近期聊天引用，并满足共享记忆库、相关授权。RP 或独立故事始终隔离。")
                            }) { Text("引用其他会话摘要") }
                            switchItem(o.notifyUser, {
                                scheduler.configure(o.copy(notifyUser = it))
                                if (it && Build.VERSION.SDK_INT >= 33) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }, supportingContent = {
                                Text(if (NotificationManagerCompat.from(context).areNotificationsEnabled()) "仅后台提醒，隐藏正文" else "系统通知关闭，消息仍会保存在会话内")
                            }) { Text("主动消息通知") }
                        }
                    }
                    item { CompanionGitHubSettings(settings, o) }
                    item {
                        CardGroup(title = { Text("模型") }) {
                            item(onClick = { picker = "判断模型" }, supportingContent = {
                                Text(o.planner?.let { models[it] ?: "模型不可用" } ?: "快速模型，未配置时跟随会话")
                            }) { Text("判断模型") }
                            item(onClick = { picker = "表达模型" }, supportingContent = {
                                Text(o.writer?.let { models[it] ?: "模型不可用" } ?: "跟随会话")
                            }) { Text("表达模型") }
                        }
                    }
                    item {
                        if (selectedAssistant != null) {
                            val id = selectedAssistant.id
                            MessageDeliveryCard(
                                assistant = selectedAssistant,
                                changeAssistant = { deliveryPicker = true },
                                onChange = { transform ->
                                    vm.updateSettings { current ->
                                        current.copy(assistants = current.assistants.map { assistant ->
                                            if (assistant.id == id) assistant.copy(messageDelivery = transform(assistant.messageDelivery)) else assistant
                                        })
                                    }
                                },
                            )
                            if (o.bubbles && settings.assistants.none { it.messageDelivery.continuous || it.messageDelivery.realtime }) {
                                Text("旧版全局连续回复已停用。请为需要此功能的助手单独开启，RP 默认关闭。", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
                            }
                        } else {
                            Text("请先创建助手，再分别设置连续回复。")
                        }
                    }
                } else if (tab == 1) {
                    item { TodayDigests() }
                } else {
                    if (events.isEmpty()) item { Text("还没有主动联系记录") }
                    items(events) { event ->
                        CardGroup {
                            item(overlineContent = { Text(stamp(event.time)) }, supportingContent = {
                                if (event.detail.isNotBlank()) Text(event.detail)
                            }) { Text(event.status) }
                        }
                    }
                }
            }
        }
    }
    if (bindingPicker) {
        AlertDialog(
            onDismissRequest = { if (!bindingBusy) bindingPicker = false },
            title = { Text("选择陪伴助手") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("只选择已有的普通助手。更换会创建全新的专属会话，原会话和记录保留；主动联系需要重新开启。")
                    if (eligibleAssistants.isEmpty()) Text("没有可用的普通助手。请先在助手设置中创建或关闭 RP。")
                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(eligibleAssistants, key = { it.id.toString() }) { assistant ->
                            Surface(
                                onClick = { companionAssistant = assistant.id.toString() },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !bindingBusy,
                            ) {
                                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(
                                        selected = assistant.id.toString() == companionAssistant,
                                        onClick = null,
                                    )
                                    Text(assistant.name.ifBlank { "未命名助手" }, Modifier.padding(start = 12.dp))
                                }
                            }
                        }
                    }
                    bindingError?.let { Text(it, color = scheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            dismissButton = { TextButton(enabled = !bindingBusy, onClick = { bindingPicker = false }) { Text("取消") } },
            confirmButton = {
                TextButton(
                    enabled = chosenAssistant != null && !bindingBusy,
                    onClick = {
                        val id = chosenAssistant?.id ?: return@TextButton
                        scope.launch {
                            bindingBusy = true
                            bindingError = null
                            try {
                                dedicated = DedicatedCompanionBinding.createOrOpen(id, "陪伴助手", settingsStore, repo, chat)
                                bindingPicker = false
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                bindingError = "无法创建专属会话，请检查助手和本地数据。"
                            } finally {
                                bindingBusy = false
                            }
                        }
                    },
                ) { Text(if (bindingBusy) "正在创建" else if (boundAssistant?.id == chosenAssistant?.id) "确认" else "创建专属会话") }
            },
        )
    }
    if (deliveryPicker) {
        AlertDialog(
            onDismissRequest = { deliveryPicker = false }, title = { Text("选择助手") },
            text = {
                LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(settings.assistants, key = { it.id.toString() }) { assistant ->
                        TextButton(onClick = {
                            deliveryAssistant = assistant.id.toString()
                            deliveryPicker = false
                        }) { Text(assistant.name.ifBlank { "未命名助手" }) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { deliveryPicker = false }) { Text("关闭") } },
        )
    }
    picker?.let { label ->
        var query by remember { mutableStateOf("") }
        fun choose(id: String?) {
            scheduler.configure(if (label == "判断模型") o.copy(planner = id) else o.copy(writer = id))
            picker = null
        }
        AlertDialog(
            onDismissRequest = { picker = null }, title = { Text(label) },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, label = { Text("搜索模型") }, singleLine = true)
                    LazyColumn(Modifier.heightIn(max = 340.dp)) {
                        item { TextButton(onClick = { choose(null) }) { Text("恢复默认") } }
                        items(models.filterValues { it.contains(query, true) }.toList()) { (id, name) ->
                            TextButton(onClick = { choose(id) }) { Text(name) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picker = null }) { Text("关闭") } },
        )
    }
}

@Composable
internal fun MessageDeliveryCard(
    assistant: Assistant,
    onChange: ((MessageDeliveryOptions) -> MessageDeliveryOptions) -> Unit,
    changeAssistant: (() -> Unit)? = null,
) {
    val o = assistant.messageDelivery
    CardGroup(title = { Text("消息气泡 · 当前助手") }) {
        if (changeAssistant != null) {
            item(onClick = changeAssistant, supportingContent = { Text("此处只影响所选助手，不影响其他助手或换模型。") }) {
                Text(assistant.name.ifBlank { "未命名助手" })
            }
        }
        switchItem(o.continuous, { value -> onChange { it.copy(continuous = value) } }, supportingContent = {
            Text("普通聊天和主动联系通常只回复一条，有自然停顿时才分多条。")
        }) { Text("允许连续回复") }
        formItem {
            Text(if (o.realtime) "当前助手：实时插话" else "当前助手：普通排队")
            Text("在聊天输入区切换模式。普通发送默认排队；实时模式在一批工具完成后优先带上新消息。打开后新回合使用实时模式，关闭后新发送排队，已送达的消息仍保留。等待时不消耗请求。", style = MaterialTheme.typography.bodySmall)
        }
        if (o.realtime) {
            number("等待新消息（0 秒关闭）", o.realtimeWaitSeconds.coerceIn(0, 120), 0..120, 10, "秒") { value ->
                onChange { it.copy(realtimeWaitSeconds = value) }
            }
        }
        switchItem(o.rpContinuous, { value -> onChange { it.copy(rpContinuous = value) } }, supportingContent = {
            Text("RP 默认保持普通轮次；仅明确允许后才能使用本助手已经启用的连续回复或实时模式。剧情工具权限不变。")
        }) { Text("允许 RP 使用消息模式") }
        if (o.continuous || o.realtime) {
            number("每次最多", o.maxBubbles, 1..5, 1, "条") { value -> onChange { it.copy(count = value) } }
            number("最短间隔", o.low.coerceIn(200, 5000), 200..5000, 100, "毫秒") { value ->
                onChange { it.copy(low = value, high = maxOf(value, it.high).coerceAtMost(8000)) }
            }
            number("最长间隔", o.high.coerceIn(200, 8000), 200..8000, 100, "毫秒") { value ->
                onChange { it.copy(high = value, low = minOf(value, it.low).coerceIn(200, 5000)) }
            }
        }
    }
}

private fun CardGroupScope.number(title: String, value: Int, range: IntRange, step: Int, unit: String, save: (Int) -> Unit) {
    formItem {
        var draft by remember(value) { mutableIntStateOf(value) }
        Text("$title  ·  $draft $unit", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = draft.toFloat(), valueRange = range.first.toFloat()..range.last.toFloat(),
            onValueChange = { draft = ((it / step).roundToInt() * step).coerceIn(range) },
            onValueChangeFinished = { save(draft) },
        )
    }
}

@Composable
private fun TodayDigests() {
    val context = LocalContext.current
    var summaries by remember { mutableStateOf<List<Digest>?>(null) }
    var status by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(context, refresh) {
        val index = DigestIndex(context)
        val result = withContext(Dispatchers.IO) {
            index.recent(todayStart()).mapNotNull { index.current(it) } to index.status()
        }
        summaries = result.first
        status = result.second
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("设备内整理 · $status", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            TextButton(onClick = { refresh++ }) { Text("刷新") }
        }
        if (summaries?.isEmpty() == true) Text("今天还没有会话摘要")
        summaries.orEmpty().forEach { digest ->
            var open by remember(digest.id) { mutableStateOf(false) }
            CardGroup {
                item(
                    onClick = { open = !open },
                    overlineContent = { Text("${stamp(digest.updated)} · 已覆盖 ${digest.coverage.size} 条" + if (digest.important) " · 有重要变化" else "") },
                    supportingContent = {
                        if (open) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("会话 ${digest.id}")
                                if (digest.isolated) Text("独立故事 · 仅本会话使用")
                                if (digest.related.isNotEmpty()) Text("关联会话  " + digest.related.joinToString { it.take(8) })
                                digest.entries.forEach { entry ->
                                    Text("${entry.category} · ${if (entry.user) "用户" else "助手"}  ${entry.quote}")
                                    Text("${entry.time.take(16)} · ${entry.message}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        } else Text("查看来源与跟进事项")
                    },
                ) { Text(digest.topics.take(72).ifBlank { "会话 ${digest.id.take(8)}" }) }
            }
        }
    }
}
