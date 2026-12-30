package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.rerere.rikkahub.data.rp.StAction
import me.rerere.rikkahub.data.rp.StoryTap
import me.rerere.rikkahub.data.rp.parseStAction

internal data class InteractiveStory(val submit: ((StAction) -> Boolean)?,
    val openBrowserPage: ((String) -> Unit)? = null, val useHelper: Boolean = false)
internal val LocalInteractiveStory = staticCompositionLocalOf<InteractiveStory?> { null }

/** Only original, completed fences reach this selector; sanitized display rules never do. */
@Composable
internal fun RpOriginalHtmlCard(code: String, story: InteractiveStory?, direct: Boolean, modifier: Modifier) {
    var legacy by remember(code) { mutableStateOf(false) }
    var showSource by remember(code) { mutableStateOf(false) }
    var sourcePage by remember(code) { mutableIntStateOf(0) }
    Column(modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(3.dp)) {
        if (legacy && story!=null && !story.useHelper && story.openBrowserPage==null) {
            RpInteractive(code,story,Modifier.fillMaxWidth())
        } else {
            // Never fall through to the generic code WebView for an RP active template.
            // The static copy is sanitized; the one full Helper page opens only after
            // explicit per-source review through the shared floor panel.
            if(direct)RpDirectMarkupCard(code,Modifier.fillMaxWidth())
            else Text("互动 HTML · 未运行",style=MaterialTheme.typography.labelSmall)
            val open=story?.openBrowserPage
            Row(Modifier.fillMaxWidth()){
                if(open!=null)FilledTonalButton(modifier=Modifier.weight(1f),onClick={open(code)}){
                    Text("打开互动页面")
                }else if(story!=null&&!story.useHelper)TextButton(modifier=Modifier.weight(1f),onClick={legacy=true}){
                    Text("简化隔离预览")
                }
                TextButton(modifier=Modifier.weight(1f),onClick={showSource=!showSource}){
                    Text(if(showSource)"收起源码" else "查看源码")
                }
            }
            if(showSource){
                val count=cardContentPageCount(code)
                if(count>1)Row(Modifier.fillMaxWidth()){
                    TextButton(onClick={sourcePage--},enabled=sourcePage>0){Text("上一段")}
                    Spacer(Modifier.weight(1f));Text((sourcePage+1).toString()+"/"+count);Spacer(Modifier.weight(1f))
                    TextButton(onClick={sourcePage++},enabled=sourcePage+1<count){Text("下一段")}
                }
                Text(cardContentPage(code,sourcePage),style=MaterialTheme.typography.bodySmall)
            }
        }
        if(legacy)TextButton(onClick={legacy=false}){Text("关闭预览")}
    }
}

/** No web content or slash command bridge. A user gesture is the only submission site. */
@Composable
internal fun NativeStoryChoices(options: List<String>, active: Boolean, source: kotlin.uuid.Uuid, send: (String) -> Boolean) {
    val tap = remember(source, options, active) { StoryTap(options) }
    var sent by remember(source, options, active) { mutableStateOf(false) }
    if (!active || sent) {
        Text(options.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
        return
    }
    Text(stringResource(R.string.rp_native_send), style = MaterialTheme.typography.titleSmall)
    options.forEach { option ->
        FilledTonalButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = { if (!sent) sent = tap.select(option, send) },
        ) { Text(option, Modifier.fillMaxWidth()) }
    }
}

