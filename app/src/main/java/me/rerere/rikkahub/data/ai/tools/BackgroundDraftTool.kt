package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.service.background.BackgroundKind
import me.rerere.rikkahub.service.background.BackgroundTasks
import java.time.OffsetDateTime

/** Only proposes an inert, locally reviewed draft; there is deliberately no approval tool. */
internal fun backgroundDraftTool(
    tasks: BackgroundTasks,
    conversationId: String,
    createdAt: String,
    title: String,
    modelId: String,
    modelLabel: String,
    epoch: String,
): Tool = Tool(
    name = "propose_local_background_task",
    description = "Propose one local REMINDER or COMPANION for this existing conversation. " +
        "Only for a user-requested reminder/companionship scenario. This creates an unapproved draft, never schedules it. " +
        "The user must review and approve exact content, time, model and conversation in the local dialog. " +
        "due_at must be ISO-8601 with UTC offset, 1 minute to 48 hours in the future. For follow-ups such as asking about progress tomorrow, use REMINDER with the exact question. " +
        "REMINDER delivers exact local text without networking; COMPANION sends only the approved topic to the shown model, " +
        "with no chat history, memory or tools. No commands, device actions, URLs, recurring jobs or workflows.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("kind", buildJsonObject { put("type", "string"); put("description", "REMINDER or COMPANION") })
                put("text", buildJsonObject { put("type", "string"); put("description", "Exact reminder text or companion topic, 1–500 characters") })
                put("due_at", buildJsonObject { put("type", "string"); put("description", "ISO-8601 date/time including UTC offset") })
            },
            required = listOf("kind", "text", "due_at"),
        )
    },
    execute = { args ->
        val fields = args.jsonObject
        require(fields.keys == setOf("kind", "text", "due_at"))
        val kind = BackgroundKind.valueOf(requireNotNull(fields["kind"]?.jsonPrimitive?.contentOrNull))
        val text = requireNotNull(fields["text"]?.jsonPrimitive?.contentOrNull)
        val dueAt = OffsetDateTime.parse(requireNotNull(fields["due_at"]?.jsonPrimitive?.contentOrNull)).toInstant().toEpochMilli()
        tasks.propose(kind, text, dueAt, conversationId, createdAt, title,
            if (kind == BackgroundKind.COMPANION) modelId else null,
            if (kind == BackgroundKind.COMPANION) modelLabel else null, epoch)
        listOf(UIMessagePart.Text("Local draft awaits explicit user approval in this conversation. Not queued or approved."))
    },
)

/** No settings read or write capability. Only the app can accept a proposed interval. */
internal fun quietHoursDraftTool(
    tasks: BackgroundTasks,
    conversationId: String,
    createdAt: String,
    epoch: String,
): Tool = Tool(
    name = "propose_local_quiet_hours",
    description = "Only when asked, suggest app-wide local follow-up quiet hours in device local time. " +
        "Use integer hours 0–23. Equal hours disable quiet time. User confirmation required. No system settings.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("start_hour", buildJsonObject { put("type", "integer") })
                put("end_hour", buildJsonObject { put("type", "integer") })
            },
            required = listOf("start_hour", "end_hour"),
        )
    },
    execute = { args ->
        val fields = args.jsonObject
        require(fields.keys == setOf("start_hour", "end_hour"))
        fun hour(key: String): Int {
            val number = fields.getValue(key).jsonPrimitive
            require(!number.isString)
            return number.content.toInt().also { require(it in 0..23) }
        }
        tasks.proposeQuietHours(conversationId, createdAt, epoch, hour("start_hour"), hour("end_hour"))
        listOf(UIMessagePart.Text("Quiet hours proposal awaits local approval. No settings changed."))
    },
)
