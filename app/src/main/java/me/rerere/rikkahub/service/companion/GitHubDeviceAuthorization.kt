package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * GitHub App device authorization for a mobile client. The client ID is public, but
 * credentials and device code must never leave the app except via GitHub's fixed endpoints.
 */
internal data class GitHubDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Long,
) {
    override fun toString() = "GitHubDeviceCode(<redacted>)"
    companion object {
        const val VERIFICATION_URL = "https://github.com/login/device"
    }
}

internal data class GitHubOAuthToken(
    val accessToken: String,
    val accessExpiresAt: Long,
    val refreshToken: String?,
    val refreshExpiresAt: Long = 0L,
) {
    override fun toString() = "GitHubOAuthToken(<redacted>)"
}

internal enum class GitHubDeviceFailure {
    BAD_CLIENT, DISABLED, NETWORK, DENIED, EXPIRED, INVALID_RESPONSE, UNSUPPORTED_CREDENTIAL
}

internal class GitHubDeviceException(val reason: GitHubDeviceFailure) : RuntimeException(reason.name)

internal fun validGitHubAppClientId(raw: String) = raw.length in 10..120 &&
    raw.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

private val deviceClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
    .callTimeout(20, TimeUnit.SECONDS).build()

internal class GitHubDeviceClient(
    private val client: OkHttpClient = deviceClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private fun failed(reason: GitHubDeviceFailure): Nothing = throw GitHubDeviceException(reason)

    suspend fun start(clientId: String): GitHubDeviceCode {
        if (!validGitHubAppClientId(clientId)) failed(GitHubDeviceFailure.BAD_CLIENT)
        // Request only credential expiration, not the broad OAuth "repo" scope.
        val body = post("/login/device/code", mapOf("client_id" to clientId, "scope" to "offline_access"))
        body.error()?.let { reject(it) }
        val code = body.text("device_code")
        val user = body.text("user_code")
        val expiry = body.seconds("expires_in")
        val interval = body.seconds("interval")
        if (body.text("verification_uri") != GitHubDeviceCode.VERIFICATION_URL ||
            code.length !in 8..1024 || code.any { it.isWhitespace() || it.isISOControl() } ||
            user.length !in 4..64 || user.any { !(it.isLetterOrDigit() || it == '-') } ||
            expiry !in 1..900 || interval !in 1..300
        ) failed(GitHubDeviceFailure.INVALID_RESPONSE)
        return GitHubDeviceCode(code, user, expiry, interval.coerceAtLeast(5))
    }

    suspend fun await(clientId: String, code: GitHubDeviceCode): GitHubOAuthToken {
        if (!validGitHubAppClientId(clientId)) failed(GitHubDeviceFailure.BAD_CLIENT)
        val deadline = now() + code.expiresInSeconds * 1000
        var interval = code.intervalSeconds
        while (now() < deadline) {
            sleep(minOf(interval * 1000, deadline - now()).coerceAtLeast(0L))
            if (now() >= deadline) break
            val response = post("/login/oauth/access_token", mapOf(
                "client_id" to clientId, "device_code" to code.deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            ))
            when (val error = response.error()) {
                "authorization_pending" -> continue
                "slow_down" -> {
                    interval = maxOf(interval + 5, response.seconds("interval")).coerceAtMost(900)
                    continue
                }
                null -> {
                    if (now() >= deadline) failed(GitHubDeviceFailure.EXPIRED)
                    return parseToken(response)
                }
                else -> reject(error)
            }
        }
        failed(GitHubDeviceFailure.EXPIRED)
    }

    suspend fun refresh(clientId: String, refreshToken: String): GitHubOAuthToken {
        if (!validGitHubAppClientId(clientId) || !safeToken(refreshToken, "ghr_")) failed(GitHubDeviceFailure.BAD_CLIENT)
        val body = post("/login/oauth/access_token", mapOf(
            "client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refreshToken,
        ))
        body.error()?.let { reject(it) }
        return parseToken(body)
    }

    private fun parseToken(body: JsonObject): GitHubOAuthToken {
        val access = body.text("access_token")
        // Accept only GitHub App user access tokens, not conventional OAuth repo-wide grants.
        if (!safeToken(access, "ghu_") || body.text("scope").isNotBlank() ||
            !body.text("token_type").equals("bearer", ignoreCase = true))
            failed(GitHubDeviceFailure.UNSUPPORTED_CREDENTIAL)
        val expires = body.seconds("expires_in")
        val refresh = body.text("refresh_token")
        val refreshExpires = body.seconds("refresh_token_expires_in")
        if (expires !in 1..86400 || !safeToken(refresh, "ghr_") || refreshExpires !in 1..32_000_000)
            failed(GitHubDeviceFailure.INVALID_RESPONSE)
        val time = now()
        return GitHubOAuthToken(access, time + expires * 1000, refresh, time + refreshExpires * 1000)
    }

    private fun safeToken(token: String, prefix: String) = token.startsWith(prefix) &&
        token.length in 20..1024 && token.none { it.isWhitespace() || it.isISOControl() }

    private fun reject(error: String): Nothing = failed(when (error) {
        "device_flow_disabled" -> GitHubDeviceFailure.DISABLED
        "incorrect_client_credentials", "incorrect_client_id" -> GitHubDeviceFailure.BAD_CLIENT
        "access_denied" -> GitHubDeviceFailure.DENIED
        "expired_token", "token_expired", "bad_verification_code", "incorrect_device_code", "bad_refresh_token" ->
            GitHubDeviceFailure.EXPIRED
        else -> GitHubDeviceFailure.INVALID_RESPONSE
    })

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.seconds(key: String) = (get(key) as? JsonPrimitive)?.longOrNull ?: 0L
    private fun JsonObject.error() = text("error").takeIf(String::isNotBlank)

    private suspend fun post(path: String, fields: Map<String, String>): JsonObject {
        require(path == "/login/device/code" || path == "/login/oauth/access_token")
        val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
        val request = Request.Builder().url("https://github.com" + path).post(form)
            .header("Accept", "application/json").header("Cache-Control", "no-store").build()
        val response = suspendCancellableCoroutine<String?> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }
                override fun onResponse(call: Call, response: Response) {
                    val body = runCatching {
                        response.use {
                            if (it.code in 300..399) return@use null
                            val source = it.body?.source() ?: return@use null
                            if (source.request(16_385L)) null else source.buffer.readUtf8()
                        }
                    }.getOrNull()
                    if (continuation.isActive) continuation.resume(body)
                }
            })
        } ?: failed(GitHubDeviceFailure.NETWORK)
        return try { Json.parseToJsonElement(response) as? JsonObject ?: failed(GitHubDeviceFailure.INVALID_RESPONSE) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed(GitHubDeviceFailure.INVALID_RESPONSE) }
    }
}