// Only the outer shell can request a native action. The inner document has an opaque
// origin, no same-origin grant, navigation permission, Android objects or network access.
private fun shell(html: String): String {
    val payload = Base64.encodeToString(html.toByteArray(), Base64.NO_WRAP)
    return """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src data: blob:; font-src data:; frame-src 'self' about:; form-action 'none'; base-uri 'none'">
<style>html,body,iframe{margin:0;width:100%;height:100%;border:0;display:block}</style>
<iframe sandbox="allow-scripts" referrerpolicy="no-referrer"></iframe>
<script>
const frame=document.querySelector('iframe');
window.addEventListener('message',e=>{
 if(e.source!==frame.contentWindow||typeof e.data!=='string'||e.data.length>4200)return;
 if(e.data.startsWith('story:'))window.prompt('story',e.data.slice(6));
});
const api=()=>{let active=0;
 document.addEventListener('click',event=>{if(event.isTrusted)active=performance.now()+2200;},true);
 window.STscript=async command=>{
  if(!active||performance.now()>active||typeof command!=='string')return '';
  parent.postMessage('story:'+command,'*');return '';
 };
 window.triggerSlash=window.STscript;
};
frame.srcdoc='<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1"><script>('+api.toString()+')()<\/script>'+
 new TextDecoder().decode(Uint8Array.from(atob('$payload'),c=>c.charCodeAt(0)));
</script>"""
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
internal fun RpInteractive(code: String, story: InteractiveStory, modifier: Modifier) {
    val submit by rememberUpdatedState(story.submit)
    var show by remember(code) { mutableStateOf(true) }
    var sent by remember(code) { mutableStateOf(false) }
    var error by remember(code) { mutableStateOf(false) }
    var extended by remember(code) { mutableStateOf(false) }
    var feedback by remember(code) { mutableStateOf("") }
    val maxHeight = (LocalWindowInfo.current.containerDpSize.height * 0.76f).coerceAtLeast(240.dp)
    Column(modifier.fillMaxWidth()) {
        Text(if (submit == null) "隔离互动 · 仅预览，当前不能提交剧情"
            else "隔离互动 · 本地脚本，点选可提交剧情", style = MaterialTheme.typography.labelSmall)
        if (show && !error) key(code) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(if (extended) maxHeight else minOf(360.dp, maxHeight)),
                factory = { context ->
                    val holder = FrameLayout(context)
                    val webView = WebView(context)
                    holder.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    webView.apply {
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.blockNetworkLoads = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.domStorageEnabled = false
                        settings.javaScriptEnabled = true
                        settings.setGeolocationEnabled(false)
                        var lastTap = -1L
                        var pending: StAction.Send? = null
                        var downX = 0f
                        var downY = 0f
                        var previousY = 0f
                        var moved = false
                        val slop = ViewConfiguration.get(context).scaledTouchSlop
                        setOnTouchListener { v, event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = event.x; downY = event.y; previousY = event.y
                                    moved = false; lastTap = -1L; pending = null
                                    if (v.canScrollVertically(-1) || v.canScrollVertically(1)) {
                                        v.parent?.requestDisallowInterceptTouchEvent(true)
                                    }
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop) moved = true
                                    val direction = if (event.y < previousY) 1 else -1
                                    previousY = event.y
                                    if (moved) v.parent?.requestDisallowInterceptTouchEvent(v.canScrollVertically(direction))
                                }
                                MotionEvent.ACTION_POINTER_DOWN -> { moved = true; lastTap = -1L; pending = null }
                                MotionEvent.ACTION_UP -> {
                                    val releasedOutsideSlop = kotlin.math.abs(event.x - downX) > slop ||
                                        kotlin.math.abs(event.y - downY) > slop
                                    lastTap = if (moved || releasedOutsideSlop) -1L else SystemClock.elapsedRealtime()
                                    pending = null
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                                MotionEvent.ACTION_CANCEL -> {
                                    moved = true; lastTap = -1L; pending = null
                                    v.parent?.requestDisallowInterceptTouchEvent(false)
                                }
                            }
                            false
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.isForMainFrame || request.url.toString() != "about:srcdoc"
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                                WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                if (view.parent === holder) {
                                    holder.removeView(view)
                                    runCatching { view.destroy() }
                                }
                                error = true
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onJsPrompt(view: WebView, url: String, message: String,
                                defaultValue: String?, result: JsPromptResult): Boolean {
                                result.confirm("")
                                if (sent || submit == null || url != "https://rp.invalid/" || message != "story" || lastTap < 0 ||
                                    SystemClock.elapsedRealtime() - lastTap !in 0L..2500L) return true
                                when (val action = parseStAction(defaultValue.orEmpty())) {
                                    is StAction.Draft -> {
                                        pending = null
                                        lastTap = -1L
                                        feedback = if (submit?.invoke(action) == true) "已填入输入框" else "当前无法填入输入框"
                                    }
                                    is StAction.Send -> {
                                        pending = action
                                        feedback = "等待同一次点击的续写指令"
                                    }
                                    StAction.Trigger -> pending?.let {
                                        pending = null
                                        lastTap = -1L
                                        sent = submit?.invoke(it) == true
                                        if (!sent) feedback = "当前剧情已变化，未提交"
                                    }
                                    null -> {
                                        pending = null
                                        feedback = "不支持此指令；请使用原生剧情选项或输入框"
                                    }
                                }
                                return true
                            }
                        }
                        loadDataWithBaseURL("https://rp.invalid/", shell(code), "text/html", "utf-8", null)
                    }
                    holder
                },
                onReset = null,
                onRelease = { holder ->
                    (holder.getChildAt(0) as? WebView)?.let { view ->
                        holder.removeView(view)
                        runCatching { view.stopLoading() }
                        view.webChromeClient = null
                        runCatching { view.destroy() }
                    }
                },
            )
        } else {
            Text(code, style = MaterialTheme.typography.bodySmall)
        }
        if (sent) Text("已选定剧情走向", style = MaterialTheme.typography.labelMedium)
        if (feedback.isNotEmpty()) Text(feedback, style = MaterialTheme.typography.bodySmall)
        if (!error) Row {
            TextButton(onClick = { show = !show }) { Text(if (show) "查看原文" else "互动预览") }
            if (show) TextButton(onClick = { extended = !extended }) { Text(if (extended) "收起" else "展开阅读") }
        }
    }
}
