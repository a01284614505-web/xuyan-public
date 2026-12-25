package me.rerere.rikkahub.service.background

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Only these local actions are persisted. No command, URL, device, or workflow payload exists. */
@Serializable
enum class BackgroundKind { REMINDER, COMPANION }

@Serializable
enum class BackgroundStatus { QUEUED, RUNNING, COMMITTING, DONE, BLOCKED, CANCELLED, INTERRUPTED, FAILED }

@Serializable
data class BackgroundTask(
    val id: String,
    val kind: BackgroundKind,
    val text: String,
    val dueAt: Long,
    val approvedAt: Long,
    val expiresAt: Long,
    // Companion consent is bound to a specific configured model, never silently switched.
    val modelId: String? = null,
    val dependsOnTaskId: String? = null,
    val startedAt: Long? = null,
    val conversationId: String? = null,
    val conversationCreatedAt: String? = null,
    val conversationTitle: String? = null,
    val modelLabel: String? = null,
    val status: BackgroundStatus = BackgroundStatus.QUEUED,
)

/** A model proposal is inert: it contains no approval field and is not WorkManager input. */
@Serializable
data class BackgroundDraft(
    val id: String,
    val kind: BackgroundKind,
    val text: String,
    val dueAt: Long,
    val proposedAt: Long,
    val expiresAt: Long,
    val conversationId: String,
    val conversationCreatedAt: String,
    val conversationTitle: String,
    val modelId: String?,
    val modelLabel: String?,
    val epoch: String,
)

@Serializable
data class BackgroundActivity(
    val taskId: String,
    val at: Long,
    val detail: String,
    val message: String? = null,
)

@Serializable
data class QuietProposal(
    val conversationId: String,
    val createdAt: String,
    val epoch: String,
    val proposedAt: Long,
    val oldStart: Int,
    val oldEnd: Int,
    val start: Int,
    val end: Int,
)

@Serializable
data class BackgroundState(
    @Transient val storageError: Boolean = false,
    val enabled: Boolean = false,
    val draftEpoch: String = "",
    val drafts: List<BackgroundDraft> = emptyList(),
    val quietProposal: QuietProposal? = null,
    val quietStart: Int = 22,
    val quietEnd: Int = 8,
    val dailyLimit: Int = 1,
    val attemptsAt: List<Long> = emptyList(),
    val tasks: List<BackgroundTask> = emptyList(),
    val activities: List<BackgroundActivity> = emptyList(),
) {
    fun record(id: String, detail: String, message: String? = null, now: Long = System.currentTimeMillis()) = copy(
        activities = (activities + BackgroundActivity(id, now, detail, message)).takeLast(200),
    )

    fun status(id: String, status: BackgroundStatus) = copy(
        tasks = tasks.map { if (it.id == id) it.copy(status = status) else it },
    )
}
