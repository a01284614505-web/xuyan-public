package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import org.junit.Assert.*
import org.junit.Test

class GitHubAuthorizationVerifierTest {
    private val appId = "Iv23TestClientId123"
    private val installUrl = "https://github.com/apps/xuyan-test/installations/new"
    private val project = checkNotNull(GitHubProjectApp.fromResources(appId, installUrl))
    private fun grant(browser: Boolean = false) = GitHubGrant(
        token = "fake-token", repositories = setOf("owner/a", "owner/b"),
        assistant = "assistant", planner = "planner", writer = "writer",
        plannerRoute = "planner-route", writerRoute = "writer-route",
        oauthClientId = if (browser) appId else null,
    )

    @Test fun projectRequiresBothPublicValuesAndCannotOpenDeveloperOrUntrustedUrls() {
        assertNull(GitHubProjectApp.fromResources("", installUrl))
        assertNull(GitHubProjectApp.fromResources(appId, ""))
        assertTrue(validGitHubInstallationUrl(installUrl))
        listOf(
            "https://github.com/settings/apps/new",
            "https://github.com.evil.invalid/apps/xuyan/installations/new",
            "https://evil.invalid/github.com/apps/xuyan/installations/new",
            "https://github.com/apps/xuyan/installations/new?redirect_uri=https://evil.invalid",
            "https://github.com:8443/apps/xuyan/installations/new",
        ).forEach { assertNull(it, GitHubProjectApp.fromResources(appId, it)) }
        assertEquals(GitHubAuthMode.TOKEN, initialGitHubAuthMode(null, null))
        assertEquals(GitHubAuthMode.PROJECT_BROWSER, initialGitHubAuthMode(project, null))
        assertEquals(GitHubAuthMode.PROJECT_BROWSER, initialGitHubAuthMode(project, grant(true)))
        assertEquals(GitHubAuthMode.TOKEN, initialGitHubAuthMode(project, grant(false)))
        assertEquals(GitHubAuthMode.CUSTOM_BROWSER, initialGitHubAuthMode(null, grant(true)))
    }

    @Test fun tokenMustVerifyEveryRequestedRepository() = runTest {
        val seen = mutableListOf<String>()
        val verifier = GitHubAuthorizationVerifier { url, _ ->
            seen += url.encodedPath
            when (url.encodedPath) {
                "/user" -> """{"login":"owner"}"""
                "/repos/owner/a" -> """{"full_name":"Owner/A"}"""
                else -> null
            }
        }
        assertEquals(GitHubVerificationResult.REPOSITORY, verifier.verify(grant()))
        assertEquals(listOf("/user", "/repos/owner/a", "/repos/owner/b"), seen)
    }

    private fun installation(permissions: String = """{"metadata":"read","contents":"read","issues":"read"}""") =
        """{"installations":[{"id":10,"app_slug":"xuyan-test","account":{"login":"owner"},"permissions":$permissions,"suspended_at":null}]}"""

    @Test fun browserRequiresInstalledRepositoryMembershipAndReadOnlyPermissions() = runTest {
        val seen = mutableListOf<String>()
        val onlyA = GitHubAuthorizationVerifier { url, _ ->
            seen += url.encodedPath
            when (url.encodedPath) {
                "/user" -> """{"login":"owner"}"""
                "/user/installations" -> installation()
                "/user/installations/10/repositories" -> """{"repositories":[{"full_name":"owner/a"}]}"""
                else -> """{"full_name":"owner/b"}"""
            }
        }
        assertEquals(GitHubVerificationResult.INSTALLATION, onlyA.verify(grant(true)))
        assertFalse(seen.any { it.startsWith("/repos/") })
        val broad = GitHubAuthorizationVerifier { url, _ ->
            when (url.encodedPath) {
                "/user" -> """{"login":"owner"}"""
                "/user/installations" -> installation("""{"metadata":"read","contents":"write","issues":"read"}""")
                else -> error("untrusted installation should not query repositories")
            }
        }
        assertEquals(GitHubVerificationResult.INSTALLATION, broad.verify(grant(true)))
    }

    @Test fun browserChecksAllInstalledTargetsThenEveryRepository() = runTest {
        val seen = mutableListOf<HttpUrl>()
        val verifier = GitHubAuthorizationVerifier { url, _ ->
            seen += url
            when (url.encodedPath) {
                "/user" -> """{"login":"owner"}"""
                "/user/installations" -> installation()
                "/user/installations/10/repositories" -> """{"repositories":[{"full_name":"Owner/A"},{"full_name":"owner/b"}]}"""
                "/repos/owner/a" -> """{"full_name":"Owner/A"}"""
                "/repos/owner/b" -> """{"full_name":"owner/b"}"""
                else -> error("unexpected request")
            }
        }
        assertEquals(GitHubVerificationResult.OK, verifier.verify(grant(true), "xuyan-test"))
        assertTrue(seen.all { it.host == "api.github.com" && it.scheme == "https" })
        assertEquals(5, seen.size)
    }
}
