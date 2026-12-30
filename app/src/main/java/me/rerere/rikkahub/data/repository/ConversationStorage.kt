package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.model.Conversation

/** A persisted conversation is a single Room metadata row. This is storage, not world activation or model context budget. */
internal fun conversationRowContentChanged(previous: Conversation?, current: Conversation): Boolean =
    previous == null || previous.config != current.config ||
        previous.title != current.title || previous.customSystemPrompt != current.customSystemPrompt ||
        previous.chatSuggestions != current.chatSuggestions || previous.modeInjectionIds != current.modeInjectionIds ||
        previous.lorebookIds != current.lorebookIds || previous.workspaceCwd != current.workspaceCwd

/** A trusted prior durable snapshot shares this immutable message list for metadata-only edits.
 * A null prior snapshot or a new history list must still trigger the complete write. */
internal fun conversationHistoryNeedsRewrite(previous: Conversation?, current: Conversation): Boolean =
    previous == null || previous.messageNodes !== current.messageNodes

/** Actual UTF-8 byte size without allocating an additional giant byte array. */
internal fun storageUtf8Bytes(value: String): Long {
    var count = 0L
    var i = 0
    while (i < value.length) {
        val cp = value.codePointAt(i)
        count += when {
            cp <= 0x7f -> 1
            cp <= 0x7ff -> 2
            cp in 0xd800..0xdfff -> 1 // Java's UTF-8 encoder replacement for a malformed lone surrogate.
            cp <= 0xffff -> 3
            else -> 4
        }
        i += Character.charCount(cp)
    }
    return count
}

class ConversationStorageException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

internal fun conversationRowTooLarge(configBytes: Long?, cause: Throwable? = null): ConversationStorageException =
    ConversationStorageException(
        "当前设备无法完整读取保存后的会话数据库行，保存已撤销。" +
            (configBytes?.let { "序列化会话配置：$it 字节。" } ?: "") +
            "请减少或分开普通世界书、RP 世界书、角色卡/预设内嵌资源，或拆分会话后重试。" +
            "这是本地数据库读取容量，不是模型或世界书激活预算。", cause
    )

/** The DAO must actually read the written row; a missing/mismatching row is not a successful save. */
internal fun requireConversationConfigReadback(expected: String?, actual: String?) {
    checkNotNull(actual) { "会话已不存在，保存未完成，请重新打开会话。" }
    check(expected == null || actual == expected) { "会话配置保存校验失败，请重新打开会话。" }
}
