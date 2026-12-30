package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import me.rerere.rikkahub.data.rp.*

@Composable
internal fun TavernPageMenu(conversation: Conversation, onDraft: (String) -> TavernPageSubmitOutcome) {
    val rp = conversation.config?.rp ?: return
    var open by remember(conversation.id,conversation.createAt,conversation.assistantId,conversation.messageNodes,rp) { mutableStateOf(false) }
    TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text("本楼层 · HTML 互动预览")
    }
    if (!open) return
    val context = LocalContext.current
    val permission = remember { TavernHelperPlugin.snapshot(context) }
    fun permitted() = permission.permits(TavernHelperPlugin.snapshot(context))
    var pages by remember { mutableStateOf<TavernPages?>(null) }
    var page by remember { mutableStateOf<TavernPage?>(null) }
    var allowBook by remember { mutableStateOf(false) }
    var showSource by remember(page) { mutableStateOf(false) }
    var run by remember(page) { mutableStateOf(false) }
    var browser by remember(page) { mutableStateOf(true) }
    var error by remember(page, run) { mutableStateOf<String?>(null) }
    var frame by remember(page, run) { mutableStateOf<PageFrame?>(null) }
    var action by remember(page, run) { mutableStateOf<CompletableDeferred<Int>?>(null) }
    val selected = page
    LaunchedEffect(selected, run, browser) {
        try {
            withContext(Dispatchers.Default) {
                val history = conversation.currentMessages
                if (selected == null && pages == null) {
                    val row = rp.tavernHistory(history).messages.lastOrNull() ?: kotlin.error("没有可读取的楼层")
                    val found = TavernPageReader.discover(rp, row)
                    withContext(Dispatchers.Main) { pages = found }
                } else if (selected != null && run && !browser) {
                    require(permitted()) { "插件权限已变更，请重新打开" }
                    val input = TavernPageReader.input(selected, rp, history, allowBook)
                    require(permitted()) { "插件权限已变更，请重新打开" }
                    runTavernPage(input) { next ->
                        val answer = CompletableDeferred<Int>()
                        withContext(Dispatchers.Main) {
                            require(permitted()) { "插件权限已变更，请重新打开" }
                            frame = next
                            action = answer
                        }
                        answer.await().also { require(permitted()) { "插件权限已变更，请重新打开" } }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message.orEmpty().take(300).ifBlank { "页面无法运行" }
            frame = null
            action = null
        }
    }
    fun back() {
        when {
            run -> run = false
            selected != null -> { page = null; allowBook = false }
            else -> open = false
        }
    }
    Dialog(onDismissRequest = { back() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp)) {
                TextButton(onClick = { back() }) { Text(if (selected == null) "关闭预览" else "返回") }
                val current = frame
                val response = action
                val problem = error
                val found = pages
                key(selected, run) {
                    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            problem != null -> item { Text("预览停止 · $problem", color = MaterialTheme.colorScheme.error) }
                            selected == null && found != null -> {
                                item { Text("选择本楼层页面查看权限。不会自动执行脚本。") }
                                if (found.pages.isEmpty()) item { Text("未找到可互动的 HTML，仍可查看原消息。") }
                                items(found.pages.size) { i ->
                                    val candidate = found.pages[i]
                                    FilledTonalButton(onClick = { page = candidate }, modifier = Modifier.fillMaxWidth()) {
                                        Text(candidate.title)
                                    }
                                }
                                items(found.issues.size) { Text(found.issues[it]) }
                            }
                            selected != null && !run -> {
                                item { Text(selected.title, style = MaterialTheme.typography.titleMedium) }
                                item { Text("浏览器预览提供真实 DOM、CSS 及表单控件。可读取本楼层、授权聊天变量和 MVU 快照；不允许状态写入或自动发送，草稿需要原生确认。关闭后丢弃页面状态。") }
                                if (rp.world?.enabled == true) item {
                                    TextButton(onClick = { allowBook = !allowBook }) {
                                        Text(if (allowBook) "已允许读取整本世界书 · 点按撤销" else "额外允许读取世界书（含禁用条目）")
                                    }
                                }
                                item { Button(onClick = { browser = true; run = true }) { Text("审核并打开真实浏览器预览") } }
                                item { TextButton(onClick = { browser = false; run = true }) { Text("旧页面简化兼容预览") } }
                                item { TextButton(onClick = { showSource = !showSource }) { Text("查看或收起源码") } }
                                if (showSource) {
                                    val chunks = selected.html.chunked(2048)
                                    items(chunks.size) { Text(chunks[it], style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                            selected != null && run && browser -> item {
                                TavernBrowserReadOnlyPreview(conversation, selected, permission, allowBook,
                                    onDraft = { text ->
                                        if (!open) TavernPageSubmitOutcome.REJECTED
                                        else TavernHelperPlugin.commitIfCurrent(context, permission) {
                                            onDraft(text).also { if (it.accepted) open = false }
                                        } ?: TavernPageSubmitOutcome.REJECTED
                                    })
                            }
                            current != null -> {
                                item { Text("隔离预览 · 页面与选项来自脚本") }
                                items(current.warnings.size) { Text(current.warnings[it]) }
                                items(current.readingText.size) { Text(current.readingText[it]) }
                                current.encoded?.let { item { RpStaticBeautyCard(it) } }
                                current.draft?.let { text ->
                                    item { Text("脚本建议的草稿") }
                                    item { Text(text) }
                                    item {
                                        Button(enabled = response != null, onClick = {
                                            if (action === response && response != null && !response.isCompleted && open) {
                                                open = false
                                                TavernHelperPlugin.commitIfCurrent(context, permission) { onDraft(text) }
                                            }
                                        }) { Text("追加到输入框，不发送") }
                                    }
                                }
                                items(current.choices.size) { i ->
                                    FilledTonalButton(enabled = response != null, modifier = Modifier.fillMaxWidth(), onClick = {
                                        if (response != null && action === response && response.complete(i)) action = null
                                    }) { Text(current.choices[i]) }
                                }
                            }
                            else -> item { CircularProgressIndicator() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TavernBrowserReadOnlyPreview(
    conversation: Conversation, page: TavernPage, permission: TavernHelperPlugin.Snapshot,
    allowBook: Boolean, onDraft: (String)->TavernPageSubmitOutcome,
) {
    val context=LocalContext.current
    val rp=conversation.config?.rp?:return
    var revision by remember{mutableIntStateOf(0)}
    var common by remember{mutableStateOf(true)}
    var extras by remember{mutableStateOf(emptySet<String>())}
    val catalog by rememberTavernBrowserCatalog(revision)
    var problem by remember(page,catalog,common,extras){mutableStateOf<String?>(null)}
    val plan by key(page,catalog,common,extras) {
      produceState<TavernBrowserPlan?>(null){
        val assets=catalog?:return@produceState
        value=try{withContext(Dispatchers.Default){
            TavernBrowserPlanner.prepare(page,assets.builtins,assets.imported,common,extras,assets.zod)
        }}catch(e:CancellationException){throw e}catch(e:Exception){problem=e.message.orEmpty().take(160);null}
      }
    }
    val prepared=plan
    var approved by remember(prepared?.hash,allowBook,permission){mutableStateOf(false)}
    if(!approved){
        Row{Checkbox(common,{common=it});Text("使用内置离线依赖")}
        catalog?.let{TavernBrowserAssetPanel(it.imported,extras,{extras=it},{revision++})}
        problem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        if(prepared!=null){
            prepared.included.forEach{Text("${it.label} · ${it.license} · ${it.sha.take(12)}",style=MaterialTheme.typography.labelSmall)}
            prepared.warnings.take(8).forEach{Text(it,style=MaterialTheme.typography.labelSmall)}
            Button(onClick={if(permission.permits(TavernHelperPlugin.snapshot(context)))approved=true}){
                Text("信任此页面，启动只读浏览器")
            }
        }else if(problem==null)CircularProgressIndicator()
    }else if(prepared!=null){
        val input by produceState<JsonObject?>(null,prepared.hash,conversation,allowBook){
            value=try{withContext(Dispatchers.Default){TavernPageReader.browserData(rp,conversation.currentMessages,allowBook)}}
            catch(e:CancellationException){throw e}catch(e:Exception){problem=e.message.orEmpty().take(160);null}
        }
        problem?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        val data=input
        if(data!=null)TavernBrowserCard(prepared,data,false,
            permit={approved&&permission.permits(TavernHelperPlugin.snapshot(context))},
            onProposal={proposal->
                val draft=proposal.draft
                if(draft!=null&&proposal.mutation==null&&proposal.send==null&&approved&&permission.permits(TavernHelperPlugin.snapshot(context))){
                    onDraft(draft)
                }else TavernPageSubmitOutcome.REJECTED
            },bindingKey=Triple(conversation.id,conversation.createAt,conversation.currentMessages))
        else if(problem==null)CircularProgressIndicator()
        TextButton(onClick={approved=false}){Text("撤销本次运行")}
    }
}
