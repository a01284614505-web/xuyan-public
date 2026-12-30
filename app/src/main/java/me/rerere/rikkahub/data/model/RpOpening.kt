package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.openingMessages
import me.rerere.rikkahub.data.rp.resetTavernState

/** Only an intact, unedited greeting node can be related to the original card slots.
 * The positional correspondence (including filtered blanks), not text equality as identity,
 * selects a slot; checking the whole rendered list only guards against manual changes. */
private fun Conversation.pristineOpeningCardIndex(): Int? {
    val rp = config?.takeIf { it.storyFork == null }?.rp ?: return null
    val node = messageNodes.singleOrNull() ?: return null
    val slots = rp.openingMessages().withIndex().filter { it.value.isNotBlank() }
    if (node.messages.any { !it.isRpOpening || !it.isSynthetic } ||
        node.messages.map { it.toText() } != slots.map { it.value }) return null
    return slots.getOrNull(node.selectIndex)?.index
}

/** Repair a stale legacy selection when reopening an intact greeting and keep the editor's
 * snapshot aligned with an explicit swipe. No history or user-created variant is rewritten. */
internal fun Conversation.syncRpOpeningSelection(): Conversation {
    val snapshot = config ?: return this
    val selected = pristineOpeningCardIndex() ?: return this
    return if (snapshot.rp.openingIndex == selected) this else
        copy(config = snapshot.copy(rp = snapshot.rp.copy(openingIndex = selected)))
}

/** Only the explicit editor save and its preview may populate a persisted empty chat.
 * Never replace user history, a fork, an edited opening, or deliberately removed alternatives. */
internal fun Conversation.withRpDraft(rp: RpConfig, initialMessages: List<UIMessage>): Conversation {
    val snapshot = checkNotNull(config)
    val old = snapshot.rp
    if (snapshot.storyFork != null) return copy(config = snapshot.copy(rp = rp, wasStory = true))
    if (!rp.enabled || rp.card == null) return withRpConfig(rp)
    val cardSlot = pristineOpeningCardIndex()
    // Legacy conversations could have a swipe selection different from the saved config.
    // Only an explicit different slot or replacement card overrides the actual selected slot.
    val effective = if (cardSlot != null && old.card == rp.card && old.openingIndex == rp.openingIndex)
        rp.copy(openingIndex = cardSlot) else rp
    val changed = old.card != effective.card || !old.enabled || old.openingIndex != effective.openingIndex ||
        old.profile.user != effective.profile.user || old.profile.character != effective.profile.character
    val allOpenings = effective.openingMessages()
    require(effective.openingIndex in allOpenings.indices) { "开场已不存在，请重新选择；原设置未被覆盖" }
    val openings = allOpenings.withIndex().filter { it.value.isNotBlank() }
    val selection = openings.indexOfFirst { it.index == effective.openingIndex }
    if (selection < 0) {
        // Starting an empty story without a greeting is valid. Replacing an existing
        // pristine greeting with a blank selection would desynchronise history/settings.
        check(cardSlot == null) { "开场为空，当前开场已保留；请选择其他开场" }
        return withRpConfig(effective)
    }
    val node = messageNodes.singleOrNull()
    val empty = messageNodes.isEmpty() && (!snapshot.rpOpeningConsumed || old.card != effective.card)
    val ordinaryChoices = old.card?.openings.orEmpty().filter { it.isNotBlank() }
    val untouchedDefault = newConversation && node != null &&
        (node.messages == initialMessages || (node.messages.firstOrNull() == initialMessages.firstOrNull() &&
            node.messages.map { it.toText() } == ordinaryChoices)) &&
        initialMessages.size == 1 && initialMessages.single().role == me.rerere.ai.core.MessageRole.ASSISTANT
    val previous = old.openingMessages().withIndex().filter { it.value.isNotBlank() }
    val pristine = cardSlot != null
    // Legacy single-opening format without a consumed marker can be expanded only when
    // the saved slot itself matches. A consumed node with removed greetings is not repaired.
    val incomplete = !snapshot.rpOpeningConsumed && node != null && node.messages.size == 1 &&
        node.currentMessage.isRpOpening && node.currentMessage.isSynthetic && previous.size > 1 &&
        previous.firstOrNull { it.index == old.openingIndex }?.value == node.currentMessage.toText()
    if (!empty && !untouchedDefault && !pristine && !incomplete) return withRpConfig(effective)
    if (!changed && !incomplete && !empty && !untouchedDefault) return withRpConfig(effective)
    val oldBySlot = if (pristine && old.card == effective.card) {
        previous.zip(checkNotNull(node).messages).associate { (slot, message) -> slot.index to message }
    } else emptyMap()
    val messages = openings.map { opening ->
        oldBySlot[opening.index]?.takeIf { it.toText() == opening.value }
            ?: UIMessage.assistant(opening.value).copy(isRpOpening = true, isSynthetic = true)
    }
    val first = node?.copy(messages = messages, selectIndex = selection)
        ?: MessageNode(messages = messages, selectIndex = selection)
    return copy(
        config = snapshot.copy(rp = effective, wasStory = true, rpOpeningConsumed = true),
        messageNodes = listOf(first),
    )
}

/** In ordinary chat retain assistant greeting semantics; alternatives are one node, never extra turns. */
internal fun Conversation.withAssistantGreetings(rp: RpConfig, preset: List<UIMessage>): Conversation {
    val card = rp.card
    if (card == null || !newConversation || messageNodes.isNotEmpty() ||
        preset.size != 1 || preset.single().toText() != card.firstMessage ||
        preset.single().role != me.rerere.ai.core.MessageRole.ASSISTANT ||
        card.alternateGreetings.none { it.isNotBlank() }
    ) return updateCurrentMessages(preset)
    val choices = listOfNotNull(preset.single().takeIf { card.firstMessage.isNotBlank() }) +
        card.alternateGreetings.filter { it.isNotBlank() }.map { UIMessage.assistant(it) }
    return copy(messageNodes = listOf(MessageNode(messages = choices)))
}

/** Compare only the editor-owned configuration, not script runtime state produced while a
 * sheet is open. Reject stale edits instead of overwriting a later preset/role/HTML setting. */
internal fun Conversation.requireRpDraftBasis(expected: RpConfig) {
    check((config?.rp ?: RpConfig()).resetTavernState() == expected.resetTavernState()) {
        "本会话 RP 配置已经变化，请关闭设置后重新打开，原配置未被覆盖"
    }
}
