package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.plugin.TavernHelperPlugin
import me.rerere.rikkahub.data.rp.*
import kotlin.uuid.Uuid

/** One selected executable surface at a time. A historical floor gets an explicitly
 * opened read-only snapshot of its own selected prefix; native writes only the tail. */
private data class TavernBoundFrame(val expected: Conversation, val input: JsonObject)

@Composable
internal fun TavernInlinePages(conversation: Conversation, source: Uuid,
    trusted: MutableList<String>, submit: suspend (Conversation, Uuid, TavernPageMutation?, String?, Boolean, Long) -> TavernPageSubmitOutcome,
    onDraft: (String) -> Unit, requestedHtml: Pair<Int,String>? = null,
    readOnly: Boolean = false, onClose: (() -> Unit)? = null) {
    val rp = conversation.config?.rp ?: return
    if (!rp.enabled) return
    val context = LocalContext.current
    val permission = TavernHelperPlugin.snapshot(context)
    if (!permission.enabled) return
    val history = conversation.currentMessages
    val floor=remember(rp,history,source){TavernPageReader.floor(rp,history,source.toString())} ?: return
    val row=floor.row
    val editable=!readOnly&&floor.depth==0&&row.role=="assistant"&&conversation.matchesTavernPage(conversation,source)
    val presetAllowed = editable && rp.extensions.tavernPagePresetConversation == conversation.id.toString()
    val discovered by key(source,row.message,floor.depth,rp.card,rp.preset,rp.extensions.rules,rp.extensions.rulesEnabled,rp.extensions.visualRulesEnabled) {
      produceState<TavernPages?>(null) {
        value = withContext(Dispatchers.Default) {
            try { TavernPageReader.discover(rp, row, floor.depth) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { TavernPages(emptyList(), listOf(e.message.orEmpty().take(160))) }
        }
      }
    }
    val found = discovered
    if(found==null){
        if(onClose!=null||requestedHtml!=null)Row(verticalAlignment=Alignment.CenterVertically){
            CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
            Spacer(Modifier.weight(1f))
            onClose?.let { TextButton(onClick=it){Text("关闭")} }
        }
        return
    }
    // Preserve the selected slot when the same floor's durable state changes.
    // Selecting another page explicitly rebuilds only that page's single heap.
    var selected by remember(source) { mutableIntStateOf(0) }
    var requestMissed by remember(source){mutableStateOf(false)}
    val pages = found.pages
    LaunchedEffect(requestedHtml,pages){
        val wanted=requestedHtml?.second ?: return@LaunchedEffect
        val index=pages.indexOfFirst{it.reviewedSource==null&&it.html.trim()==wanted.trim()}
        requestMissed=index<0
        if(index>=0)selected=index
    }
    if (pages.isEmpty()) {
        if(onClose!=null)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("本楼层没有可运行的互动页面",Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick=onClose){Text("关闭")}
        }
        found.issues.take(2).forEach { Text(it, style = MaterialTheme.typography.labelSmall) }
        if (TavernPageReader.hasUnreviewedBrowserTemplates(rp))
            Text("保留的角色卡或预设含未审核互动模板；请到 RP 美化读取并保存规则。", style = MaterialTheme.typography.labelSmall)
        return
    }
    val index=selected.coerceIn(0,pages.lastIndex)
    val page = pages[index]
    if (!rp.extensions.interactiveHtml) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("发现 "+pages.size+" 个互动页面；请在 RP 设置启用互动 HTML。",Modifier.weight(1f),
                style=MaterialTheme.typography.bodySmall)
            onClose?.let { TextButton(onClick=it){Text("关闭")} }
        }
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
    val grant = plan?.let { "browser:"+permission.revision+":"+it.hash+":book=$allowBook:interactive=$editable:preset=$presetAllowed" }
    val trustedSource = grant != null && grant in trusted
    var mini by remember(grant) { mutableStateOf(false) }
    var showPermissions by remember(sourceKey) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(page.title,style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text(if(editable)"本楼层互动" else "历史楼层 · 只读",
                    style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick={showPermissions=!showPermissions}){Text(if(showPermissions)"收起权限" else "权限")}
            onClose?.let{TextButton(onClick=it){Text("关闭")}}
        }
        if (pages.size > 1) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            TextButton(onClick={selected=(index+pages.size-1)%pages.size}){Text("上一页")}
            Spacer(Modifier.weight(1f))
            Text((index+1).toString()+"/"+pages.size,style=MaterialTheme.typography.labelMedium)
            Spacer(Modifier.weight(1f))
            TextButton(onClick={selected=(index+1)%pages.size}){Text("下一页")}
        }
        if(requestMissed)Text("所选代码块已被其他规则接管或不完整；请选择现有页面。",
            style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(showPermissions){
            if (rp.world?.enabled == true) Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked=allowBook,onCheckedChange={allowBook=it})
                Text("额外读取当前世界书（含未触发条目）",style=MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=common,onCheckedChange={common=it})
                Text("内置离线 jQuery / Vue / Lodash / Zod",style=MaterialTheme.typography.bodySmall)
            }
            catalog?.let{TavernBrowserAssetPanel(it.imported,extras,{extras=it},{assetRevision++})}
            if(trustedSource){
                Row{
                    TextButton(onClick={if(grant!=null)trusted.remove(grant)}){Text("撤销本页信任")}
                    if(editable)TextButton(onClick={mini=!mini}){Text(if(mini)"真实浏览器" else "简化预览")}
                }
            }
        }
        planError?.let{Text("页面分析失败：$it",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)}
        val prepared=plan
        if(prepared==null){if(planError==null)CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)}
        else if(!trustedSource) {
            var showSource by remember(sourceKey) { mutableStateOf(false) }
            var sourcePage by remember(sourceKey) { mutableIntStateOf(0) }
            Text(if(editable)"隔离运行本页 DOM/表单；状态写入和发送须原生确认。"
                else "只读隔离预览：可操作页面内控件，不会写入故事或发送消息。",
                style=MaterialTheme.typography.bodySmall)
            if (presetAllowed) Text("本页可读取本会话预设提示词，修改须逐次确认。")
            Text("本地依赖 "+prepared.included.size+" 项 · 世界书读取："+if(allowBook)"允许" else "未允许",
                style=MaterialTheme.typography.labelSmall)
            if(showPermissions){
                Text("源码 SHA256："+sourceKey,style=MaterialTheme.typography.labelSmall)
                prepared.included.forEach{asset->Text(asset.label+" · "+asset.license+" · "+asset.sha.take(12),style=MaterialTheme.typography.labelSmall)}
                prepared.warnings.take(8).forEach{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelSmall)}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(modifier=Modifier.weight(1f),onClick={showSource=!showSource}){Text(if(showSource)"收起源码" else "查看源码")}
                FilledTonalButton(modifier=Modifier.weight(1f),onClick={
                    if(grant!=null&&permission.permits(TavernHelperPlugin.snapshot(context))&&grant !in trusted){
                        if(trusted.size>=32)trusted.removeAt(0)
                        trusted.add(grant)
                    }
                }){Text("信任并打开")}
            }
            if(showSource){
                val text=page.reviewedSource?:page.html
                val n=cardContentPageCount(text)
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(enabled=sourcePage>0,onClick={sourcePage--}){Text("上一段")}
                    Spacer(Modifier.weight(1f));Text((sourcePage+1).toString()+"/"+n);Spacer(Modifier.weight(1f))
                    TextButton(enabled=sourcePage+1<n,onClick={sourcePage++}){Text("下一段")}
                }
                Text(cardContentPage(text,sourcePage),style=MaterialTheme.typography.bodySmall)
            }
        }else{
            key(source,sourceKey,permission,allowBook,prepared.hash,mini,editable,presetAllowed) {
                if(mini&&editable){
                    Text("简化引擎 · 有限 DOM",style=MaterialTheme.typography.labelSmall)
                    // The legacy mini engine is intentionally tied to the exact selected snapshot.
                    key(history,rp){TavernInlineMiniPage(conversation,page,source,permission,allowBook,submit,onDraft)}
                }else{
                    var inputError by remember { mutableStateOf<String?>(null) }
                    // Do not replace a pending UI coroutine just because a new database
                    // snapshot is being projected. Each frame retains its own expected
                    // conversation; a stale page cannot bind itself to the fresh one.
                    val frame by produceState<TavernBoundFrame?>(null,conversation,rp,floor.history,allowBook,editable){
                        value=try{
                            inputError=null
                            val expected=conversation
                            TavernBoundFrame(expected,withContext(Dispatchers.Default){
                                TavernPageReader.browserData(rp,floor.history,allowBook,editable,
                                    if(editable)expected.id.toString() else null)
                            })
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){inputError=e.message.orEmpty().take(180);null}
                    }
                    inputError?.let{Text(it,color=MaterialTheme.colorScheme.error)}
                    val bound=frame?.takeIf { it.expected.config?.rp == rp &&
                        it.expected.currentMessages == history && it.expected.id == conversation.id &&
                        it.expected.createAt == conversation.createAt && it.expected.assistantId == conversation.assistantId }
                    if(bound!=null){
                        // A change in selected story data also invalidates the old gesture
                        // sequence even when the projected JSON happens to be identical.
                        val owner=Triple(bound.expected.id,bound.expected.createAt,bound.expected.assistantId)
                        val binding=Triple(owner,bound.expected.config?.rp,bound.expected.currentMessages)
                        bound.input["presetError"]?.let { Text(it.jsonPrimitive.content, color=MaterialTheme.colorScheme.error) }
                        TavernBrowserCard(prepared,bound.input,editable,permit={
                            grant!=null&&grant in trusted&&permission.permits(TavernHelperPlugin.snapshot(context))
                        },onProposal={proposal->
                            if(grant==null||grant !in trusted||!permission.permits(TavernHelperPlugin.snapshot(context)))TavernPageSubmitOutcome.REJECTED
                            else if(!editable){
                                // Historical/read-only pages can copy a deliberate draft to
                                // the current composer; no story mutation or send is admitted.
                                if(proposal.mutation==null&&proposal.send==null&&proposal.draft!=null){
                                    onDraft(proposal.draft);TavernPageSubmitOutcome.SAVED
                                }else TavernPageSubmitOutcome.REJECTED
                            }else {
                                val outcome=submit(bound.expected,source,proposal.mutation,proposal.send?.line,
                                    proposal.send?.asCharacter?:false,permission.revision)
                                if(outcome.accepted && proposal.draft!=null && currentCoroutineContext().isActive &&
                                    grant in trusted && permission.permits(TavernHelperPlugin.snapshot(context))) onDraft(proposal.draft)
                                outcome
                            }
                        },bindingKey=binding)
                    }else if(inputError==null)CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp)
                }
            }
        }
        if(found.issues.isNotEmpty()){
            var showIssues by remember(source){mutableStateOf(false)}
            TextButton(onClick={showIssues=!showIssues}){
                Text(if(showIssues)"收起页面诊断" else "页面诊断 "+found.issues.size+" 项")
            }
            if(showIssues)found.issues.take(24).forEach{Text(it,style=MaterialTheme.typography.labelSmall)}
        }
    }
}

@Composable
private fun TavernInlineMiniPage(conversation: Conversation, page: TavernPage, source: Uuid,
    permission: TavernHelperPlugin.Snapshot,
    allowBook: Boolean,
    submit: suspend (Conversation, Uuid, TavernPageMutation?, String?, Boolean, Long) -> TavernPageSubmitOutcome,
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
                        val outcome = latestSubmit(conversation, source, next.mutation, next.send?.line,
                            next.send?.asCharacter ?: false, permission.revision)
                        require(outcome.accepted) { outcome.feedback }
                        sent = outcome.queued
                        if (outcome == TavernPageSubmitOutcome.SAVED_BUT_CHOICE_NOT_QUEUED) error = outcome.feedback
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
                val pending = response ?: return@TextButton
                response = null
                scope.launch {
                    val outcome = latestSubmit(conversation, source, null, null, false, permission.revision)
                    if (outcome.accepted && isActive && permission.permits(TavernHelperPlugin.snapshot(context))) {
                        latestDraft(draft)
                        pending.cancel()
                    } else {
                        error = TavernPageSubmitOutcome.REJECTED.feedback
                        if (!pending.isCompleted) response = pending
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
