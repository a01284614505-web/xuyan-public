package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal enum class GitHubAuthMode { PROJECT_BROWSER, CUSTOM_BROWSER, TOKEN }

/** The only embedded app registration metadata is the public ID and official installation URL. */
internal data class GitHubProjectApp(val clientId: String, val installationUrl: String) {
    companion object {
        fun fromResources(id: String, url: String): GitHubProjectApp? {
            val client = id.trim()
            val installation = url.trim()
            return if (validGitHubAppClientId(client) && validGitHubInstallationUrl(installation))
                GitHubProjectApp(client, installation) else null
        }
    }
}

// Exact GitHub App installation endpoint, not a developer registration page,
// redirect target, lookalike host, query URL, or arbitrary website supplied by a model.
internal fun validGitHubInstallationUrl(raw: String): Boolean =
    Regex("https://github\\.com/apps/[A-Za-z0-9][A-Za-z0-9-]{0,99}/installations/new/?").matches(raw)

internal fun initialGitHubAuthMode(project: GitHubProjectApp?, grant: GitHubGrant?): GitHubAuthMode = when {
    grant != null && !grant.browserAuthorized -> GitHubAuthMode.TOKEN
    grant?.browserAuthorized == true && grant.oauthClientId == project?.clientId -> GitHubAuthMode.PROJECT_BROWSER
    grant?.browserAuthorized == true -> GitHubAuthMode.CUSTOM_BROWSER
    project != null -> GitHubAuthMode.PROJECT_BROWSER
    else -> GitHubAuthMode.TOKEN
}

internal enum class GitHubVerificationResult { OK, ACCOUNT, INSTALLATION, REPOSITORY }

/** Only GitHub-authorized names, not public repository guesses. Never includes credentials. */
internal data class GitHubRepositoryDiscovery(
    val status: GitHubVerificationResult,
    val repositories: Set<String> = emptySet(),
    val complete: Boolean = true,
)

internal const val MAX_GITHUB_GRANT_REPOSITORIES = 30

internal fun selectDiscoveredRepositories(current: Set<String>, repositories: Set<String>, all: Boolean): Set<String> {
    if (!all) return emptySet()
    return if (repositories.size <= MAX_GITHUB_GRANT_REPOSITORIES && repositories.all(::isRepository)) repositories
    else current.intersect(repositories)
}

/**
 * Validate the *whole* local repository allowlist before writing a credential.
 * For App device credentials also verify membership in the App's installations.
 * A successful public repository GET alone is not sufficient evidence of installation.
 * No user credential or response body is put into status text or logs.
 */
