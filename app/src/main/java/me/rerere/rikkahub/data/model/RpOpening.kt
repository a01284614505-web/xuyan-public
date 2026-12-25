package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.rp.RpConfig
import me.rerere.rikkahub.data.rp.openingMessages

/** Only the explicit editor save and its preview may populate a persisted empty chat.
 * Never replace user history, a fork, or an edited opening. */
internal fun Conversation.withRpDraft(rp: RpConfig, initialMessages: List<UIMessage>): Conversation {
    val snapshot = checkNotNull(config)
    val old = snapshot.rp
    if (snapshot.storyFork != null) return copy(config = snapshot.copy(rp = rp, wasStory = true))
    if (!rp.enabled || rp.card == null) return withRpConfig(rp)
    val changed = old.card != rp.card || !old.enabled || old.openingIndex != rp.openingIndex ||
        old.profile.user != rp.profile.user || old.profile.character != rp.profile.character
    val openings = rp.openingMessages().withIndex().filter { it.value.isNotBlank() }
    val selection = openings.indexOfFirst { it.index == rp.openingIndex }
    if (selection < 0) return withRpConfig(rp)
    val node = messageNodes.singleOrNull()
    val empty = messageNodes.isEmpty() && (!snapshot.rpOpeningConsumed || old.card != rp.card)
    val ordinaryChoices = old.card?.openings.orEmpty().filter { it.isNotBlank() }
    val untouchedDefault = newConversation && node != null &&
        (node.messages == initialMessages || (node.messages.firstOrNull() == initialMessages.firstOrNull() &&
            node.messages.map { it.toText() } == ordinaryChoices)) &&
        initialMessages.size == 1 && initialMessages.single().role == me.rerere.ai.core.MessageRole.ASSISTANT
    val previous = old.openingMessages().filter { it.isNotBlank() }
    val pristine = node != null && node.messages.isNotEmpty() &&
        node.messages.all { it.isRpOpening && it.isSynthetic } &&
        node.messages.map { it.toText() } == previous
    val incomplete = node != null && node.messages.size == 1 && node.currentMessage.isRpOpening &&
        node.currentMessage.isSynthetic && node.currentMessage.toText() in previous && previous.size > 1
    if (!empty && !untouchedDefault && !pristine && !incomplete) return withRpConfig(rp)
    if (!changed && !incomplete && !empty && !untouchedDefault) return withRpConfig(rp)
    val messages = openings.mapIndexed { index, opening ->
        node?.messages?.getOrNull(index)?.takeIf { it.isRpOpening && it.toText() == opening.value }
            ?: UIMessage.assistant(opening.value).copy(isRpOpening = true, isSynthetic = true)
    }
    val first = node?.copy(messages = messages, selectIndex = selection)
        ?: MessageNode(messages = messages, selectIndex = selection)
    return copy(
        config = snapshot.copy(rp = rp, wasStory = true, rpOpeningConsumed = true),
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
