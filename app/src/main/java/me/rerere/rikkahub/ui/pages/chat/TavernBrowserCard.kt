package me.rerere.rikkahub.ui.pages.chat

import android.annotation.SuppressLint
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.*
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import me.rerere.rikkahub.data.rp.*
import java.util.UUID

/** No JavascriptInterface. The trusted top document owns one data-only prompt channel;
 * the opaque iframe has actual DOM/CSS and cannot directly invoke the native channel.
 */
internal const val TAVERN_BROWSER_ORIGIN = "https://xuyan-tavern.invalid"
private const val PROMPT = "xuyan.tavern.browser.v1"
private const val CSP = "default-src 'none'; script-src https://xuyan-tavern.invalid 'unsafe-inline' 'unsafe-eval' blob:; style-src https://xuyan-tavern.invalid 'unsafe-inline' data: blob:; img-src data: blob:; font-src data: blob:; connect-src 'none'; object-src 'none'; frame-src 'none'; worker-src 'none'; media-src 'none'; form-action 'none'; base-uri 'none'; manifest-src 'none'"
private const val DENY_PERMISSIONS = "camera=(), microphone=(), geolocation=(), clipboard-read=(), clipboard-write=(), payment=(), usb=(), serial=(), bluetooth=()"

internal fun tavernBrowserShell(session: String): String {
    require(session.matches(Regex("[a-f0-9-]{36}")))
    val frame = "$TAVERN_BROWSER_ORIGIN/$session/frame.html"
    return """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; frame-src $TAVERN_BROWSER_ORIGIN; connect-src 'none'; base-uri 'none'; form-action 'none'">
<style>html,body,iframe{margin:0;width:100%;height:100%;border:0;display:block;background:transparent}</style>
</head><body><iframe sandbox="allow-scripts allow-forms" referrerpolicy="no-referrer"
allow="camera 'none'; microphone 'none'; geolocation 'none'; clipboard-read 'none'; clipboard-write 'none'; payment 'none'; usb 'none'"></iframe>
<script>
'use strict';
const frame=document.querySelector('iframe');
window.addEventListener('message',event=>{
  if(event.source!==frame.contentWindow||event.origin!=='null'||typeof event.data!=='string'||event.data.length>262144)return;
  window.prompt('$PROMPT',event.data);
});
Object.defineProperty(window,'xuyanDraftAccepted',{value:seq=>{
 if(Number.isInteger(seq)&&seq>0&&seq<=1000000)
  frame.contentWindow.postMessage({kind:'draft-accepted',session:'$session',seq},'*');
}});
frame.src='$frame';
</script></body></html>"""
}

private fun denied(): WebResourceResponse =
    WebResourceResponse("text/plain","utf-8",403,"Blocked",mapOf("Cache-Control" to "no-store"), ByteArray(0).inputStream())

private fun serve(resource: TavernBrowserResource): WebResourceResponse {
    val headers = mutableMapOf(
        "Cache-Control" to "no-store",
        "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer",
        "Access-Control-Allow-Origin" to "null", // opaque sandboxed document; local assets only
        "Permissions-Policy" to DENY_PERMISSIONS,
    )
    if (resource.mime == "text/html") headers["Content-Security-Policy"] = CSP
    return WebResourceResponse(resource.mime,"utf-8",200,"OK",headers,resource.bytes.inputStream())
}

