package me.rerere.rikkahub.data.sync.importer

import me.rerere.ai.provider.ProviderSetting

internal fun ProviderSetting.importIdentity() = when (this) {
    is ProviderSetting.OpenAI -> Triple("openai", baseUrl.trimEnd('/'), apiKey)
    is ProviderSetting.Google -> Triple("google", baseUrl.trimEnd('/'), apiKey)
    is ProviderSetting.Claude -> Triple("claude", baseUrl.trimEnd('/'), apiKey)
    is ProviderSetting.Account -> Triple("account", id.toString(), "")
}

// Check again against live settings at commit. Never replace a user's edited provider.
internal fun List<ProviderSetting>.newProvidersFor(existing: List<ProviderSetting>): List<ProviderSetting> {
    val ids = existing.associate { it.id to it.importIdentity() }.toMutableMap()
    val identities = ids.values.toMutableSet()
    return filter { provider ->
        val key = provider.importIdentity()
        require(provider.id !in ids || ids[provider.id] == key) {
            "Provider ID conflict. Existing credentials have been preserved."
        }
        ids[provider.id] = key
        identities.add(key)
    }
}
