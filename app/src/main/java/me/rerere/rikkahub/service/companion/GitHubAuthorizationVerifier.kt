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
        if (repos.isEmpty() || repos.size > 30 || repos.any { !isRepository(it) }) return GitHubVerificationResult.REPOSITORY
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
                if (expectedAppSlug != null && !installation.str("app_slug").equals(expectedAppSlug, ignoreCase = true)) continue
                val permissions = installation["permissions"] as? JsonObject ?: continue
                if (listOf("metadata", "contents", "issues").any { permissions.str(it) != "read" } ||
                    permissions.values.any { (it as? JsonPrimitive)?.contentOrNull in setOf("write", "admin") }) continue
                if (installation["suspended_at"] != null && installation["suspended_at"] != JsonNull) continue
                val id = (installation["id"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: continue
                for (rp in 1..maxPages) {
                    if (++requests > 80) return false
                    val list = objectAt(paged(url("user", "installations", id.toString(), "repositories"), rp), token)
                        ?.get("repositories") as? JsonArray ?: return false
                    list.forEach { repo ->
                        (repo as? JsonObject)?.str("full_name")?.lowercase()?.let { remaining.remove(it) }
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
