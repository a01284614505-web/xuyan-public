package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.core.InputSchema
import me.rerere.ai.provider.SearchResultCache
import me.rerere.ai.provider.ToolResultArchive
import me.rerere.ai.provider.prepareArchivedLookup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.provider.SearchResultPaging
import me.rerere.ai.provider.projectLookup
import me.rerere.ai.provider.prepareSearchToolOutput
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.toLocalString
import me.rerere.search.SearchService
import me.rerere.search.SearchServiceOptions
import java.time.LocalDate
import kotlin.time.Clock
import kotlin.uuid.Uuid

fun createSearchTools(
    settings: Settings,
    cache: SearchResultCache? = null,
    history: suspend () -> List<UIMessage> = { emptyList() },
    archive: ToolResultArchive? = null,
): Set<Tool> {
    val limit = settings.networkSetting.searchContextResultCount.coerceIn(1, 10)
    val initialChars = settings.networkSetting.initialSearchCharacters.coerceIn(100, 10000)
    return buildSet {
        add(
            Tool(
                name = "search_web",
                description = """
                    Search the web for up-to-date or specific information.
                    Use this when the user asks for the latest news, current facts, or needs verification.
                    Do not treat result order as proof of freshness. Prefer primary sources and inspect
                    each result's title, URL, publication date, and content before making a current claim.
                    Use the optional publication-date and domain filters only when they match the question.
                    If a date or primary source is missing, or sources conflict, run another focused search
                    or use scrape_web to verify the most relevant source before answering.
                    Generate focused keywords and run multiple searches only when needed. Results are indexed excerpts, not AI summaries. If a result has more retrieved text, use read_search_result with its id and nextOffset before requesting another web lookup. Each read is bounded and reuses the locally retrieved result without calling the search provider.
                    Today is ${LocalDate.now().toLocalString(true)}.

                    Response format:
                    - retrievedAt is the local retrieval time, never a publication date
                    - items[].id (result identifier), index, title, url, publishedDate (if supplied), highlights (if supplied), text
                    - images[]: image urls related to the query (may be empty)

                    Citations:
                    - After using results, add `[citation,domain](id)` after the sentence.
                    - Multiple citations are allowed.
                    - If no results are cited, omit citations.

                    Images:
                    - When images help the user understand the answer, embed relevant ones using Markdown: `![](url)`.
                    - Embed 2 to 4 images, and only use urls from `images[]` (never fabricate or alter urls).
                    - Usually place the images at the very beginning of your reply; skip them entirely if none are relevant.

                    Example:
                    The capital of France is Paris. [citation,example.com](abc123)
                    The population is about 2.1 million. [citation,example.com](abc123) [citation,example2.com](def456)
                    """.trimIndent(),
                parameters = {
                    val options = settings.searchServices.getOrElse(
                        index = settings.searchServiceSelected,
                        defaultValue = { SearchServiceOptions.DEFAULT })
                    val service = SearchService.getService(options)
                    service.parameters(options)
                },
                execute = {
                    val options = settings.searchServices.getOrElse(
                        index = settings.searchServiceSelected,
                        defaultValue = { SearchServiceOptions.DEFAULT })
                    val service = SearchService.getService(options)
                    val result = service.search(
                        params = it.jsonObject,
                        commonOptions = settings.searchCommonOptions.copy(resultSize = minOf(
                            settings.searchCommonOptions.resultSize.coerceAtLeast(1),
                            settings.networkSetting.searchContextResultCount.coerceIn(1, 10),
                        )),
                        serviceOptions = options,
                    ).getOrThrow().copy(retrievedAt = Clock.System.now().toString())
                    val results =
                        JsonInstantPretty.encodeToJsonElement(result).jsonObject.let { json ->
                            val map = json.toMutableMap()
                            map["items"] =
                                JsonArray(map["items"]!!.jsonArray.mapIndexed { index, item ->
                                    JsonObject(item.jsonObject.toMutableMap().apply {
                                        put("id", JsonPrimitive(Uuid.random().toString()))
                                        put("index", JsonPrimitive(index + 1))
                                    })
                                })
                            JsonObject(map)
                        }
                    // Archive the original returned source locally, and send only indexed excerpts.
                    val query = it.jsonObject["query"]?.jsonPrimitive?.content.orEmpty()
                    val preview = withContext(Dispatchers.IO) {
                        if (archive != null) prepareArchivedLookup(results, archive, "search_web", limit, initialChars, query)
                        else prepareSearchToolOutput(results, cache, limit, initialChars, query)
                    }
                    listOf(UIMessagePart.Text(preview))
                }
            )
        )

        add(Tool(
            name = "read_search_result",
            description = "Read one previously retrieved search result by its exact id. This uses only local data, never a new search. offset and nextOffset are Unicode character offsets. Pages contain up to 3000 characters and may be shorter due to byte limits. If hasMore is true, call with nextOffset; if the source is unavailable, report its unavailability; do not fetch it automatically.",
            parameters = {
                InputSchema.Obj(properties = buildJsonObject {
                    put("id", buildJsonObject { put("type", "string"); put("description", "Exact id from search_web") })
                    put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0); put("description", "Character offset, default 0") })
                    put("limit", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 3000) })
                }, required = listOf("id"))
            },
            execute = read@{ args ->
                val input = args.jsonObject
                val id = input["id"]?.jsonPrimitive?.content.orEmpty()
                val offset = input["offset"]?.jsonPrimitive?.intOrNull ?: 0
                val pageSize = (input["limit"]?.jsonPrimitive?.intOrNull ?: initialChars).coerceIn(1, 3000)
                if (archive != null && ToolResultArchive.isReference(id)) {
                    val localPage = withContext(Dispatchers.IO) { archive.read(id, offset, pageSize) }
                    return@read listOf(UIMessagePart.Text(ToolResultArchive.pageJson(id, localPage).toString()))
                }
                val item = cache?.get(id) ?: history().asReversed().asSequence()
                    .flatMap { it.getTools().asReversed().asSequence() }
                    .filter { it.toolName == "search_web" && it.isExecuted }
                    .take(32)
                    .flatMap { it.output.filterIsInstance<UIMessagePart.Text>().asSequence() }
                    .firstNotNullOfOrNull { SearchResultPaging.find(it.text, id) }
                val page = if (item != null && (item["contextNotice"] != null || item["availableCharacters"] != null)) {
                    // A historical excerpt is not a contiguous source page; never invent an offset into it.
                    buildJsonObject {
                        put("id", id.take(128)); put("sourceTruncated", true); put("hasMore", false)
                        item["url"]?.let { put("url", it) }
                        put("error", "Only a saved excerpt remains; original cached source has expired. Use the excerpt and report the missing original; do not fetch it automatically.")
                    }
                } else if (item != null) SearchResultPaging.page(item, offset, pageSize)
                    else buildJsonObject { put("id", id.take(128)); put("error", "Result unavailable in this conversation's bounded local cache. Do not invent missing text or fetch it automatically.") }
                listOf(UIMessagePart.Text(page.toString()))
            },
        ))

        val options = settings.searchServices.getOrElse(
            index = settings.searchServiceSelected,
            defaultValue = { SearchServiceOptions.DEFAULT })
        val service = SearchService.getService(options)
        if (service.scrapingParameters(options) != null) {
            add(
                Tool(
                    name = "scrape_web",
                    description = """
                        Scrape a URL for detailed page content.
                        Use this when the user requests content from a specific page, when search snippets are insufficient,
                        or when a current claim needs verification against a specific source.
                        Avoid using it for common questions unless the user asks.
                        """.trimIndent(),
                    parameters = {
                        val options = settings.searchServices.getOrElse(
                            index = settings.searchServiceSelected,
                            defaultValue = { SearchServiceOptions.DEFAULT })
                        val service = SearchService.getService(options)
                        service.scrapingParameters(options)
                    },
                    execute = {
                        val options = settings.searchServices.getOrElse(
                            index = settings.searchServiceSelected,
                            defaultValue = { SearchServiceOptions.DEFAULT })
                        val service = SearchService.getService(options)
                        val result = service.scrape(
                            params = it.jsonObject,
                            commonOptions = settings.searchCommonOptions,
                            serviceOptions = options,
                        ).getOrThrow().copy(retrievedAt = Clock.System.now().toString())
                        val payload = JsonInstantPretty.encodeToJsonElement(result).jsonObject
                        val preview = withContext(Dispatchers.IO) {
                            if (archive != null) prepareArchivedLookup(payload, archive, "scrape_web", limit, initialChars)
                            else projectLookup(payload.toString(), "scrape_web", limit, 12 * 1024, initialChars)
                        }
                        listOf(UIMessagePart.Text(preview))
                    }
                ))
        }
    }
}
