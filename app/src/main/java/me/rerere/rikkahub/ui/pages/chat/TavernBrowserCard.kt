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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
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
    onProposal: suspend (TavernBrowserMessage.Proposal) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val permitted by rememberUpdatedState(permit)
    val dispatch by rememberUpdatedState(onProposal)
    val scope = rememberCoroutineScope()
    var epoch by remember(plan.hash, input) { mutableIntStateOf(0) }
    var stopped by remember(plan.hash, input) { mutableStateOf(false) }
    var extended by remember { mutableStateOf(false) }
    var error by remember(plan.hash,input,epoch) { mutableStateOf<String?>(null) }
    var notices by remember(plan.hash,input,epoch) { mutableStateOf<List<String>>(emptyList()) }
    var proposal by remember(plan.hash,input,epoch) { mutableStateOf<TavernBrowserMessage.Proposal?>(null) }
    var submitting by remember(plan.hash,input,epoch) { mutableStateOf(false) }
    var result by remember(plan.hash,input,epoch) { mutableStateOf<String?>(null) }
    var ready by remember(plan.hash,input,epoch) { mutableStateOf(false) }
    val session = remember(plan.hash,input,epoch) { UUID.randomUUID().toString() }
    val shellUrl = "$TAVERN_BROWSER_ORIGIN/$session/shell.html"
    val frameUrl = "$TAVERN_BROWSER_ORIGIN/$session/frame.html"
    val gate = remember(session) { TavernBrowserGestureGate() }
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
    val maxHeight=LocalWindowInfo.current.containerDpSize.height.times(0.78f).coerceAtLeast(180.dp)
    Column(modifier.fillMaxWidth(), verticalArrangement=Arrangement.spacedBy(6.dp)) {
        Text(if (interactive) "浏览器互动 · 本地隔离 DOM" else "浏览器预览 · 无状态写入或发送",
            style=MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            TextButton(onClick={stopped=true;proposal=null;gate.clear()},enabled=!stopped&&!submitting) { Text("停止页面") }
            TextButton(onClick={epoch++;stopped=false},enabled=!submitting) { Text("重载") }
            TextButton(onClick={extended=!extended},enabled=!stopped) { Text(if(extended)"收起" else "展开") }
        }
        val local=resources
        if(!stopped && error==null && local!=null) key(session) {
            AndroidView(
                modifier=Modifier.fillMaxWidth().height(if(extended) maxHeight else minOf(380.dp,maxHeight)),
                factory={ ctx ->
                    val holder=FrameLayout(ctx)
                    var web: WebView?=null
                    try {
                        val view=WebView(ctx);web=view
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
                        }
                        view.setDownloadListener { _,_,_,_,_-> }
                        var dx=0f;var dy=0f;var moved=false
                        val slop=ViewConfiguration.get(ctx).scaledTouchSlop
                        view.setOnTouchListener { v,event ->
                            when(event.actionMasked){
                                MotionEvent.ACTION_DOWN->{dx=event.x;dy=event.y;moved=false;gate.invalidate();v.parent?.requestDisallowInterceptTouchEvent(true)}
                                MotionEvent.ACTION_MOVE->{if(kotlin.math.abs(event.x-dx)>slop||kotlin.math.abs(event.y-dy)>slop)moved=true}
                                MotionEvent.ACTION_POINTER_DOWN,MotionEvent.ACTION_CANCEL->{moved=true;gate.invalidate();v.parent?.requestDisallowInterceptTouchEvent(false)}
                                MotionEvent.ACTION_UP->{
                                    if(!moved&&kotlin.math.abs(event.x-dx)<=slop&&kotlin.math.abs(event.y-dy)<=slop)
                                        gate.arm(SystemClock.elapsedRealtime())
                                    else gate.invalidate()
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                            };false
                        }
                        view.setOnKeyListener { _,key,event ->
                            if(event.action==KeyEvent.ACTION_UP && key in setOf(KeyEvent.KEYCODE_ENTER,KeyEvent.KEYCODE_DPAD_CENTER,KeyEvent.KEYCODE_SPACE))
                                gate.arm(SystemClock.elapsedRealtime())
                            false
                        }
                        view.webViewClient=object:WebViewClient(){
                            override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean =
                                request.isForMainFrame || request.url.toString()!=frameUrl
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
                },
            )
        } else if(!stopped&&error==null) CircularProgressIndicator()
        plan.warnings.take(8).forEach{Text(it,style=MaterialTheme.typography.labelSmall)}
        notices.take(8).forEach{Text(it,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.error)}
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
                        }
                        Text("修改："+fields.joinToString("、"))
                        // Review the exact bounded transaction, not private HTML or hidden reasoning.
                        var show by remember(pending) { mutableStateOf(false) }
                        var index by remember(pending) { mutableIntStateOf(0) }
                        val reviewed=JsonObject(buildMap {
                            mutation.chat?.let{put("chat",it)}
                            mutation.message?.let{put("message",it)}
                            mutation.statData?.let{put("statData",it)}
                        }).toString()
                        TextButton(onClick={show=!show}){Text(if(show)"收起变量内容" else "查看完整变量变更")}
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
                        TextButton(enabled=!submitting,onClick={proposal=null;gate.clear();epoch++}){Text("拒绝并重载")}
                        FilledTonalButton(enabled=!submitting&&!stopped&&active&&permitted(),onClick={
                            if(proposal!==pending||submitting||!active||!permitted())return@FilledTonalButton
                            submitting=true
                            scope.launch {
                                val accepted=try{active&&permitted()&&dispatch(pending)}
                                    catch(e:CancellationException){throw e}
                                    catch(_:Exception){false}
                                if(active){
                                    proposal=null;gate.clear();submitting=false
                                    result=if(accepted)"操作已提交" else "当前楼层、脚本权限或变量已变化，未提交"
                                    stopped=true
                                }
                            }
                        }){Text(if(submitting)"正在确认…" else if(pending.send!=null)"确认发送" else "确认操作")}
                    }
                }
            }
        }
    }
}
