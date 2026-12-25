package me.rerere.ai.provider

/** Local deterministic query-focused extractive ranking. It never calls a model. */
object ExtractiveSearchPreview {
    private val tokens = Regex("[\\p{IsHan}]+|[A-Za-z0-9]{2,}")
    private val boundaries = Regex("[^。！？!?；;\\n.]+[。！？!?；;\\n.]*")
    private val stop = setOf("the", "of", "and", "is", "in", "to", "for", "with", "that", "this", "are")
    private fun terms(text: String): Set<String> = buildSet {
        for (match in tokens.findAll(text.lowercase())) {
            val s = match.value
            if (Character.UnicodeScript.of(s.codePointAt(0)) == Character.UnicodeScript.HAN) {
                val cps = s.codePoints().toArray()
                if (cps.size == 1) add(s) else for (i in 0 until cps.lastIndex) add(String(cps, i, 2))
            } else if (s !in stop) add(s)
            if (size >= 256) break
        }
    }
    private fun String.takeCharacters(n: Int): String = substring(0, offsetByCodePoints(0, minOf(n, codePointCount(0, length))))

    fun extract(text: String, query: String, title: String, maxCharacters: Int): String {
        val limit = maxCharacters.coerceIn(1, 10_000)
        val source = text.takeCharacters(16_000)
        if (source.codePointCount(0, source.length) <= limit && source.length == text.length) return source
        val chunks = mutableListOf<String>()
        for (match in boundaries.findAll(source)) {
            var sentence = match.value.trim()
            while (sentence.isNotEmpty() && chunks.size < 256) {
                val head = sentence.takeCharacters(250)
                chunks += head
                sentence = sentence.substring(head.length).trimStart()
            }
            if (chunks.size >= 256) break
        }
        if (chunks.isEmpty()) return source.takeCharacters(limit)
        val queryTerms = terms(query).take(64).toSet()
        val titleTerms = terms(title).take(64).toSet()
        val chunkTerms = chunks.map(::terms)
        val frequencies = mutableMapOf<String, Int>()
        chunkTerms.forEach { terms -> terms.forEach { frequencies[it] = (frequencies[it] ?: 0) + 1 } }
        val common = frequencies.entries.filter { it.value > 1 }.sortedByDescending { it.value }.take(16).map { it.key }.toSet()
        val ranked = chunks.indices.sortedWith(compareByDescending<Int> { i ->
            val ts = chunkTerms[i]
            ts.count { it in queryTerms } * 12.0 + ts.count { it in titleTerms } * 5.0 +
                ts.count { it in common } * 0.6 + 2.0 / (1 + i)
        }.thenBy { it })
        val chosen = mutableListOf<Pair<Int, String>>()
        var remaining = limit
        for (index in ranked) {
            if (remaining <= 0) break
            val ts = chunkTerms[index]
            if (chosen.any { (i, _) ->
                val other = chunkTerms[i]
                chunks[i] == chunks[index] || (ts.size >= 4 && other.size >= 4 &&
                    ts.count { it in other }.toDouble() / (ts + other).size >= 0.85)
            }) continue
            if (chosen.isNotEmpty()) remaining -= 1
            if (remaining <= 0) break
            val part = chunks[index].takeCharacters(remaining)
            chosen += index to part
            remaining -= part.codePointCount(0, part.length)
        }
        return chosen.sortedBy { it.first }.joinToString("…") { it.second }
    }
}
