package me.rerere.rikkahub.utils

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.*
import org.junit.Test

class XuyanUpdateMirrorTest {
    private val official = UpdatePreferences(true, true, true, publicRepository = XUYAN_PUBLIC_REPOSITORY)

    private fun metadata() = updateApiRequest(XUYAN_PUBLIC_REPOSITORY,
        "/releases?per_page=50&page=1", null, "application/vnd.github+json", "207")

    @Test fun onlyAnonymousAuthorizedOfficialPublicSourceCanFallback() {
        assertTrue(canUseUpdateMirror(official, null))
        assertFalse(canUseUpdateMirror(official, "github_pat_test"))
        assertFalse(canUseUpdateMirror(official.copy(publicRepository = null), null))
        assertFalse(canUseUpdateMirror(official.copy(publicRepository = XUYAN_REPOSITORY), null))
        assertFalse(canUseUpdateMirror(official.copy(publicRepository = "someone/custom"), null))
        assertFalse(canUseUpdateMirror(official.copy(usePublicMirror = false), null))
        assertFalse(canUseUpdateMirror(official.copy(authorized = false), null))
    }

    @Test fun mirrorBuildsOnlyCanonicalPathAndDiscardsOriginalHeaders() {
        val direct = metadata().newBuilder().header("Cookie", "sensitive")
            .header("X-Other-Credential", "sensitive").build()
        val mirror = officialMirrorRequest(direct)
        assertEquals("https://gh-proxy.org/https://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1", mirror.url.toString())
        assertNull(mirror.header("Cookie"))
        assertNull(mirror.header("X-Other-Credential"))
        assertNull(mirror.header("Authorization"))
        assertEquals("application/vnd.github+json", mirror.header("Accept"))
        val file = "Xuyan-RP-Play-3.3.1-207-arm64.apk"
        val tag = "rp-play-v3.3.1-207-development-preview"
        val asset = Request.Builder().url("https://github.com/$XUYAN_PUBLIC_REPOSITORY/releases/download/$tag/$file").build()
        assertEquals("https://gh-proxy.org/${asset.url}", officialMirrorRequest(asset).url.toString())
        assertFalse(runCatching { officialMirrorRequest(direct.newBuilder().header("Authorization", "Bearer secret").build()) }.isSuccess)
        assertFalse(runCatching { officialMirrorRequest(direct.newBuilder().header("Proxy-Authorization", "secret").build()) }.isSuccess)
    }

    @Test fun rejectsArbitraryEndpointsPrivateRepositoriesAndCredentials() {
        val disallowed = listOf(
            "http://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1",
            "https://api.github.com.evil.test/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1",
            "https://api.github.com:444/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1",
            "https://user@api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1",
            "https://api.github.com/repos/$XUYAN_REPOSITORY/releases?per_page=50&page=1",
            "https://api.github.com/repos/other/repo/releases?per_page=50&page=1",
            "https://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=6",
            "https://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1&token=secret",
            "https://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases?per_page=50&page=1#secret",
            "https://api.github.com/repos/$XUYAN_PUBLIC_REPOSITORY/releases/assets/123",
            "https://github.com/$XUYAN_PUBLIC_REPOSITORY/releases/download/rp-play-v3.3.1-207/Xuyan-RP-Play-3.3.1-206-arm64.apk",
            "https://github.com/$XUYAN_PUBLIC_REPOSITORY/releases/download/rp-play-v3.3.1-207/secret.txt",
            "https://github.com/$XUYAN_PUBLIC_REPOSITORY/releases/download/rp-play-v3.3.1-207/Xuyan-RP-Play-3.3.1-207-arm64.apk?secret=1"
        )
        disallowed.forEach { url ->
            assertTrue(url, runCatching { officialMirrorRequest(Request.Builder().url(url).build()) }.isFailure)
        }
    }

    @Test fun directSuccessNeverContactsMirrorAndNetworkFailureDoesExactlyOnce() = runBlocking {
        val calls = mutableListOf<UpdateRoute>()
        val direct = withUpdateFallback(true, metadata = true) { route -> calls += route; "direct" }
        assertEquals(listOf(UpdateRoute.DIRECT), calls)
        assertEquals(UpdateRoute.DIRECT, direct.route)
        calls.clear()
        val mirrored = withUpdateFallback(true, metadata = true) { route ->
            calls += route
            if (route == UpdateRoute.DIRECT) throw UpdateFailure(UpdateFailureKind.DNS)
            "mirror"
        }
        assertEquals(listOf(UpdateRoute.DIRECT, UpdateRoute.MIRROR), calls)
        assertEquals(UpdateRoute.MIRROR, mirrored.route)
        assertEquals("mirror", mirrored.value)
        assertEquals(UpdateFailureKind.DNS, mirrored.directFailure?.kind)
    }

