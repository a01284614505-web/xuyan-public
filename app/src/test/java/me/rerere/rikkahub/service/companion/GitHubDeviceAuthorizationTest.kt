package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.FormBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class GitHubDeviceAuthorizationTest {
    private val clientId = "Iv23testClientId123"
    private val access = "ghu_test_access_token_123456789"
    private val refresh = "ghr_test_refresh_token_123456789"
    private val code = """{"device_code":"device_test_123","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""
    private val success = """{"access_token":"$access","expires_in":28800,"refresh_token":"$refresh","refresh_token_expires_in":15897600,"scope":"","token_type":"bearer"}"""

    private class FakeNetwork(responses: List<String>) {
        val requests = CopyOnWriteArrayList<Pair<Request, Map<String,String>>>()
        val sleeps = mutableListOf<Long>()
        private val pendingResponses = responses.toMutableList()
        private var time = 1_000L

        private val http = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            val form = request.body as FormBody
            requests.add(request to (0 until form.size).associate { form.name(it) to form.value(it) })
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(synchronized(this) { pendingResponses.removeAt(0) }.toResponseBody()).build()
        }.build()

        val client = GitHubDeviceClient(http, now = { time }, sleep = {
            sleeps.add(it)
            time += it
        })
    }

    @Test fun authorizationIsFixedHostUsesNoSecretAndRespectsPollingInterval() = runTest {
        val fake = FakeNetwork(listOf(code, """{"error":"authorization_pending"}""",
            """{"error":"slow_down","interval":11}""", success))
        val started = fake.client.start(clientId)
        assertEquals("ABCD-1234", started.userCode)
        assertFalse(started.toString().contains(started.deviceCode))
        val credential = fake.client.await(clientId, started)
        assertEquals(access, credential.accessToken)
        assertEquals(refresh, credential.refreshToken)
        assertFalse(credential.toString().contains(access))
        assertFalse(credential.toString().contains(refresh))
        assertEquals(listOf(5000L, 5000L, 11000L), fake.sleeps)
        assertEquals("https://github.com/login/device/code", fake.requests.first().first.url.toString())
        assertEquals(mapOf("client_id" to clientId, "scope" to "offline_access"), fake.requests.first().second)
        fake.requests.forEach { (req, fields) ->
            assertEquals("POST", req.method)
            assertEquals("https", req.url.scheme)
            assertEquals("github.com", req.url.host)
            assertFalse(fields.containsKey("client_secret"))
            assertNull(req.header("Authorization"))
        }
        fake.requests.drop(1).forEach { (req, fields) ->
            assertEquals("https://github.com/login/oauth/access_token", req.url.toString())
            assertEquals("urn:ietf:params:oauth:grant-type:device_code", fields["grant_type"])
            assertEquals("device_test_123", fields["device_code"])
        }
    }

    @Test fun refreshRotatesTokenOnlyUsingClientIdAndRefreshToken() = runTest {
        val fake = FakeNetwork(listOf(success))
        val value = fake.client.refresh(clientId, refresh)
        assertEquals(access, value.accessToken)
        assertTrue(value.accessExpiresAt > 1000)
        assertEquals(mapOf("client_id" to clientId, "grant_type" to "refresh_token", "refresh_token" to refresh),
            fake.requests.single().second)
    }

    @Test fun rejectsUntrustedVerificationUrlAndBroadOAuthGrant() = runTest {
        val fake = FakeNetwork(listOf(code.replace("https://github.com/login/device", "https://evil.example/device")))
        val error = runCatching { fake.client.start(clientId) }.exceptionOrNull() as GitHubDeviceException
        assertEquals(GitHubDeviceFailure.INVALID_RESPONSE, error.reason)
        val broad = FakeNetwork(listOf(code, success.replace(access, "gho_test_oauth_token_123456789").replace("\"scope\":\"\"", "\"scope\":\"repo\"")))
        val started = broad.client.start(clientId)
        assertEquals(GitHubDeviceFailure.UNSUPPORTED_CREDENTIAL,
            (runCatching { broad.client.await(clientId, started) }.exceptionOrNull() as GitHubDeviceException).reason)
    }

    @Test fun expiredCodesDoNotPollAgainAndDeniedStopsImmediately() = runTest {
        val expired = FakeNetwork(listOf(code.replace("900", "2")))
        val started = expired.client.start(clientId)
        assertEquals(GitHubDeviceFailure.EXPIRED,
            (runCatching { expired.client.await(clientId, started) }.exceptionOrNull() as GitHubDeviceException).reason)
        assertEquals(1, expired.requests.size)
        val denied = FakeNetwork(listOf(code, """{"error":"access_denied"}"""))
        assertEquals(GitHubDeviceFailure.DENIED,
            (runCatching { denied.client.await(clientId, denied.client.start(clientId)) }.exceptionOrNull() as GitHubDeviceException).reason)
        assertEquals(2, denied.requests.size)
    }

    @Test fun cancellationDuringWaitIsNotSwallowed() = runTest {
        val fake = GitHubDeviceClient(now = { 1000L }, sleep = { throw CancellationException("cancelled") })
        val result = runCatching { fake.await(clientId, GitHubDeviceCode("test_device_code", "ABCD-1234", 900, 5)) }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }
}
