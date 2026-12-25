package me.rerere.rikkahub.ui.pages.chat

import android.annotation.SuppressLint
import android.os.SystemClock
import android.util.Base64
import android.view.MotionEvent
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.rerere.rikkahub.data.rp.StAction
import me.rerere.rikkahub.data.rp.parseStAction

internal data class InteractiveStory(val submit: ((StAction) -> Boolean)?)
internal val LocalInteractiveStory = staticCompositionLocalOf<InteractiveStory?> { null }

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
    Column(modifier.fillMaxWidth()) {
        if (show && !error) key(code) {
            AndroidView(
                modifier = Modifier.fillMaxWidth().height(360.dp),
                factory = { context ->
                    WebView(context).apply {
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.blockNetworkLoads = true
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.domStorageEnabled = false
                        settings.javaScriptEnabled = true
                        settings.setGeolocationEnabled(false)
                        var lastTap = -1L
                        var pending: StAction.Send? = null
                        setOnTouchListener { _, event ->
                            if (event.actionMasked == MotionEvent.ACTION_DOWN) lastTap = -1L
                            if (event.actionMasked == MotionEvent.ACTION_UP) {
                                lastTap = SystemClock.elapsedRealtime()
                                pending = null
                            }
                            false
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.isForMainFrame || request.url.toString() != "about:srcdoc"
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) =
                                WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                error = true
                                return true
                            }
                        }
                        webChromeClient = object : WebChromeClient() {
                            override fun onJsPrompt(view: WebView, url: String, message: String,
                                defaultValue: String?, result: JsPromptResult): Boolean {
                                result.confirm("")
                                if (sent || submit == null || message != "story" || lastTap < 0 ||
                                    SystemClock.elapsedRealtime() - lastTap !in 0L..2500L) return true
                                when (val action = parseStAction(defaultValue.orEmpty())) {
                                    is StAction.Draft -> {
                                        pending = null
                                        lastTap = -1L
                                        submit?.invoke(action)
                                    }
                                    is StAction.Send -> pending = action
                                    StAction.Trigger -> pending?.let {
                                        pending = null
                                        lastTap = -1L
                                        sent = submit?.invoke(it) == true
                                    }
                                    null -> pending = null
                                }
                                return true
                            }
                        }
                        loadDataWithBaseURL("https://rp.invalid/", shell(code), "text/html", "utf-8", null)
                    }
                },
                onReset = null,
                onRelease = { view ->
                    view.stopLoading()
                    view.webChromeClient = null
                    view.destroy()
                },
            )
        } else {
            Text(code, style = MaterialTheme.typography.bodySmall)
        }
        if (sent) Text("已选定剧情走向", style = MaterialTheme.typography.labelMedium)
        if (!error) TextButton(onClick = { show = !show }) { Text(if (show) "查看原文" else "互动预览") }
    }
}
