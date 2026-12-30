package me.rerere.rikkahub.data.datastore

import kotlin.uuid.Uuid
import androidx.compose.runtime.Composable
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery

/**
 * Historical stock shapes only: never offered in the default catalog, recommendation UI, or add flow.
 * Retain exact stable IDs and persisted fields solely to avoid deleting edited/user-configured entries.
 */
private val legacyStockProviders = listOf(
    ProviderSetting.OpenAI(
        id = Uuid.parse("1b1395ed-b702-4aeb-8bc1-b681c4456953"),
        name = "AiHubMix",
        baseUrl = "https://aihubmix.com/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("2a05506f-3a59-450a-a493-33a82bc85a81"),
        name = "APIMart",
        baseUrl = "https://api.apimart.ai/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("56a94d29-c88b-41c5-8e09-38a7612d6cf8"),
        name = "硅基流动",
        baseUrl = "https://api.siliconflow.cn/v1",
        apiKey = "",
        builtIn = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("d5734028-d39b-4d41-9841-fd648d65440e"),
        name = "OpenRouter",
        baseUrl = "https://openrouter.ai/api/v1",
        apiKey = "",
        builtIn = true,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/credits",
            resultPath = "data.total_credits - data.total_usage",
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("386e0f29-8228-4512-affe-8fd8add82d88"),
        name = "Vercel AI Gateway",
        baseUrl = "https://ai-gateway.vercel.sh/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
        quotaQuery = QuotaQuery(
            enabled = true,
            url = "{{baseUrl}}/credits",
            resultPath = "balance",
        )
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("da93779f-3956-48cc-82ef-67bb482eaaf7"),
        name = "302.AI",
        baseUrl = "https://api.302.ai/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("aecf04fd-cb5c-4582-aed2-e8bf393923fd"),
        name = "随想AI网关",
        baseUrl = "https://sui-xiang.com/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("afbc54ad-807e-4455-9594-7d7a546356ad"),
        name = "MaruCode",
        baseUrl = "https://api.muteki.site/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
        useResponseApi = true,
    ),
    ProviderSetting.OpenAI(
        id = Uuid.parse("3de58b04-7ac6-4f25-8880-2e2638aeb1d6"),
        name = "STA1N API🍪",
        baseUrl = "https://sta1n.ai/v1",
        apiKey = "",
        enabled = true,
        builtIn = true,
    ),
).associateBy { it.id }

// This entry was only an optional recommendation, never automatically inserted.
private val legacyRecommendationOnlyIds = setOf(Uuid.parse("228e2443-f3bb-4222-970c-2c800aff514d"))
internal val retiredProviderCatalogIds = legacyStockProviders.keys + legacyRecommendationOnlyIds
private val noMarketing: @Composable () -> Unit = {}

private fun ProviderSetting.matchesLegacyStock(): Boolean {
    val stock = legacyStockProviders[id] ?: return false
    if (this !is ProviderSetting.OpenAI) return false
    // builtIn, description, shortDescription are transient. Compare every persisted field.
    return copyProvider(builtIn = stock.builtIn, description = stock.description,
        shortDescription = stock.shortDescription) == stock
}

private fun Settings.referencedRetiredProviderIds(): Set<Uuid> = buildSet {
    providers.forEach { owner ->
        owner.models.forEach { model ->
            model.providerOverwrite?.id?.let { add(it) }
        }
    }
    // Stock rows have no models; preserve suspicious direct UUID references conservatively.
    addAll(listOfNotNull(chatModelId, fastModelId, memoryModelId, imageGenerationModelId,
        translateModeId, ocrModelId, modelConfigurationOptIn, chatModelRollback?.previousModelId,
        chatModelRollback?.appliedModelId, memoryModelRollback?.previousModelId, memoryModelRollback?.appliedModelId))
    addAll(favoriteModels)
    assistants.mapNotNullTo(this) { it.chatModelId }
}

internal fun Settings.hasUnreviewedRetiredStock(): Boolean {
    val protected = retainedLegacyProviderIds + referencedRetiredProviderIds()
    return providers.any { it.id !in protected && it.matchesLegacyStock() }
}

/**
 * Unknown usage history (null) means demote and defer, not delete. A known local usage
 * result permits deleting only untouched, unreferenced, unconfigured stock. A retained
 * legacy identity remains retained even if the user later resets it to stock fields.
 */
internal fun Settings.withRetiredProviderCatalog(usedProviderIds: Set<Uuid>? = null): Settings {
    val protected = referencedRetiredProviderIds() + usedProviderIds.orEmpty()
    val retained = retainedLegacyProviderIds.toMutableSet()
    // A stock duplicate must not win over a configured entry with the same old ID
    // when ordinary settings normalization subsequently deduplicates IDs.
    val preferred = providers.filter { it.id in retiredProviderCatalogIds }.groupBy { it.id }
        .mapValues { (_, choices) -> choices.firstOrNull { !it.matchesLegacyStock() } ?: choices.first() }
    val seenLegacy = HashSet<Uuid>()
    val cleaned = providers.mapNotNull { original ->
        if (original.id !in retiredProviderCatalogIds) return@mapNotNull original
        if (!seenLegacy.add(original.id)) return@mapNotNull null
        val provider = preferred.getValue(original.id)
        val keep = provider.id in retained || provider.id in protected || !provider.matchesLegacyStock()
        if (keep) retained.add(provider.id)
        if (!keep && usedProviderIds != null) return@mapNotNull null
        // Historical marketing lambdas were injected by the catalog, not user-persisted data.
        provider.copyProvider(builtIn = false, description = noMarketing, shortDescription = noMarketing)
    }
    return copy(providers = cleaned, retainedLegacyProviderIds = retained)
}