private fun releaseBrowser(holder: FrameLayout, view: WebView, gone: Boolean = false) {
    if (view.parent !== holder) return
    holder.removeView(view)
    if (!gone) {
        runCatching { view.stopLoading() }
        runCatching { view.webChromeClient = null }
    }
    runCatching { view.destroy() }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
internal fun TavernBrowserCard(
    plan: TavernBrowserPlan, input: JsonObject, interactive: Boolean,
    permit: () -> Boolean,
    onProposal: suspend (TavernBrowserMessage.Proposal) -> TavernPageSubmitOutcome,
    modifier: Modifier = Modifier,
    bindingKey: Any? = null,
) {
    val context = LocalContext.current
    val permitted by rememberUpdatedState(permit)
    val dispatch by rememberUpdatedState(onProposal)
    val scope = rememberCoroutineScope()
    var epoch by remember(plan.hash, input, bindingKey) { mutableIntStateOf(0) }
    var stopped by remember(plan.hash, input, bindingKey) { mutableStateOf(false) }
    var extended by remember(plan.hash) { mutableStateOf(false) }
    var controlsOpen by remember(plan.hash) { mutableStateOf(false) }
    var showNotices by remember(plan.hash) { mutableStateOf(false) }
    var error by remember(plan.hash,input,bindingKey,epoch) { mutableStateOf<String?>(null) }
    var notices by remember(plan.hash,input,bindingKey,epoch) { mutableStateOf<List<String>>(emptyList()) }
    var proposal by remember(plan.hash,input,bindingKey,epoch) { mutableStateOf<TavernBrowserMessage.Proposal?>(null) }
    var submitting by remember(plan.hash,input,bindingKey,epoch) { mutableStateOf(false) }
    var result by remember(plan.hash,bindingKey) { mutableStateOf<String?>(null) }
    var ready by remember(plan.hash,input,bindingKey,epoch) { mutableStateOf(false) }
    val session = remember(plan.hash,input,bindingKey,epoch) { UUID.randomUUID().toString() }
    val shellUrl = "$TAVERN_BROWSER_ORIGIN/$session/shell.html"
    val frameUrl = "$TAVERN_BROWSER_ORIGIN/$session/frame.html"
    val gate = remember(session) { TavernBrowserGestureGate() }
    val webRef = remember(session) { arrayOfNulls<WebView>(1) }
    var layout by remember(session) { mutableStateOf<TavernBrowserMessage.Layout?>(null) }
    var active by remember(session) { mutableStateOf(true) }
    DisposableEffect(session) { onDispose { active = false; gate.clear() } }
    val resources by key(session) {
      produceState<Map<String,TavernBrowserResource>?>(null) {
        value = try {
            withContext(Dispatchers.Default) {
                val bootstrap = context.assets.open("tavern-browser/bootstrap.js").bufferedReader().use { it.readText() }
                plan.frame(input,session,interactive,bootstrap)
            }
        } catch(e: CancellationException) { throw e }
        catch(e: Exception) { error = e.message.orEmpty().take(180).ifBlank { "浏览器页面数据不可用" }; null }
      }
    }
    // Re-check plugin permission while the page is active, even before a proposal.
    LaunchedEffect(session,stopped) {
        if (!stopped) while (isActive) {
            if (!permitted()) { stopped=true; error="脚本授权已撤销"; break }
            delay(400)
        }
    }
    LaunchedEffect(session,resources,stopped) {
        if (resources != null && !stopped) {
            delay(12000)
            if (!ready) { error="浏览器未完成加载。可重新打开或使用简化兼容预览。"; stopped=true }
        }
    }
    val windowDp=LocalWindowInfo.current.containerDpSize.height.value
    val cardHeight=TavernMobileViewport.height(windowDp,layout?.height,extended).dp
    Column(modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Text(if (interactive) "互动页面" else "只读页面",
                modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelMedium,
                color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(stopped) TextButton(onClick={result=null;epoch++;stopped=false},enabled=!submitting) {
                Text("重新打开",maxLines=1)
            } else if(layout==null || layout!!.height>cardHeight.value || extended) {
                TextButton(onClick={extended=!extended},enabled=!submitting) { Text(if(extended)"收起" else "展开") }
            }
            Box {
                TextButton(onClick={controlsOpen=true},modifier=Modifier.semantics { contentDescription="互动页面更多操作" }) { Text("⋯") }
                DropdownMenu(expanded=controlsOpen,onDismissRequest={controlsOpen=false}) {
                    DropdownMenuItem(text={Text("重新加载")},enabled=!submitting,onClick={
                        controlsOpen=false;result=null;epoch++;stopped=false
                    })
                    DropdownMenuItem(text={Text("停止页面")},enabled=!stopped&&!submitting,onClick={
                        controlsOpen=false;stopped=true;proposal=null;gate.clear()
                    })
                }
            }
        }
        val local=resources
        if(!stopped && error==null && local!=null) key(session) {
            AndroidView(
                modifier=Modifier.fillMaxWidth().height(cardHeight).testTag("tavern-browser-content")
                    .semantics{contentDescription="酒馆互动内容";stateDescription=if(ready)"已加载" else "正在加载"},
                factory={ ctx ->
                    val holder=FrameLayout(ctx)
                    var web: WebView?=null
                    try {
                        val view=WebView(ctx);web=view;webRef[0]=view
                        holder.addView(view,FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT))
                        view.importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                        view.settings.apply {
                            javaScriptEnabled=true
                            allowFileAccess=false
                            allowContentAccess=false
                            @Suppress("DEPRECATION")
                            allowFileAccessFromFileURLs=false
                            @Suppress("DEPRECATION")
                            allowUniversalAccessFromFileURLs=false
                            blockNetworkLoads=true
                            javaScriptCanOpenWindowsAutomatically=false
                            domStorageEnabled=false
                            setGeolocationEnabled(false)
                            setSupportMultipleWindows(false)
                            @Suppress("DEPRECATION")
                            saveFormData=false
                            mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            mediaPlaybackRequiresUserGesture=true
                            useWideViewPort=true
                            builtInZoomControls=true
                            displayZoomControls=false
                        }
                        view.setDownloadListener { _,_,_,_,_-> }
                        var dx=0f;var dy=0f;var lastY=0f;var moved=false;var downAt=-1L
                        val slop=ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
                        view.setOnTouchListener { v,event ->
                            when(event.actionMasked){
                                MotionEvent.ACTION_DOWN->{
                                    dx=event.x;dy=event.y;lastY=event.y;moved=false
                                    downAt=SystemClock.elapsedRealtime();gate.invalidate()
                                    // Retain taps and horizontal controls. Release vertical drags
                                    // after slop if the actual iframe/nested pane is at its edge.
                                    v.parent?.requestDisallowInterceptTouchEvent(true)
                                }
                                MotionEvent.ACTION_MOVE->{
                                    val totalX=event.x-dx;val totalY=event.y-dy
                                    val stepY=event.y-lastY;lastY=event.y
                                    if(kotlin.math.abs(totalX)>slop||kotlin.math.abs(totalY)>slop){
                                        moved=true;gate.invalidate()
                                        v.parent?.requestDisallowInterceptTouchEvent(TavernMobileViewport.keepTouchInPage(
                                            totalX,totalY,stepY,slop,layout,v::canScrollVertically))
                                    }
                                }
                                MotionEvent.ACTION_POINTER_DOWN->{moved=true;gate.invalidate()}
                                MotionEvent.ACTION_CANCEL->{moved=true;gate.invalidate();v.parent?.requestDisallowInterceptTouchEvent(false)}
                                MotionEvent.ACTION_UP->{
                                    if(TavernMobileViewport.tapEligible(moved,SystemClock.elapsedRealtime()-downAt,
                                            event.x-dx,event.y-dy,slop))gate.arm(SystemClock.elapsedRealtime())
                                    else gate.invalidate()
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                            };false
                        }
                        view.setOnKeyListener { _,key,event ->
                            if(event.action==KeyEvent.ACTION_UP && event.repeatCount==0 &&
                                key in setOf(KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_SPACE))
                                gate.arm(SystemClock.elapsedRealtime())
                            false
                        }
                        view.webViewClient=object:WebViewClient(){
                            override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean =
                                request.isForMainFrame || request.method!="GET" ||
                                    !TavernMobileViewport.isLocalFrameNavigation(request.url.toString(),frameUrl)
                            override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest):WebResourceResponse {
                                if(request.method!="GET"||request.isForMainFrame)return denied()
                                val url=request.url.toString()
                                val prefix="$TAVERN_BROWSER_ORIGIN/$session/"
                                if(!url.startsWith(prefix))return denied()
                                val resource=local[url.removePrefix(prefix)]?:return denied()
                                return serve(resource)
                            }
                            override fun onRenderProcessGone(v:WebView,detail:RenderProcessGoneDetail):Boolean {
                                gate.clear();releaseBrowser(holder,v,true)
                                error="浏览器渲染进程停止";stopped=true;return true
                            }
                        }
                        if(Build.VERSION.SDK_INT>=29)view.setWebViewRenderProcessClient(object:WebViewRenderProcessClient(){
                            override fun onRenderProcessUnresponsive(v:WebView,renderer:WebViewRenderProcess?){
                                // Don't terminate a shared renderer for unrelated cards; remove this view.
                                gate.clear();error="页面无响应，已停止";stopped=true
                            }
                            override fun onRenderProcessResponsive(v:WebView,renderer:WebViewRenderProcess?)=Unit
                        })
                        view.webChromeClient=object:WebChromeClient(){
                            override fun onPermissionRequest(request:PermissionRequest){request.deny()}
                            override fun onGeolocationPermissionsShowPrompt(origin:String?,callback:GeolocationPermissions.Callback?){
                                callback?.invoke(origin,false,false)
                            }
                            override fun onJsPrompt(v:WebView,url:String,message:String,defaultValue:String?,response:JsPromptResult):Boolean {
                                if(url!=shellUrl||message!=PROMPT||!active||!permitted()){response.cancel();return true}
                                response.confirm("")
                                when(val received=TavernBrowserProtocol.parse(defaultValue.orEmpty(),session,interactive)){
                                    TavernBrowserMessage.Ready->ready=true
                                    is TavernBrowserMessage.Layout->{
                                        // Only a bounded sizing/scroll hint. Never arm, consume or renew
                                        // the independent one-use gesture ticket.
                                        val before=layout
                                        if(before==null||kotlin.math.abs(before.height-received.height)>1||
                                            before.canScrollUp!=received.canScrollUp||before.canScrollDown!=received.canScrollDown||
                                            before.activeControl!=received.activeControl)layout=received
                                    }
                                    is TavernBrowserMessage.Notice->if(notices.size<8)notices=notices+received.text
                                    is TavernBrowserMessage.Proposal->{
                                        if(gate.accept(received.sequence,SystemClock.elapsedRealtime())&&proposal==null){
                                            proposal=received
                                        } else if(notices.size<8)notices=notices+"操作未获得原生卡片点击授权；请重载后使用页面内控件。"
                                    }
                                    null->if(notices.size<8)notices=notices+"已拒绝无效页面操作"
                                }
                                return true
                            }
                        }
                        view.loadDataWithBaseURL(shellUrl,tavernBrowserShell(session),"text/html","utf-8",null)
                    }catch(e:Exception){
                        web?.let{releaseBrowser(holder,it)}
                        error="浏览器不可用："+e.message.orEmpty().take(120);stopped=true
                    }
                    holder
                },
                onReset=null,
                onRelease={holder->
                    gate.clear()
                    (holder.getChildAt(0) as? WebView)?.let{releaseBrowser(holder,it)}
                    webRef[0]=null
                },
            )
        } else if(!stopped&&error==null) CircularProgressIndicator()
        val diagnostics=(plan.warnings+notices).distinct()
        if(diagnostics.isNotEmpty()){
            TextButton(onClick={showNotices=!showNotices}){
                Text(if(showNotices)"收起兼容提示" else "查看 ${diagnostics.size} 条兼容提示")
            }
            if(showNotices)diagnostics.take(16).forEach{
                Text(it,style=MaterialTheme.typography.labelSmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
        result?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        proposal?.let{pending->
            Surface(shape=MaterialTheme.shapes.medium,color=MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                    Text("页面操作需要你确认",style=MaterialTheme.typography.titleSmall)
                    val mutation=pending.mutation
                    if(mutation!=null) {
                        val fields=buildList{
                            if(mutation.chat!=null)add("聊天变量")
                            if(mutation.message!=null)add("本楼层变量")
                            if(mutation.statData!=null)add("MVU stat_data")
                            if(mutation.preset!=null)add("当前预设提示词")
                        }
                        Text("修改："+fields.joinToString("、"))
                        // Review the exact bounded transaction, not private HTML or hidden reasoning.
                        var show by remember(pending) { mutableStateOf(false) }
                        var index by remember(pending) { mutableIntStateOf(0) }
                        val reviewed=(pending.review ?: JsonObject(buildMap {
                            mutation.chat?.let{put("chat",it)}
                            mutation.message?.let{put("message",it)}
                            mutation.statData?.let{put("statData",it)}
                            mutation.preset?.let{put("preset",it)}
                        })).toString()
                        val presetChange = mutation.preset
                        presetChange?.let { delta ->
                            val order=(delta["order"] as? JsonArray)?.size
                            val entries=(delta["entries"] as? JsonArray)?.size ?: 0
                            val remove=(delta["remove"] as? JsonArray)?.size ?: 0
                            Text("预设：新增/更新 $entries 项，删除 $remove 项" + (order?.let { "，活动顺序含 $it 项" } ?: ""),style=MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick={show=!show}){Text(if(show)"收起详细内容" else "查看完整变更")}
                        if(show){
                            val chunks=reviewed.chunked(2048)
                            Text(chunks[index],style=MaterialTheme.typography.bodySmall)
                            Row{
                                TextButton(enabled=index>0,onClick={index--}){Text("上一段")}
                                Text("${index+1}/${chunks.size}")
                                TextButton(enabled=index+1<chunks.size,onClick={index++}){Text("下一段")}
                            }
                        }
                    }
                    pending.draft?.let{Text("填入输入框（不发送）：$it")}
                    pending.send?.let{Text("发送下一轮：${it.line}")}
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(modifier=Modifier.weight(1f),enabled=!submitting,onClick={if(!submitting&&proposal===pending){proposal=null;gate.clear();epoch++}}){Text("拒绝并重载")}
                        FilledTonalButton(modifier=Modifier.weight(1f),enabled=!submitting&&!stopped&&active&&permitted(),onClick={
                            if(proposal!==pending||submitting||stopped||!active||!permitted())return@FilledTonalButton
                            submitting=true
                            scope.launch {
                                val outcome = try {
                                    if (active && !stopped && proposal===pending && permitted()) dispatch(pending) else TavernPageSubmitOutcome.REJECTED
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                                if(active && proposal===pending){
                                    proposal=null;gate.clear();submitting=false
                                    result=when {
                                        outcome == null -> "结果未知，请先核对已保存状态和队列"
                                        outcome.accepted && pending.mutation==null && pending.draft!=null -> "已填入输入框"
                                        else -> outcome.feedback
                                    }
                                    if(outcome?.accepted != true || pending.send!=null || !permitted())stopped=true
                                    else if(pending.mutation!=null){
                                        // A durable state change needs fresh authoritative data.
                                        // Remount the same page; do not strand it behind a Stop state.
                                        epoch++;stopped=false
                                    }else{
                                        // Draft-only proposals do not mutate the page snapshot. Keep
                                        // the current DOM/folds/scroll state for the next genuine click.
                                        webRef[0]?.evaluateJavascript("window.xuyanDraftAccepted(${pending.sequence})",null)
                                    }
                                }
                            }
                        }){Text(if(submitting)"正在确认…" else if(pending.send!=null)"确认发送" else "确认操作")}
                    }
                }
            }
        }
    }
}
