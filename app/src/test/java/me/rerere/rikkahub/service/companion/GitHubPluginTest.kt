package me.rerere.rikkahub.service.companion

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class GitHubPluginTest {
    private val token = "github_pat_test_only_123456789abcdef"
    private val grant = GitHubGrant(token, setOf("owner/repo"), "assistant", "planner", "writer", "route1", "route2")
    private val options = CompanionOptions(planner = "planner", writer = "writer")

    @Test fun scopeIsExplicitAndRoleIsolated() {
        assertTrue(grant.allows("assistant", "planner", false, options, "route1"))
        assertTrue(grant.allows("assistant", "writer", false, options, "route2"))
        assertFalse(grant.allows("different", "planner", false, options, "route1"))
        assertFalse(grant.allows("assistant", "planner", true, options, "route1"))
        assertFalse(grant.allows("assistant", "planner", false, options.copy(writer = null), "route1"))
        assertFalse(grant.allows("assistant", "planner", false, options, "new-provider"))
        assertFalse(grant.toString().contains(token))
        assertEquals(setOf("owner/repo", "other/repo2"), parseRepositories("Owner/Repo\nOther/Repo2"))
        assertNull(parseRepositories("https://evil.example/owner/repo"))
        assertFalse(allowedPath("../secret"))
        assertFalse(allowedPath("ci/.env.local"))
        assertFalse(allowedPath("signing.jks"))
        assertTrue(allowedPath("docs/README.md"))
        val model = Model(modelId = "demo")
        val provider = ProviderSetting.OpenAI(baseUrl = "https://original.example/v1", models = listOf(model))
        assertNotEquals(gitHubModelRoute(model, provider), gitHubModelRoute(model, provider.copy(baseUrl = "https://other.example/v1")))
        assertNotEquals(gitHubModelRoute(model, provider), gitHubModelRoute(model.copy(modelId = "different"), provider))
    }

    @Test fun readsOnlyAllowedRepositoryViaFixedHostAndRedactsToken() = runTest {
        val observed = AtomicReference<Request?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            observed.set(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"full_name":"owner/repo","description":"$token","default_branch":"main"}""".toResponseBody()).build()
        }.build()
        val plugin = GitHubReadPlugin(grant, GitHubReadClient(client)) { true }
        suspend fun request(json: String) = plugin.execute(Json.parseToJsonElement(json))
        assertTrue(request("""{"operation":"repo","repository":"evil/elsewhere"}""").contains("not authorized"))
        assertNull(observed.get())
        assertTrue(request("""{"operation":"delete","repository":"owner/repo"}""").contains("unknown operation"))
        assertNull(observed.get())
        val output = request("""{"operation":"repo","repository":"owner/repo"}""")
        val req = checkNotNull(observed.get())
        assertEquals("GET", req.method)
        assertEquals("https://api.github.com/repos/owner/repo", req.url.toString())
        assertEquals("Bearer $token", req.header("Authorization"))
        assertTrue(output.contains("[redacted]"))
        assertFalse(output.contains(token))
        assertTrue(request("""{"operation":"repositories"}""").contains("owner/repo"))
        assertTrue(request("""{"operation":"repo","repository":"owner/repo"}""").contains("limit reached"))
    }

    @Test fun permissionIsRecheckedAfterNetworkAndBeforeToolOutput() = runTest {
        var allowed = true
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            allowed = false
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"full_name":"owner/repo","description":"private value"}""".toResponseBody()).build()
        }.build()
        val plugin = GitHubReadPlugin(grant, GitHubReadClient(client)) { allowed }
        val output = plugin.execute(Json.parseToJsonElement("""{"operation":"repo","repository":"owner/repo"}"""))
        assertTrue(output.contains("permission expired"))
        assertFalse(output.contains("private value"))
    }

    @Test fun filePathAndRefAreEncodedAndNoNetworkForSensitiveFiles() = runTest {
        val observed = AtomicReference<Request?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            observed.set(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"type":"file","encoding":"base64","content":"aGVsbG8="}""".toResponseBody()).build()
        }.build()
        val plugin = GitHubReadPlugin(grant, GitHubReadClient(client)) { true }
        assertTrue(plugin.execute(Json.parseToJsonElement("""{"operation":"file","repository":"owner/repo","path":".env"}""")).contains("sensitive"))
        assertNull(observed.get())
        val output = plugin.execute(Json.parseToJsonElement("""{"operation":"file","repository":"owner/repo","path":"docs/a b.md","ref":"feature/one?foo=bar"}"""))
        assertTrue(output.endsWith("hello"))
        val url = checkNotNull(observed.get()).url
        assertEquals("api.github.com", url.host)
        assertEquals(listOf("repos", "owner", "repo", "contents", "docs", "a b.md"), url.pathSegments)
        assertEquals("feature/one?foo=bar", url.queryParameter("ref"))
    }

    @Test fun refreshedCredentialIsUsedAndReplacementGrantCannotBeRead() = runTest {
        val rotatedToken = "ghu_test_rotated_123456789abcdef"
        val observed = AtomicReference<Request?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            observed.set(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"full_name":"owner/repo","description":"$rotatedToken"}""".toResponseBody()).build()
        }.build()
        var active = grant.copy(token = rotatedToken)
        val plugin = GitHubReadPlugin(grant, GitHubReadClient(client), credential = { active }) { true }
        val arg = Json.parseToJsonElement("""{"operation":"repo","repository":"owner/repo"}""")
        assertTrue(plugin.execute(arg).contains("[redacted]"))
        assertEquals("Bearer $rotatedToken", observed.get()?.header("Authorization"))
        observed.set(null)
        active = active.copy(id = "replacement")
        assertTrue(plugin.execute(arg).contains("credential expired"))
        assertNull(observed.get())
    }
}
