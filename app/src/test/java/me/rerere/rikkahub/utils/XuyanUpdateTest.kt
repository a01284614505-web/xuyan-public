package me.rerere.rikkahub.utils

import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class XuyanUpdateTest {
    private val digest = "sha256:" + "a".repeat(64)
    private fun apk(code: Int, architecture: String = "arm64", hash: String? = digest) =
        GitHubReleaseAsset(code.toLong(), "Xuyan-RP-Play-3.3.1-$code-$architecture.apk", 1024, "uploaded", hash)
    private fun release(code: Int, preview: Boolean = false, assets: List<GitHubReleaseAsset> = listOf(apk(code))) =
        GitHubRelease("rp-play-v3.3.1-$code-companion", prerelease = preview,
            publishedAt = "2026-12-23T07:00:00Z", body = "Notes", assets = assets)
    private val abis = listOf("arm64-v8a")

    @Test fun usesAndroidVersionCodeNotDisplayVersion() {
        val selected = chooseUpdate(listOf(release(201), release(203), release(202)), 202, true, abis)
        assertEquals(203, selected?.versionCode)
        assertEquals("3.3.1", selected?.version)
        assertNull(chooseUpdate(listOf(release(201), release(202)), 202, true, abis))
    }

    @Test fun excludesDraftAndSeparatesPreviewChannel() {
        val releases = listOf(release(205).copy(draft = true), release(204, true), release(203))
        assertEquals(203, chooseUpdate(releases, 202, false, abis)?.versionCode)
        assertEquals(204, chooseUpdate(releases, 202, true, abis)?.versionCode)
    }

    @Test fun developmentReleaseOffersUpgradeFrom206ButNotStableChannel() {
        val candidate = release(207, true).copy(
            tag = "rp-play-v3.3.1-207-development-preview",
            body = "开发测试版：稳定用户可先不更新。"
        )
        val releases = listOf(candidate, release(206, true), release(205))
        assertEquals(205, chooseUpdate(releases, 204, false, abis)?.versionCode)
        assertNull(chooseUpdate(releases, 205, false, abis))
        assertNull(chooseUpdate(releases, 206, false, abis))
        val update = requireNotNull(chooseUpdate(releases, 206, true, abis))
        assertEquals(207, update.versionCode)
        assertTrue(update.prerelease)
        assertTrue(update.changelog.contains("稳定用户可先不更新"))
        assertEquals("Xuyan-RP-Play-3.3.1-207-arm64.apk", update.downloads.single().name)
        assertNull(chooseUpdate(releases, 207, true, abis))
    }

    @Test fun majorBetaUsesMonotonicAndroidCodeAndExplicitPreviewChannel() {
        val beta = release(207, true, listOf(apk(207).copy(name = "Xuyan-RP-Play-4.0.0-207-arm64.apk"))).copy(
            tag = "rp-play-v4.0.0-207-beta.1"
        )
        val releases = listOf(beta, release(206), release(205))
        assertEquals(206, chooseUpdate(releases, 205, false, abis)?.versionCode)
        assertNull(chooseUpdate(releases, 206, false, abis))
        val update = requireNotNull(chooseUpdate(releases, 206, true, abis))
        assertTrue(update.prerelease)
        assertEquals("4.0.0", update.version)
        assertEquals(207, update.versionCode)
        assertEquals("Xuyan-RP-Play-4.0.0-207-arm64.apk", update.downloads.single().name)
        assertNull(chooseUpdate(releases, 207, true, abis))
        assertNull(chooseUpdate(listOf(beta.copy(draft = true)), 206, true, abis))
    }

    @Test fun rejectsUnrelatedReleaseTagAndUnexpectedAssetNames() {
        assertNull(chooseUpdate(listOf(release(203).copy(tag = "v9.0.0")), 202, true, abis))
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(202)))), 202, true, abis))
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(203).copy(name = "../bad.apk")))), 202, true, abis))
    }

    @Test fun requiresUploadedAssetAndVerifiedDigest() {
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(203, hash = null)))), 202, true, abis))
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(203).copy(state = "starter")))), 202, true, abis))
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(203).copy(size = Long.MAX_VALUE)))), 202, true, abis))
        assertNull(chooseUpdate(listOf(release(203, assets = listOf(apk(203), apk(203)))), 202, true, abis))
    }

    @Test fun choosesDeviceAbiThenUniversal() {
        val release = release(203, assets = listOf(apk(203, "universal"), apk(203, "arm64"), apk(203, "x86_64")))
        assertEquals(listOf("arm64", "universal"), chooseUpdate(listOf(release), 202, true, abis)?.downloads?.map {
            it.name.substringAfterLast('-').removeSuffix(".apk")
        })
        assertEquals(listOf("x86_64", "universal"), chooseUpdate(listOf(release), 202, true, listOf("x86_64"))?.downloads?.map {
            it.name.substringAfterLast('-').removeSuffix(".apk")
        })
        assertNull(chooseUpdate(listOf(release), 202, true, listOf("armeabi-v7a")))
    }

    @Test fun allowsOnlyExactHttpsSignedAssetHosts() {
        assertTrue(safeReleaseRedirect("https://release-assets.githubusercontent.com/file".toHttpUrl()))
        assertFalse(safeReleaseRedirect("http://release-assets.githubusercontent.com/file".toHttpUrl()))
        assertFalse(safeReleaseRedirect("https://release-assets.githubusercontent.com.evil.test/file".toHttpUrl()))
        assertFalse(safeReleaseRedirect("https://user@release-assets.githubusercontent.com/file".toHttpUrl()))
        assertFalse(safeReleaseRedirect("https://release-assets.githubusercontent.com:444/file".toHttpUrl()))
        assertFalse(safeReleaseRedirect("https://api.github.com/repos/other/assets/1".toHttpUrl()))
    }

    @Test fun validatesTokenWithoutLogging() {
        assertTrue(validUpdateToken("github_pat_abc"))
        assertFalse(validUpdateToken("bad token"))
        assertFalse(validUpdateToken("bad\nheader"))
        assertFalse(validUpdateToken(""))
    }
    @Test fun acceptsOnlyExplicitGitHubPublicRepository() {
        assertEquals(XUYAN_REPOSITORY, normalizePublicUpdateRepository(XUYAN_REPOSITORY))
        assertEquals("owner/repo", normalizePublicUpdateRepository("https://github.com/owner/repo/releases/"))
        assertEquals("owner/releases", normalizePublicUpdateRepository("https://github.com/owner/releases"))
        assertEquals("owner/repo", normalizePublicUpdateRepository(" https://github.com/owner/repo "))
        listOf(
            "http://github.com/owner/repo", "https://github.com.evil.test/owner/repo",
            "https://github.com@evil.test/owner/repo", "https://github.com/owner/repo?key=secret",
            "https://github.com/owner/repo#fragment", "https://github.com/owner/repo/releases/tag/v1",
            "owner/..", "owner/.", "owner/%2e%2e", "owner/repo%2fother",
            "owner/repo/extra", "owner/repo/../../other", "owner/repo\\path",
            "https://api.github.com/repos/owner/repo", "owner/repo\nheader"
        ).forEach { assertNull(it, normalizePublicUpdateRepository(it)) }
    }

    @Test fun publicMetadataIsAnonymousForDefaultAndCustomRepo() {
        listOf(XUYAN_REPOSITORY, "owner/published-builds").forEach { repo ->
            val request = updateApiRequest(repo, "/releases?per_page=50&page=1", null, "application/vnd.github+json", "203")
            assertEquals("https://api.github.com/repos/$repo/releases?per_page=50&page=1", request.url.toString())
            assertNull(request.header("Authorization"))
        }
    }

    @Test fun privateCredentialCannotReachCustomRepository() {
        val privateRequest = updateApiRequest(XUYAN_REPOSITORY, "/releases/assets/1", "github_pat_test", "application/octet-stream", "203")
        assertEquals("Bearer github_pat_test", privateRequest.header("Authorization"))
        assertTrue(runCatching {
            updateApiRequest("other/repo", "/releases?per_page=50&page=1", "github_pat_test", "application/vnd.github+json", "203")
        }.isFailure)
        assertTrue(runCatching {
            updateApiRequest(XUYAN_REPOSITORY, "/../secrets", "github_pat_test", "application/vnd.github+json", "203")
        }.isFailure)
    }

    @Test fun publicAssetRequestDerivedFromChosenReleaseAndNeverUsesToken() {
        val info = requireNotNull(chooseUpdate(listOf(release(203)), 202, true, abis))
            .copy(sourceRepository = "owner/releases-repo")
        val download = info.downloads.single()
        val request = publicReleaseAssetRequest(info, download)
        assertEquals("https://github.com/owner/releases-repo/releases/download/rp-play-v3.3.1-203-companion/Xuyan-RP-Play-3.3.1-203-arm64.apk", request.url.toString())
        assertNull(request.header("Authorization"))
        assertTrue(runCatching { publicReleaseAssetRequest(info.copy(tag = "../other"), download) }.isFailure)
        assertTrue(runCatching { publicReleaseAssetRequest(info.copy(sourceRepository = "https://evil.test/owner/repo"), download) }.isFailure)
        val bad = download.copy(name = "../bad.apk")
        assertTrue(runCatching { publicReleaseAssetRequest(info.copy(downloads = listOf(bad)), bad) }.isFailure)
    }

    @Test fun selectedRepositoryControlsReleasePageWithoutAuthSecret() {
        val privateConfig = UpdatePreferences(authorized = true, automatic = true, includePrerelease = true)
        val publicConfig = privateConfig.copy(publicRepository = "owner/releases-repo")
        assertEquals(XUYAN_RELEASES, privateConfig.releasePage)
        assertEquals("https://github.com/owner/releases-repo/releases", publicConfig.releasePage)
        assertEquals("owner/releases-repo", publicConfig.repository)
    }

    @Test fun releaseArchiveChecksActualNativeAbiInsteadOfAssetNameAlone() {
        val file = Files.createTempFile("xuyan-abi-test-", ".apk").toFile()
        try {
            ZipOutputStream(file.outputStream()).use { archive ->
                archive.putNextEntry(ZipEntry("lib/x86_64/example.so"))
                archive.write(byteArrayOf(1, 2, 3))
                archive.closeEntry()
            }
            assertFalse(matchesReleaseAbi(file, "Xuyan-RP-Play-3.3.1-205-arm64.apk", listOf("arm64-v8a")))
            assertFalse(matchesReleaseAbi(file, "Xuyan-RP-Play-3.3.1-205-universal.apk", listOf("arm64-v8a")))
            assertTrue(matchesReleaseAbi(file, "Xuyan-RP-Play-3.3.1-205-universal.apk", listOf("x86_64")))
            assertTrue(matchesReleaseAbi(file, "Xuyan-RP-Play-3.3.1-205-x86_64.apk", listOf("x86_64")))
            assertFalse(matchesReleaseAbi(file, "unexpected.apk", listOf("x86_64")))
            file.writeText("not an apk")
            assertFalse(matchesReleaseAbi(file, "Xuyan-RP-Play-3.3.1-205-x86_64.apk", listOf("x86_64")))
        } finally { file.delete() }
    }

    @Test fun rechecksDownloadedFileDigestBeforeInstallerHandoff() = runBlocking {
        val file = Files.createTempFile("xuyan-digest-test-", ".apk").toFile()
        try {
            val raw = byteArrayOf(1, 2, 3, 4)
            val sha = MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) }
            val expected = UpdateDownload(1L, "Xuyan-RP-Play-3.3.1-205-arm64.apk", raw.size.toLong(), sha)
            file.writeBytes(raw)
            assertTrue(matchesReleaseDigest(file, expected))
            file.writeBytes(byteArrayOf(1, 2, 3, 5))
            assertFalse(matchesReleaseDigest(file, expected))
            file.writeBytes(raw + 9.toByte())
            assertFalse(matchesReleaseDigest(file, expected))
            file.writeBytes(raw)
            assertFalse(matchesReleaseDigest(file, expected.copy(sha256 = "invalid")))
        } finally { file.delete() }
    }
}
