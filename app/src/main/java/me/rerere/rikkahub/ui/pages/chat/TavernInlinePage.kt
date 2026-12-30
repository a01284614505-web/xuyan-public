package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import me.rerere.rikkahub.data.rp.*
import kotlin.uuid.Uuid

/** Normal selected message path, not a modal preview. Each executable source is authorised separately. */
@Composable
internal fun TavernInlinePages(conversation: Conversation, source: Uuid,
    trusted: MutableList<String>, submit: suspend (Conversation, Uuid, TavernPageMutation?, String?, Boolean, Long) -> Boolean,
    onDraft: (String) -> Unit) {
    val rp = conversation.config?.rp ?: return
    if (!rp.enabled) return
    val context = LocalContext.current
    val permission = TavernHelperPlugin.snapshot(context)
    if (!permission.enabled) return
    val history = conversation.currentMessages
    val row = rp.tavernHistory(history).messages.lastOrNull()?.takeIf { it.id == source.toString() } ?: return
    val discovered by key(source,row.message,rp.card,rp.preset,rp.extensions.rules,rp.extensions.rulesEnabled,rp.extensions.visualRulesEnabled) {
      produceState<TavernPages?>(null) {
        value = withContext(Dispatchers.Default) {
            try { TavernPageReader.discover(rp, row) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { TavernPages(emptyList(), listOf(e.message.orEmpty().take(160))) }
        }
      }
    }
    val found = discovered ?: return
    // A large message can contain many pages, but only one executable heap is kept active.
    var selected by remember(source, found.pages) { mutableStateOf(0) }
    val pages = found.pages
    if (pages.isEmpty()) {
        found.issues.take(2).forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (TavernPageReader.hasUnreviewedBrowserTemplates(rp))
            Text("保留的角色卡或预设含互动模板；旧导入未审核这些规则。请到 RP 美化重新读取规则并保存。", style=MaterialTheme.typography.labelSmall)
        return
    }
    val page = pages.getOrNull(selected) ?: return
    if (!rp.extensions.interactiveHtml) {
        Text("发现 ${pages.size} 个本楼层互动页面。请在 RP 设置启用互动 HTML 后逐页审核。",
            style = MaterialTheme.typography.bodySmall)
        return
    }
    val sourceKey = remember(page) { page.sourceKey() }
    var allowBook by remember(sourceKey) { mutableStateOf(false) }
    var common by remember(sourceKey) { mutableStateOf(true) }
    var extras by remember(sourceKey) { mutableStateOf(emptySet<String>()) }
    var assetRevision by remember { mutableIntStateOf(0) }
    val catalog by rememberTavernBrowserCatalog(assetRevision)
    var planError by remember(page, catalog, common, extras) { mutableStateOf<String?>(null) }
    val plan by key(page,catalog,common,extras) {
      produceState<TavernBrowserPlan?>(null) {
        val assets = catalog ?: return@produceState
        value = try { withContext(Dispatchers.Default) {
            TavernBrowserPlanner.prepare(page, assets.builtins, assets.imported, common, extras, assets.zod)
        } } catch(e:CancellationException){throw e}
        catch(e:Exception){planError=e.message.orEmpty().take(180);null}
      }
    }
    val grant = plan?.let { "browser:${permission.revision}:${it.hash}:book=$allowBook" }
    val trustedSource = grant != null && grant in trusted
    var mini by remember(grant) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("TavernHelper · 本楼层浏览器页面", style = MaterialTheme.typography.labelMedium)
        if (pages.size > 1) Row {
            TextButton(onClick = { selected = (selected + pages.size - 1) % pages.size }) { Text("上一页") }
            Text("${selected + 1}/${pages.size}")
            TextButton(onClick = { selected = (selected + 1) % pages.size }) { Text("下一页") }
        }
        Text(page.title, style=MaterialTheme.typography.titleSmall)
        if (rp.world?.enabled == true) Row {
            Checkbox(checked = allowBook, onCheckedChange = { allowBook = it })
            Text("额外允许本页面读取当前世界书（含未触发条目）", style = MaterialTheme.typography.labelSmall)
        }
        Row {
            Checkbox(checked=common,onCheckedChange={common=it})
            Text("使用内置离线 jQuery / Vue / Lodash / Zod（已固定版本；不会联网）",style=MaterialTheme.typography.labelSmall)
        }
        catalog?.let { TavernBrowserAssetPanel(it.imported, extras, { extras=it }, { assetRevision++ }) }
        planError?.let{Text("页面分析失败：$it",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)}
        val prepared=plan
        if(prepared==null){if(planError==null)CircularProgressIndicator()}
        else if(!trustedSource) {
            var showSource by remember(sourceKey) { mutableStateOf(false) }
            var sourcePage by remember(sourceKey) { mutableIntStateOf(0) }
            Text("实际浏览器 DOM、样式、表单和本地 JS 将在隔离卡片内运行，可读取当前选中楼层与授权变量。任何状态修改/发送仍需你在原生界面确认；禁止文件、网络、工具、密钥及自动发送。")
            Text("源码 SHA256：$sourceKey",style=MaterialTheme.typography.labelSmall)
            prepared.included.forEach { asset -> Text("${asset.label} · ${asset.license} · ${asset.sha.take(12)}",style=MaterialTheme.typography.labelSmall) }
            prepared.warnings.take(8).forEach { Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelSmall) }
            Row {
                TextButton(onClick={showSource=!showSource}){Text("查看源码")}
                FilledTonalButton(onClick={
                    if(grant!=null && permission.permits(TavernHelperPlugin.snapshot(context)) && grant !in trusted){
                        if(trusted.size>=32)trusted.removeAt(0)
                        trusted.add(grant)
                    }
                }){Text("信任此页面并在本楼层运行")}
            }
            if(showSource){
                val text=page.reviewedSource?:page.html
                val n=cardContentPageCount(text)
                Row{
                    TextButton(enabled=sourcePage>0,onClick={sourcePage--}){Text("上一段")}
                    Text("${sourcePage+1}/$n")
                    TextButton(enabled=sourcePage+1<n,onClick={sourcePage++}){Text("下一段")}
                }
                Text(cardContentPage(text,sourcePage),style=MaterialTheme.typography.bodySmall)
            }
        }else{
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                TextButton(onClick={if(grant!=null)trusted.remove(grant)}){Text("撤销本页面信任")}
                TextButton(onClick={mini=!mini}){Text(if(mini)"返回真实浏览器" else "简化兼容预览")}
            }
            key(source,page,history,rp,permission,allowBook,prepared.hash,mini){
                if(mini){
                    Text("简化引擎 · 仅兼容旧页面的有限 DOM",style=MaterialTheme.typography.labelSmall)
                    TavernInlineMiniPage(conversation,page,source,permission,allowBook,submit,onDraft)
                }else{
                    var inputError by remember { mutableStateOf<String?>(null) }
                    val input by produceState<JsonObject?>(null){
                        value=try{withContext(Dispatchers.Default){TavernPageReader.browserData(rp,history,allowBook)}}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){inputError=e.message.orEmpty().take(180);null}
                    }
                    inputError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                    val data=input
                    if(data!=null){
                        TavernBrowserCard(prepared,data,true,permit={
                            grant != null && grant in trusted && permission.permits(TavernHelperPlugin.snapshot(context))
                        },onProposal={proposal->
                            if(grant==null||grant !in trusted||!permission.permits(TavernHelperPlugin.snapshot(context)))false
                            else {
                                val accepted=submit(conversation,source,proposal.mutation,proposal.send?.line,
                                    proposal.send?.asCharacter?:false,permission.revision)
                                if(accepted&&proposal.draft!=null)onDraft(proposal.draft)
                                accepted
                            }
                        })
                    }else if(inputError==null)CircularProgressIndicator()
                }
            }
        }
        found.issues.take(3).forEach{Text(it,style=MaterialTheme.typography.labelSmall)}
    }
}

