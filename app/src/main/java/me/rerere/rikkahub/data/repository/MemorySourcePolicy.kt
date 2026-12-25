package me.rerere.rikkahub.data.repository

import me.rerere.rikkahub.data.db.entity.MemoryFileEntity
import me.rerere.rikkahub.data.model.MemoryExclusion
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.MemorySource
import me.rerere.rikkahub.data.model.metadataOrNull

/** Fresh extraction remains behind the library watermark; retained sources use exact exclusions when known. */
internal data class MemorySourcePolicy(
    val freshAfter: Long,
    val legacyAfter: Long,
    val blocked: Set<MemorySource>,
)

internal fun List<MemoryFileEntity>.sourcePolicy(): MemorySourcePolicy {
    var freshAfter = 0L
    var legacyAfter = 0L
    val blocked = mutableSetOf<MemorySource>()
    forEach { row ->
        freshAfter = maxOf(freshAfter, row.excludedAt)
        val metadata = MemoryFile(row.path, row.content, row.updatedAt).metadataOrNull
        blocked += metadata?.entries.orEmpty().filter { it.revoked }.map { it.source }
        val exclusion = metadata?.exclusion
        if (exclusion == null || exclusion.at != row.excludedAt) {
            // Old tombstones lack enough information to scope forgetting safely. Never infer an allowlist.
            legacyAfter = maxOf(legacyAfter, row.excludedAt)
        } else {
            legacyAfter = maxOf(legacyAfter, exclusion.unknownBefore)
            blocked += exclusion.forgottenSources
            if (row.status == MemoryFileEntity.ARCHIVED) {
                blocked += exclusion.archivedSources
                if (exclusion.archiveUnknown) legacyAfter = maxOf(legacyAfter, exclusion.at)
            }
        }
    }
    return MemorySourcePolicy(freshAfter, legacyAfter, blocked)
}

/** No evidence is invented: these are exclusions derived only from already recorded references. */
internal fun MemoryFile.exclusionAfter(
    previousExcludedAt: Long,
    now: Long,
    archive: Boolean = false,
    removedLines: Set<String>? = null,
): MemoryExclusion {
    val metadata = metadataOrNull
    val previous = metadata?.exclusion?.takeIf { it.at == previousExcludedAt }
    val historicalUnknown = previous?.unknownBefore ?: previousExcludedAt
    val entries = metadata?.entries.orEmpty()
    val attached = (sources + entries.map { it.source }).distinct()
    val removedEntries = removedLines?.let { lines -> entries.filter { it.text in lines && !it.revoked } }
    val mapped = removedLines != null && removedLines.isNotEmpty() && removedLines.all { line ->
        removedEntries.orEmpty().any { it.text == line }
    }
    val affected = if (mapped) removedEntries.orEmpty().map { it.source }.distinct() else attached
    // Empty provenance or a possibly truncated legacy file-level list cannot justify a scoped exception.
    val precise = metadata != null && (mapped || (attached.isNotEmpty() && sources.size < 100))
    return MemoryExclusion(
        at = now,
        forgottenSources = (previous?.forgottenSources.orEmpty() + if (archive) emptyList() else affected).distinct(),
        unknownBefore = maxOf(historicalUnknown, if (!archive && !precise) now else 0),
        archivedSources = if (archive) attached else emptyList(),
        archiveUnknown = archive && !precise,
    )
}
