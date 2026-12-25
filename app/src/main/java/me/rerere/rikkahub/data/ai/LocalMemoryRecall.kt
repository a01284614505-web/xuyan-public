package me.rerere.rikkahub.data.ai

import me.rerere.rikkahub.data.model.MemorySource
import java.text.Normalizer
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Local BM25 + corpus-trained truncated SVD (LSA). No network, pretrained model, cache or synthetic vectors. */
object LocalMemoryRecall {
    data class Document(val path: String, val text: String, val sources: List<MemorySource>, val entryId: String? = null)
    data class Hit(val document: Document, val score: Double, val lexical: Double, val semantic: Double)
    data class Result(
        val hits: List<Hit>,
        val semanticStatus: String,
        val semanticDocuments: Int,
        val dimensions: Int,
        val totalDocuments: Int,
    )

    fun search(documents: List<Document>, query: String, limit: Int = 15): Result {
        val docs = documents.distinctBy { canonical(it.text) }
        if (query.isBlank() || docs.isEmpty()) return Result(emptyList(), "empty_query_or_corpus", 0, 0, docs.size)
        val bags = docs.map { tokens(it.text).groupingBy { token -> token }.eachCount() }
        val q = tokens(query.take(500)).toSet()
        val df = mutableMapOf<String, Int>()
        bags.forEach { bag -> bag.keys.forEach { df[it] = (df[it] ?: 0) + 1 } }
        val averageLength = bags.map { it.values.sum() }.average().coerceAtLeast(1.0)
        val lexical = bags.map { bag ->
            q.sumOf { term ->
                val frequency = (bag[term] ?: 0).toDouble()
                val count = df[term] ?: 0
                val idf = ln(1.0 + (docs.size - count + 0.5) / (count + 0.5))
                val length = bag.values.sum()
                idf * frequency * 2.2 / (frequency + 1.2 * (0.25 + 0.75 * length / averageLength))
            }
        }
        // All documents participate in full-text ranking. Bound only the dense decomposition.
        val lexicalOrder = docs.indices.filter { lexical[it] > 0 }.sortedByDescending { lexical[it] }
        val selected = (lexicalOrder.take(80) + docs.indices).distinct().take(160)
        val vocabulary = selected.flatMap { bags[it].keys }.distinct()
            .sortedWith(compareByDescending<String> { df[it] ?: 0 }.thenBy { it }).take(4096)
        val semantic = DoubleArray(docs.size)
        var dimensions = 0
        var status = "insufficient_corpus"
        if (selected.size >= 6 && vocabulary.size >= 8) {
            val termIds = vocabulary.withIndex().associate { it.value to it.index }
            fun weighted(bag: Map<String, Int>): Map<Int, Double> {
                val raw = bag.mapNotNull { (term, count) ->
                    termIds[term]?.let { it to ((1.0 + ln(count.toDouble())) * ln(1.0 + docs.size.toDouble() / (df[term] ?: 1))) }
                }.toMap()
                val norm = sqrt(raw.values.sumOf { it * it }).coerceAtLeast(1e-12)
                return raw.mapValues { it.value / norm }
            }
            val vectors = selected.map { weighted(bags[it]) }
            val queryVector = weighted(tokens(query.take(500)).groupingBy { it }.eachCount())
            val n = vectors.size
            val gram = Array(n) { i -> DoubleArray(n) { j -> sparseDot(vectors[i], vectors[j]) } }
            val eigenvectors = mutableListOf<DoubleArray>()
            val eigenvalues = mutableListOf<Double>()
            // Orthogonal power iteration on D D^T obtains the left singular vectors without dependencies.
            repeat(minOf(8, (n - 1) / 2)) { component ->
                var vector = DoubleArray(n) { i -> sin((i + 1.0) * (component + 1.7)) }
                repeat(40) {
                    val next = DoubleArray(n) { i -> dot(gram[i], vector) }
                    eigenvectors.forEach { previous ->
                        val projection = dot(next, previous)
                        next.indices.forEach { i -> next[i] -= projection * previous[i] }
                    }
                    val norm = sqrt(dot(next, next))
                    vector = if (norm > 1e-10) DoubleArray(n) { next[it] / norm } else DoubleArray(n)
                }
                val value = dot(vector, DoubleArray(n) { i -> dot(gram[i], vector) })
                if (value > 1e-8) { eigenvectors += vector; eigenvalues += value }
            }
            dimensions = eigenvectors.size
            val overlaps = vectors.map { sparseDot(it, queryVector) }
            val queryLatent = DoubleArray(dimensions) { k ->
                eigenvectors[k].indices.sumOf { i -> eigenvectors[k][i] * overlaps[i] } / sqrt(eigenvalues[k])
            }
            val queryNorm = sqrt(dot(queryLatent, queryLatent))
            val linkedCorpus = gram.indices.any { i -> (0 until i).any { j -> gram[i][j] > 1e-8 } }
            status = when {
                !linkedCorpus || dimensions < 2 -> "insufficient_cooccurrence"
                queryNorm < 1e-10 -> "query_out_of_vocabulary"
                else -> "local_lsa"
            }
            if (status == "local_lsa") selected.forEachIndexed { row, originalIndex ->
                val latent = DoubleArray(dimensions) { k -> sqrt(eigenvalues[k]) * eigenvectors[k][row] }
                val norm = sqrt(dot(latent, latent))
                if (norm > 1e-10) semantic[originalIndex] = (dot(latent, queryLatent) / (norm * queryNorm)).coerceIn(-1.0, 1.0)
            }
        }
        val semanticOrder = docs.indices.filter { semantic[it] > 0.15 }.sortedByDescending { semantic[it] }
        val fused = mutableMapOf<Int, Double>()
        listOf(lexicalOrder, semanticOrder).forEach { order ->
            order.forEachIndexed { rank, index -> fused[index] = (fused[index] ?: 0.0) + 1.0 / (60 + rank + 1) }
        }
        val hits = fused.entries.sortedWith(compareByDescending<Map.Entry<Int, Double>> { it.value }.thenBy { it.key })
            .take(limit.coerceIn(1, 30)).map { (index, score) -> Hit(docs[index], score, lexical[index], max(0.0, semantic[index])) }
        return Result(hits, status, selected.size, dimensions, docs.size)
    }

    private fun sparseDot(a: Map<Int, Double>, b: Map<Int, Double>): Double =
        if (a.size <= b.size) a.entries.sumOf { (key, value) -> value * (b[key] ?: 0.0) } else sparseDot(b, a)
    private fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it] * b[it] }
    private fun canonical(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)
        .replace(Regex("^\\s*[-*+]\\s+(?:\\[stated]\\s*)?"), "").lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
    private fun tokens(text: String): List<String> = buildList {
        Regex("[\\p{L}\\p{N}]+").findAll(canonical(text)).forEach { match ->
            val word = match.value
            if (word.any { it in '\u3400'..'\u9fff' }) {
                word.forEach { add(it.toString()) }
                word.windowed(2).forEach { add(it) }
            } else add(word)
        }
    }
}
