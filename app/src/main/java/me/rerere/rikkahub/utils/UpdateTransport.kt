package me.rerere.rikkahub.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class UpdateRoute(val label: String) {
    DIRECT("GitHub 直连"),
    MIRROR("gh-proxy.org（第三方镜像）"),
}

internal enum class UpdateFailureKind(val label: String) {
    DNS("DNS 解析失败"),
    TIMEOUT("连接或读取超时"),
    TLS("TLS 安全连接失败"),
    NETWORK("网络连接中断或不可达"),
    HTTP("服务器返回 HTTP 错误"),
    METADATA("更新数据无效或超过限制"),
    REDIRECT("拒绝不安全的下载重定向"),
    VERIFICATION("APK 校验失败"),
    STORAGE("无法保存下载文件"),
    CHANGED("更新来源或发布数据已改变"),
    MIRROR_NO_MATCH("镜像未返回匹配的新版本，可能尚未同步"),
}

internal class UpdateFailure(
    val kind: UpdateFailureKind,
    val httpCode: Int? = null,
    val directFailure: UpdateFailure? = null,
    val mirrorAttempted: Boolean = false,
) : IllegalStateException() {
    private fun detail(): String = if (kind == UpdateFailureKind.HTTP && httpCode != null)
        "${kind.label}（$httpCode）" else kind.label

    override val message: String
        get() = if (directFailure != null && mirrorAttempted)
            "GitHub 直连：${directFailure.detail()}；第三方镜像：${detail()}。"
        else "GitHub 直连：${detail()}。"
}

internal fun updateFailureMessage(error: Throwable, fallback: String): String =
    (error as? UpdateFailure)?.message ?: fallback

internal fun classifyUpdateNetworkFailure(error: IOException): UpdateFailure =
    UpdateFailure(when (error) {
        is UnknownHostException -> UpdateFailureKind.DNS
        is SSLException -> UpdateFailureKind.TLS
        is InterruptedIOException -> UpdateFailureKind.TIMEOUT
        else -> UpdateFailureKind.NETWORK
    })

/** No private or custom source is eligible, even if its direct request happens to be anonymous. */
internal fun canUseUpdateMirror(config: UpdatePreferences, token: String?): Boolean =
    config.authorized && config.usePublicMirror && config.publicRepository == XUYAN_PUBLIC_REPOSITORY && token == null

/** Only exact, validated official-public HTTPS endpoints; construct clean headers, never clone outgoing credentials. */
internal fun officialMirrorRequest(direct: Request): Request {
    val url = direct.url
    require(direct.method == "GET" && url.scheme == "https" && url.port == 443 &&
        url.username.isEmpty() && url.password.isEmpty() && url.fragment == null)
    require(direct.header("Authorization") == null && direct.header("Proxy-Authorization") == null)
    val metadata = url.host == "api.github.com" &&
        url.encodedPath == "/repos/$XUYAN_PUBLIC_REPOSITORY/releases" &&
        url.encodedQuery?.matches(Regex("per_page=50&page=[1-5]")) == true
    val asset = url.host == "github.com" && url.encodedQuery == null &&
        matchesOfficialPublicAssetPath(url.encodedPath)
    require(metadata || asset)
    return Request.Builder().url("https://gh-proxy.org/$url")
        .apply {
            if (metadata) header("Accept", "application/vnd.github+json")
            header("User-Agent", "Xuyan RP Play")
        }.get().build()
}

/** Testable bounded policy: fallback is attempted exactly once and never for integrity/security/local failures. */
internal data class RoutedUpdate<T>(val value: T, val route: UpdateRoute, val directFailure: UpdateFailure? = null)

internal suspend fun <T> withUpdateFallback(
    eligible: Boolean,
    metadata: Boolean,
    operation: suspend (UpdateRoute) -> T,
): RoutedUpdate<T> {
    try {
        return RoutedUpdate(operation(UpdateRoute.DIRECT), UpdateRoute.DIRECT)
    } catch (e: CancellationException) {
        throw e
    } catch (direct: UpdateFailure) {
        currentCoroutineContext().ensureActive()
        val transport = direct.kind in setOf(UpdateFailureKind.DNS, UpdateFailureKind.TIMEOUT,
            UpdateFailureKind.TLS, UpdateFailureKind.NETWORK, UpdateFailureKind.HTTP)
        if (!eligible || !(transport || metadata && direct.kind == UpdateFailureKind.METADATA)) throw direct
        try {
            return RoutedUpdate(operation(UpdateRoute.MIRROR), UpdateRoute.MIRROR, direct)
        } catch (e: CancellationException) {
            throw e
        } catch (mirror: UpdateFailure) {
            throw UpdateFailure(mirror.kind, mirror.httpCode, direct, mirrorAttempted = true)
        }
    }
}

/** Consume the complete body on the OkHttp worker and cancel its socket even during streaming. */
internal suspend fun <T> Call.consumeUpdateResponse(consume: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(classifyUpdateNetworkFailure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!continuation.isActive) return
                    try {
                        val result = consume(response)
                        if (continuation.isActive) continuation.resume(result)
                    } catch (e: IOException) {
                        if (continuation.isActive) continuation.resumeWithException(classifyUpdateNetworkFailure(e))
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }
                }
            }
        })
    }

internal fun checkUpdateHttp(response: Response) {
    if (!response.isSuccessful) throw UpdateFailure(UpdateFailureKind.HTTP, response.code)
}