@Composable
private fun TavernInlineMiniPage(conversation: Conversation, page: TavernPage, source: Uuid,
    permission: TavernHelperPlugin.Snapshot,
    allowBook: Boolean,
    submit: suspend (Conversation, Uuid, TavernPageMutation?, String?, Boolean, Long) -> Boolean,
    onDraft: (String) -> Unit) {
    val context = LocalContext.current
    val latestSubmit by rememberUpdatedState(submit)
    val scope = rememberCoroutineScope()
    val latestDraft by rememberUpdatedState(onDraft)
    var frame by remember { mutableStateOf<PageFrame?>(null) }
    var response by remember { mutableStateOf<CompletableDeferred<Int>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            val rp = requireNotNull(conversation.config?.rp)
            val input = withContext(Dispatchers.Default) {
                JsonObject(TavernPageReader.input(page, rp, conversation.currentMessages, allowBook) +
                    ("interactive" to JsonPrimitive(true)))
            }
            var firstFrame = true
            runTavernPage(input) { next ->
                val answer = CompletableDeferred<Int>()
                withContext(Dispatchers.Main) {
                    require(permission.permits(TavernHelperPlugin.snapshot(context))) { "脚本授权已撤销" }
                    if (next.send != null || next.mutation != null) {
                        val accepted = latestSubmit(conversation, source, next.mutation, next.send?.line,
                            next.send?.asCharacter ?: false, permission.revision)
                        require(accepted) { "当前楼层或变量已变化，操作未提交" }
                        sent = next.send != null
                    }
                    // Draft is only presented for a separate deliberate user tap.
                    frame = next
                    response = if (!firstFrame && !sent && next.mutation == null) answer else null
                }
                if (firstFrame) {
                    // Native Compose has received the initial frame; emit exactly one render
                    // event after its frame boundary, never as a model receive or click.
                    firstFrame = false
                    withContext(Dispatchers.Main) { withFrameNanos { } }
                    TAVERN_FRAME_RENDERED
                } else if (sent || next.mutation != null) null else answer.await()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message.orEmpty().take(240).ifBlank { "脚本执行失败" }; response = null }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    frame?.let { current ->
        current.encoded?.let { RpStaticBeautyCard(it) }
        current.readingText.forEach { Text(it) }
        current.warnings.take(3).forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        current.draft?.let { draft ->
            Text(draft, style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = response != null, onClick = {
                scope.launch {
                    if (permission.permits(TavernHelperPlugin.snapshot(context)) &&
                        latestSubmit(conversation, source, null, null, false, permission.revision)) {
                        latestDraft(draft); response?.cancel(); response = null
                    }
                }
            }) { Text("填入输入框") }
        }
        current.choices.forEachIndexed { index, label ->
            val pending = response
            FilledTonalButton(enabled = pending != null, modifier = Modifier.fillMaxWidth(), onClick = {
                if (pending != null && response === pending && permission.permits(TavernHelperPlugin.snapshot(context)) && pending.complete(index)) response = null
            }) { Text(label) }
        }
        if (sent) Text("已提交剧情选择")
    }
}
