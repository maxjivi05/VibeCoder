package com.coding.assistant.agent.tools

internal data class SearchHit(val title: String, val url: String, val snippet: String)

internal object SearchRanker {
    private val stopWords = setOf(
        "what", "whats", "who", "why", "how", "when", "where", "which", "the", "a", "an",
        "is", "are", "was", "were", "does", "do", "did", "for", "of", "to", "in", "on",
        "and", "or", "vs", "with", "about", "can", "should", "it", "its", "this", "that",
    )

    fun rank(query: String, hits: List<SearchHit>): List<Pair<SearchHit, Int>> {
        if (hits.isEmpty()) return emptyList()
        val raw = query.lowercase().trim()
        val tokens = raw.split(Regex("[^a-z0-9.+#]+"))
            .filter { it.length >= 3 && it !in stopWords }
        val phrase = tokens.joinToString(" ").ifBlank { raw }
        val squashed = phrase.replace(Regex("[^a-z0-9]"), "")
        val tokenPatterns = tokens.map { Regex("""\b${Regex.escape(it)}\b""") }

        fun score(h: SearchHit): Int {
            val title = h.title.lowercase()
            val url = h.url.lowercase()
            val urlSquashed = url.replace(Regex("[^a-z0-9]"), "")
            val snippet = h.snippet.lowercase()
            var s = 0

            if (title.contains(phrase)) s += 100
            if (squashed.length >= 4 && urlSquashed.contains(squashed)) s += 80
            if (snippet.contains(phrase)) s += 30
            val slug = url.trimEnd('/').substringAfterLast('/').replace(Regex("[^a-z0-9]"), "")
            if (squashed.length >= 4 && slug == squashed) s += 60

            if (tokens.isNotEmpty()) {
                val haystack = "$title $url $snippet"
                val present = tokenPatterns.count { it.containsMatchIn(haystack) }
                val coverage = present.toDouble() / tokens.size
                s += (40.0 * coverage).toInt()
                if (coverage < 0.5 && !title.contains(phrase)) s -= 100
            }

            if (url.contains("github.com")) s += 25
            if (url.contains("wikipedia.org")) s += 10
            if (Regex("(docs?\\.|developer\\.|\\.dev/|readthedocs|npmjs\\.com|crates\\.io|pypi\\.org)")
                    .containsMatchIn(url)) s += 15
            return s
        }

        return hits.map { it to score(it) }.sortedByDescending { it.second }
    }
}