internal class GitHubAuthorizationVerifier(
    private val fetch: suspend (HttpUrl, String) -> String? = GitHubReadClient()::fetch,
) {
    private val host = "https://api.github.com".toHttpUrl()
    private val pageSize = 10
    private val maxPages = 20
    private fun url(vararg segments: String): HttpUrl = host.newBuilder().apply {
        segments.forEach(::addPathSegment)
    }.build()
    private fun paged(base: HttpUrl, page: Int): HttpUrl =
        base.newBuilder().addQueryParameter("per_page", pageSize.toString()).addQueryParameter("page", page.toString()).build()
    private fun JsonObject.str(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private suspend fun objectAt(url: HttpUrl, token: String): JsonObject? {
        val body = fetch(url, token) ?: return null
        return runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    }

    suspend fun verify(grant: GitHubGrant, expectedAppSlug: String? = null): GitHubVerificationResult =
        withTimeoutOrNull(120_000L) { verifyBound(grant, expectedAppSlug) } ?: GitHubVerificationResult.REPOSITORY

    private suspend fun verifyBound(grant: GitHubGrant, expectedAppSlug: String?): GitHubVerificationResult {
        val repos = grant.repositories
        if (repos.isEmpty() || repos.size > MAX_GITHUB_GRANT_REPOSITORIES || repos.any { !isRepository(it) }) return GitHubVerificationResult.REPOSITORY
        if (objectAt(url("user"), grant.token)?.str("login").isNullOrBlank()) return GitHubVerificationResult.ACCOUNT
        val targets = repos.mapTo(linkedSetOf()) { it.lowercase() }
        if (grant.browserAuthorized && !verifyInstalled(grant.token, targets, expectedAppSlug)) return GitHubVerificationResult.INSTALLATION
        for (repo in targets.sorted()) {
            val (owner, name) = repo.split('/')
            val body = objectAt(url("repos", owner, name), grant.token)
            if (!body?.str("full_name").equals(repo, ignoreCase = true)) return GitHubVerificationResult.REPOSITORY
        }
        return GitHubVerificationResult.OK
    }

    /**
     * Enumerate the intersection of the authenticated user's and this App's installations.
     * This is intentionally independent from the local assistant/model/repository grant.
     * Fail closed on invalid pages, and distinguish a bounded partial result from a full list.
     */
    suspend fun discoverRepositories(token: String, expectedAppSlug: String? = null): GitHubRepositoryDiscovery =
        withTimeoutOrNull(120_000L) { discoverBound(token, expectedAppSlug) }
            ?: GitHubRepositoryDiscovery(GitHubVerificationResult.REPOSITORY)

    private fun readableInstallation(installation: JsonObject, expectedAppSlug: String?): Boolean {
        if (expectedAppSlug != null && !installation.str("app_slug").equals(expectedAppSlug, ignoreCase = true)) return false
        val permissions = installation["permissions"] as? JsonObject ?: return false
        if (listOf("metadata", "contents", "issues").any { permissions.str(it) != "read" } ||
            permissions.values.any { (it as? JsonPrimitive)?.contentOrNull in setOf("write", "admin") }) return false
        return installation["suspended_at"] == null || installation["suspended_at"] == JsonNull
    }

    private suspend fun discoverBound(token: String, expectedAppSlug: String?): GitHubRepositoryDiscovery {
        if (objectAt(url("user"), token)?.str("login").isNullOrBlank())
            return GitHubRepositoryDiscovery(GitHubVerificationResult.ACCOUNT)
        val repositories = linkedSetOf<String>()
        var requests = 0
        var complete = true
        fun partial() = GitHubRepositoryDiscovery(GitHubVerificationResult.OK, repositories.toSet(), complete = false)
        fun failed() = GitHubRepositoryDiscovery(GitHubVerificationResult.INSTALLATION)
        for (page in 1..maxPages) {
            if (++requests > 80) return partial()
            val installs = objectAt(paged(url("user", "installations"), page), token)
                ?.get("installations") as? JsonArray ?: return failed()
            for (item in installs) {
                val installation = item as? JsonObject ?: return failed()
                if (!readableInstallation(installation, expectedAppSlug)) continue
                val owner = (installation["account"] as? JsonObject)?.str("login")?.lowercase() ?: continue
                val id = (installation["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: continue
                for (rp in 1..maxPages) {
                    if (++requests > 80) return partial()
                    val list = objectAt(paged(url("user", "installations", id.toString(), "repositories"), rp), token)
                        ?.get("repositories") as? JsonArray ?: return failed()
                    list.forEach { repo ->
                        val name = (repo as? JsonObject)?.str("full_name")?.lowercase() ?: return@forEach
                        if (isRepository(name) && name.substringBefore('/') == owner) repositories += name
                    }
                    if (list.size < pageSize) break
                    if (rp == maxPages) complete = false
                }
            }
            if (installs.size < pageSize) break
            if (page == maxPages) complete = false
        }
        return GitHubRepositoryDiscovery(GitHubVerificationResult.OK, repositories.toSet(), complete)
    }

    /** Check live App membership, never rely on a successful public-repo GET. */
    suspend fun isInstalledRepository(token: String, repository: String): Boolean =
        isRepository(repository) && (withTimeoutOrNull(120_000L) {
            verifyInstalled(token, setOf(repository.lowercase()), null)
        } ?: false)

    private suspend fun verifyInstalled(token: String, targets: Set<String>, expectedAppSlug: String?): Boolean {
        val remaining = targets.toMutableSet()
        val owners = targets.map { it.substringBefore('/') }.toSet()
        var requests = 0
        for (page in 1..maxPages) {
            if (++requests > 80) return false
            val installs = objectAt(paged(url("user", "installations"), page), token)
                ?.get("installations") as? JsonArray ?: return false
            for (item in installs) {
                val installation = item as? JsonObject ?: return false
                val account = (installation["account"] as? JsonObject)?.str("login")?.lowercase() ?: continue
                if (account !in owners) continue
                if (!readableInstallation(installation, expectedAppSlug)) continue
                val id = (installation["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: continue
                for (rp in 1..maxPages) {
                    if (++requests > 80) return false
                    val list = objectAt(paged(url("user", "installations", id.toString(), "repositories"), rp), token)
                        ?.get("repositories") as? JsonArray ?: return false
                    list.forEach { repo ->
                        (repo as? JsonObject)?.str("full_name")?.lowercase()?.takeIf { it.substringBefore('/') == account }?.let { remaining.remove(it) }
                    }
                    if (remaining.isEmpty()) return true
                    if (list.size < pageSize) break
                }
            }
            if (installs.size < pageSize) break
        }
        return false
    }
}
