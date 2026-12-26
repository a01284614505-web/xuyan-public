package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.service.background.BackgroundTasks
import me.rerere.ai.core.Tool
import me.rerere.ai.core.InputSchema
import me.rerere.ai.provider.ToolResultArchive
import me.rerere.ai.provider.archiveToolOutput
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryGraphRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.workspace.WorkspaceShellStatus
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatToolFactory"

// Search and local paging already use a structured bounded provider-facing result.
private val ARCHIVE_MANAGED_TOOLS = setOf("search_web", "scrape_web", "read_search_result", "read_tool_result")

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory internal constructor(
    private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val memoryGraphRepository: MemoryGraphRepository,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
    private val backgroundShellManager: BackgroundShellManager,
    private val modelConfigurationTools: ModelConfigurationTools,
) {
    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        conversationId: Uuid,
        workspaceCwd: String? = null,
        memorySource: MemorySource? = null,
    ): List<Tool> {
        val workspaceTools =
            createWorkspaceToolsIfReady(assistant.workspaceId?.toString(), workspaceCwd, conversationId)
        val background = BackgroundTasks.get(context)
        val backgroundState = background.state.first()
        // This only offers draft creation after opt-in. The target/model are client-bound, never model arguments.
        val draftConversation = if (backgroundState.enabled && !backgroundState.storageError) {
            conversationRepository.getConversationById(conversationId)
        } else null
        val archive = ToolArchivePreferences.forConversation(context, conversationId, assistant.id)
        val tools = buildList {
            if (draftConversation != null) {
                add(backgroundDraftTool(background, conversationId.toString(), draftConversation.createAt.toEpochMilli().toString(),
                    draftConversation.title, model.id.toString(), model.displayName.ifBlank { model.modelId },
                    backgroundState.draftEpoch))
                add(quietHoursDraftTool(background, conversationId.toString(),
                    draftConversation.createAt.toEpochMilli().toString(), backgroundState.draftEpoch))
            }
            if (assistant.enableMemory) {
                val memoryTools = buildList {
                    add(createMemoryGraphTool(memoryGraphRepository, assistant.memoryId, assistant.id))
                    add(createMemoryRecallTool(memoryGraphRepository, assistant.memoryId, assistant.id))
                    add(createMemoryReviewTool(memoryGraphRepository, assistant.memoryId, assistant.id))
                    if (memorySource != null) add(createSemanticMemorySuggestionTool(memoryGraphRepository, assistant.memoryId, assistant.id))
                    addAll(buildMemoryTools(memoryRepository, assistant.memoryId, chatSource = memorySource,
                        graph = memoryGraphRepository, requester = assistant.id))
                }
                addAll(memoryTools.filter { memorySource != null || it.name !in MemoryToolNames.WRITES }
                    .map { it.withMemoryReceipt(memoryGraphRepository, assistant.memoryId, assistant.id) })
            }
            if (shouldUseExternalWebSearch(assistant, model)) {
                addAll(createSearchTools(
                    settings,
                    cache = me.rerere.ai.provider.SearchResultCache(
                        File(context.noBackupFilesDir, "search-result-pages"), conversationId, assistant.id),
                    archive = archive,
                    history = {
                        conversationRepository.getConversationById(conversationId)
                            ?.takeIf { it.assistantId == assistant.id }?.currentMessages.orEmpty()
                    },
                ))
            }
            addAll(localTools.getTools(assistant.localTools))
            // Grants are scoped to the selected assistant and live (non-RP) conversation.
            addAll(me.rerere.rikkahub.service.companion.creativeTools(context, assistant.id.toString(), model) {
                org.koin.core.context.GlobalContext.get().get<me.rerere.rikkahub.service.ChatService>()
                    .getConversation(conversationId)?.let { live ->
                        live.assistantId == assistant.id && !live.isolatedStory
                    } == true
            })
            if (settings.modelConfigurationOptIn != null) {
                addAll(modelConfigurationTools.forConversation(conversationId))
            }
            if (assistant.enableRecentChatsReference) {
                addAll(createConversationTools(conversationRepository, assistant.id))
            }
            addAll(workspaceTools)
            if (assistant.enabledSkills.isNotEmpty()) {
                addAll(
                    createSkillTools(
                        enabledSkills = assistant.enabledSkills,
                        allSkills = skillManager.listSkills(),
                    )
                )
            }

            val mcpTools = mcpManager.getAllAvailableTools(assistant)
            val invalidNames = mcpTools
                .map { it.second }
                .distinct()
                .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
            if (invalidNames.isNotEmpty()) {
                throw InvalidMcpServerNamesException(invalidNames)
            }
            mcpTools.forEach { (serverId, serverName, tool) ->
                add(
                    Tool(
                        name = "mcp__${serverName}__${tool.name}",
                        description = tool.description ?: "",
                        parameters = { tool.inputSchema },
                        needsApproval = { tool.needsApproval },
                        execute = { mcpManager.callTool(serverId, tool.name, it.jsonObject) },
                    )
                )
            }
        }
        // This reader is client-scoped and works without Linux/remote shell or a search provider.
        // No model-controlled file paths, conversations or assistant identifiers.
        // Persistent reasoning's single-call protocol explicitly disallows client tools.
        // Archived results alone must not make an otherwise tool-free run fail validation.
        if (tools.isEmpty() && (model.persistentReasoning || !withContext(Dispatchers.IO) { archive.hasSources() })) return tools
        return tools.map { tool ->
            if (tool.name in ARCHIVE_MANAGED_TOOLS) tool
            else {
                val execute = tool.execute
                tool.copy(execute = { input ->
                    val output = execute(input)
                    withContext(Dispatchers.IO) { archiveToolOutput(output, tool.name, archive) }
                })
            }
        } + Tool(
            name = "read_tool_result",
            description = "Read a stored client tool result by the exact arc_ result ID in this conversation. Offset is in Unicode characters; use nextOffset to continue. No new tool execution or network fetch. If unavailable, report that the original has expired and use the retained preview instead.",
            parameters = {
                InputSchema.Obj(properties = buildJsonObject {
                    put("id", buildJsonObject { put("type", "string") })
                    put("offset", buildJsonObject { put("type", "integer"); put("minimum", 0) })
                    put("limit", buildJsonObject { put("type", "integer"); put("minimum", 1); put("maximum", 3000) })
                }, required = listOf("id"))
            },
            execute = { input ->
                val args = input.jsonObject
                val id = args["id"]?.jsonPrimitive?.content.orEmpty()
                val offset = args["offset"]?.jsonPrimitive?.intOrNull ?: 0
                val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 1000
                val page = withContext(Dispatchers.IO) { archive.read(id, offset, limit) }
                listOf(UIMessagePart.Text(ToolResultArchive.pageJson(id, page).toString()))
            }
        )
    }

    private suspend fun createWorkspaceToolsIfReady(
        workspaceId: String?,
        cwd: String?,
        conversationId: Uuid,
    ): List<Tool> {
        if (workspaceId.isNullOrBlank()) return emptyList()
        val workspace = workspaceRepository.getById(workspaceId) ?: return emptyList()
        if (workspace.shellStatus != WorkspaceShellStatus.READY.name) {
            Log.d(
                TAG,
                "createWorkspaceToolsIfReady: skip workspace tools, workspace=$workspaceId, status=${workspace.shellStatus}"
            )
            return emptyList()
        }
        return createWorkspaceTools(workspaceId, workspaceRepository, cwd, conversationId, backgroundShellManager)
    }
}