    @Test fun rejectFallbackForVerificationUnsafeRedirectCancellationOrDisabledMirror() = runBlocking {
        val neverFallback = listOf(UpdateFailureKind.VERIFICATION, UpdateFailureKind.REDIRECT,
            UpdateFailureKind.STORAGE, UpdateFailureKind.CHANGED, UpdateFailureKind.METADATA)
        for (kind in neverFallback) {
            val calls = mutableListOf<UpdateRoute>()
            val error = runCatching {
                withUpdateFallback(true, metadata = false) { route -> calls += route; throw UpdateFailure(kind) }
            }.exceptionOrNull() as UpdateFailure
            assertEquals(kind, error.kind)
            assertEquals(listOf(UpdateRoute.DIRECT), calls)
        }
        val calls = mutableListOf<UpdateRoute>()
        val disabled = runCatching {
            withUpdateFallback(false, metadata = true) { route -> calls += route; throw UpdateFailure(UpdateFailureKind.DNS) }
        }.exceptionOrNull() as UpdateFailure
        assertEquals(UpdateFailureKind.DNS, disabled.kind)
        assertEquals(listOf(UpdateRoute.DIRECT), calls)
        calls.clear()
        assertTrue(runCatching {
            withUpdateFallback(true, metadata = true) { route -> calls += route; throw CancellationException("cancel") }
        }.exceptionOrNull() is CancellationException)
        assertEquals(listOf(UpdateRoute.DIRECT), calls)
    }

    @Test fun invalidMetadataCanFallbackButMirrorFailureReportsBothFixedReasons() = runBlocking {
        val calls = mutableListOf<UpdateRoute>()
        val failure = runCatching {
            withUpdateFallback(true, metadata = true) { route ->
                calls += route
                if (route == UpdateRoute.DIRECT) throw UpdateFailure(UpdateFailureKind.METADATA)
                throw UpdateFailure(UpdateFailureKind.HTTP, 503)
            }
        }.exceptionOrNull() as UpdateFailure
        assertEquals(listOf(UpdateRoute.DIRECT, UpdateRoute.MIRROR), calls)
        assertEquals(UpdateFailureKind.METADATA, failure.directFailure?.kind)
        assertEquals(503, failure.httpCode)
        assertTrue(failure.message.contains("503"))
        assertTrue(failure.message.contains("第三方镜像"))
    }

    @Test fun networkReasonsAreSanitized() {
        val marker = "https://secret.example/?token=private"
        listOf(
            UnknownHostException(marker) to UpdateFailureKind.DNS,
            SocketTimeoutException(marker) to UpdateFailureKind.TIMEOUT,
            SSLHandshakeException(marker) to UpdateFailureKind.TLS,
            IOException(marker) to UpdateFailureKind.NETWORK,
        ).forEach { (error, kind) ->
            val safe = classifyUpdateNetworkFailure(error)
            assertEquals(kind, safe.kind)
            assertFalse(safe.message.contains(marker))
        }
        assertEquals("generic", updateFailureMessage(IllegalStateException(marker), "generic"))
    }

    @Test fun mirrorMissIsNotReportedAsUpToDateAndPreviewFilteringStaysInPlace() {
        val failed = UpdateFailure(UpdateFailureKind.DNS)
        assertNull(selectRoutedUpdate(RoutedUpdate(emptyList(), UpdateRoute.DIRECT), official, 206, listOf("arm64-v8a")))
        val error = runCatching {
            selectRoutedUpdate(RoutedUpdate(emptyList(), UpdateRoute.MIRROR, failed), official, 206, listOf("arm64-v8a"))
        }.exceptionOrNull() as UpdateFailure
        assertEquals(UpdateFailureKind.MIRROR_NO_MATCH, error.kind)
        assertTrue(error.mirrorAttempted)
        assertEquals(UpdateFailureKind.DNS, error.directFailure?.kind)

        val release = GitHubRelease("rp-play-v3.3.1-207-development-preview", prerelease = true,
            publishedAt = "2026-12-29T00:00:00Z", assets = listOf(
                GitHubReleaseAsset(1, "Xuyan-RP-Play-3.3.1-207-arm64.apk", 10, "uploaded", "sha256:" + "f".repeat(64))))
        val routed = RoutedUpdate(listOf(release), UpdateRoute.MIRROR, failed)
        val selected = requireNotNull(selectRoutedUpdate(routed, official, 206, listOf("arm64-v8a")))
        assertEquals(XUYAN_PUBLIC_REPOSITORY, selected.sourceRepository)
        assertEquals(UpdateRoute.MIRROR, selected.metadataRoute)
        assertNotNull(selected.metadataNotice)
        assertTrue(runCatching {
            selectRoutedUpdate(routed, official.copy(includePrerelease = false), 206, listOf("arm64-v8a"))
        }.exceptionOrNull() is UpdateFailure)
    }

    @Test fun cancellationCancelsTheActualOkHttpCallWhileReadingBody() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val finished = CountDownLatch(1)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("ok".toResponseBody()).build()
        }.build()
        val call = client.newCall(metadata())
        try {
            val pending = async {
                call.consumeUpdateResponse {
                    reading.complete(Unit)
                    try {
                        // Simulated stalled body reader; callback stays active until socket cancellation.
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                        while (!call.isCanceled() && System.nanoTime() < deadline) Thread.sleep(5)
                    } finally {
                        finished.countDown()
                    }
                }
            }
            withTimeout(5_000) { reading.await() }
            pending.cancelAndJoin()
            assertTrue(call.isCanceled())
            assertTrue(finished.await(5, TimeUnit.SECONDS))
        } finally {
            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
        }
    }
}
