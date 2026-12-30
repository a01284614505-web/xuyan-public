package me.rerere.rikkahub.ui.pages.chat

import android.graphics.Canvas
import android.view.ViewGroup
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.rerere.rikkahub.data.rp.RpStaticBeauty
import me.rerere.rikkahub.data.rp.TavernMobileViewport
import me.rerere.rikkahub.data.rp.TavernBrowserMessage
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import java.util.Locale

internal val LocalStaticRpBeauty = staticCompositionLocalOf { false }
internal val LocalDirectRpMarkup = staticCompositionLocalOf { false }

@Composable
internal fun RpDirectMarkupCard(code: String, modifier: Modifier = Modifier) {
    val encoded = remember(code) { runCatching { RpStaticBeauty.encodeDirect(code) }.getOrNull() }
    if (encoded != null) RpStaticBeautyCard(encoded, modifier)
    else Text("静态 HTML/SVG 预览超限；原消息仍保留。", modifier, style = MaterialTheme.typography.bodySmall)
}

private fun Int.cssRgb() = String.format(Locale.ROOT, "#%06x", this and 0xffffff)

/**
 * The renderer-gone callback must remove and clear the affected WebView immediately.
 * The FrameLayout, rather than Compose itself, owns it so it can do that synchronously.
 * Later normal Compose disposal sees an empty holder and cannot reuse or destroy it twice.
 */
private fun releaseBeautyWebView(holder: FrameLayout, view: WebView, rendererGone: Boolean) {
    if (view.parent !== holder) return
    holder.removeView(view)
    // The renderer is unusable after onRenderProcessGone; never call stopLoading on it.
    if (!rendererGone) runCatching { view.stopLoading() }
    runCatching { view.destroy() }
}

/** Independent read-only WebView; no existing interactive/HTML-preview bridge is installed. */
@Composable
@Suppress("DEPRECATION") // Explicitly deny legacy file-origin capabilities on older Android.
internal fun RpStaticBeautyCard(encoded: String, modifier: Modifier = Modifier) {
    var full by remember(encoded) { mutableStateOf(false) }
    var expanded by remember(encoded) { mutableStateOf(false) }
    var contentHeight by remember(encoded) { mutableIntStateOf(84) }
    val window=LocalWindowInfo.current.containerDpSize.height.value
    val height=TavernMobileViewport.height(window,contentHeight,expanded)
    Column(modifier.fillMaxWidth()) {
        if (!full) RpStaticBeautyBody(encoded,Modifier.fillMaxWidth().height(height.dp),false,
            onHeight={contentHeight=it})
        // Compact badges/cards don't get an unnecessary permanent Expand button.
        if(contentHeight>height||expanded){
            androidx.compose.foundation.layout.Row{
                TextButton(onClick={expanded=!expanded}){Text(if(expanded)"收起" else "展开阅读")}
                if(expanded&&contentHeight>height)TextButton(onClick={full=true}){Text("全屏")}
            }
        }
    }
    if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(0.95f), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxSize().padding(8.dp)) {
                TextButton(onClick = { full = false }) { Text("关闭展开预览") }
                RpStaticBeautyBody(encoded, Modifier.fillMaxWidth().weight(1f), true)
            }
        }
    }
}

@Composable
@Suppress("DEPRECATION")
private fun RpStaticBeautyBody(encoded: String, modifier: Modifier, full: Boolean, onHeight: (Int)->Unit = {}) {
    val dark = LocalDarkMode.current
    val colors = MaterialTheme.colorScheme
    val foreground = colors.onSurface.toArgb().cssRgb()
    val background = colors.surface.toArgb().cssRgb()
    val fragment = remember(encoded) { runCatching { RpStaticBeauty.decode(encoded) }.getOrNull() }
    val document = remember(fragment, foreground, background, dark) {
        fragment?.let { runCatching { RpStaticBeauty.document(it, foreground, background, dark) }.getOrNull() }
    }
    var error by remember(document) { mutableStateOf(false) }
    val reportHeight by rememberUpdatedState(onHeight)
    if (document == null || error) {
        Column(modifier.fillMaxWidth()) {
            Text("排版无法预览；可到 RP 设置 → 美化 暂停显示，查看原消息。", style = MaterialTheme.typography.bodySmall)
        }
        return
    }
    key(document) {
        AndroidView(
            modifier = if (full) modifier.fillMaxSize() else modifier.fillMaxWidth(),
            factory = { context ->
                val holder = FrameLayout(context)
                fun releaseFailedCreation() {
                    (holder.getChildAt(0) as? WebView)?.let { releaseBeautyWebView(holder, it, rendererGone = false) }
                    error = true
                }
                try {
                    val view = object : WebView(context) {
                        private var lastReported = 0
                        override fun onDraw(canvas: Canvas) {
                            super.onDraw(canvas)
                            // Native details expansion triggers redraw; CSS px corresponds
                            // to dp for the width=device-width viewport. Longer cards scroll.
                            val measured = contentHeight.coerceIn(1, 100000)
                            if (contentHeight > 0 && measured != lastReported) {
                                lastReported = measured
                                post { if (isAttachedToWindow && parent === holder) reportHeight(measured) }
                            }
                        }
                    }
                    holder.addView(view, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
                    ))
                    view.apply {
                        setBackgroundColor(colors.surface.toArgb())
                        settings.javaScriptEnabled = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.allowFileAccessFromFileURLs = false
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.blockNetworkLoads = true
                        settings.loadsImagesAutomatically = true // Only validated local raster data is retained; network remains denied.
                        settings.domStorageEnabled = false
                        settings.setGeolocationEnabled(false)
                        settings.setSupportMultipleWindows(false)
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        isVerticalScrollBarEnabled = true
                        var x=0f;var y=0f;var lastY=0f
                        val slop=ViewConfiguration.get(context).scaledTouchSlop.toFloat()
                        setOnTouchListener{v,event->
                            when(event.actionMasked){
                                MotionEvent.ACTION_DOWN->{x=event.x;y=event.y;lastY=event.y;v.parent?.requestDisallowInterceptTouchEvent(true)}
                                MotionEvent.ACTION_MOVE->{
                                    val step=event.y-lastY;lastY=event.y
                                    val scroll=TavernBrowserMessage.Layout(contentHeight.coerceAtLeast(1),canScrollVertically(-1),canScrollVertically(1),false)
                                    v.parent?.requestDisallowInterceptTouchEvent(TavernMobileViewport.keepTouchInPage(event.x-x,event.y-y,step,slop,scroll,v::canScrollVertically))
                                }
                                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->v.parent?.requestDisallowInterceptTouchEvent(false)
                            }
                            false
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                                if (RpStaticBeauty.isAllowedInlineRaster(request.url.toString())) null
                                else WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                                releaseBeautyWebView(holder, view, rendererGone = true)
                                error = true
                                return true
                            }
                        }
                        loadDataWithBaseURL("https://rp-beauty.invalid/", document, "text/html", "utf-8", null)
                    }
                } catch (_: RuntimeException) {
                    // On older/custom Android devices WebView may not be installed or enabled.
                    // Preserve the conversation and fall back to the existing native notice.
                    releaseFailedCreation()
                } catch (_: LinkageError) {
                    releaseFailedCreation()
                }
                holder
            },
            onReset = null,
            onRelease = { holder ->
                (holder.getChildAt(0) as? WebView)?.let { releaseBeautyWebView(holder, it, rendererGone = false) }
            },
        )
    }
}
