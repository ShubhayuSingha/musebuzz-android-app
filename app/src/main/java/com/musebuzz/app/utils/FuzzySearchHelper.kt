package com.musebuzz.app.utils

import com.musebuzz.app.data.SearchManager

object FuzzySearchHelper {

    /**
     * Filters and relevance-scores an in-memory list of items against a query string.
     * Evaluates multiple candidate string fields (e.g. title, artist, album).
     * Supports multi-token input, substring matches, and typo tolerance (Levenshtein distance).
     */
    fun <T> filterList(
        items: List<T>,
        query: String,
        fieldsExtractor: (T) -> List<String?>
    ): List<T> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return items

        val normQuery = SearchManager.normalizeText(trimmed)
        if (normQuery.isBlank()) return items

        val tokens = normQuery.split(" ").filter { it.isNotBlank() }

        val scored = items.mapNotNull { item ->
            val fields = fieldsExtractor(item).mapNotNull { it?.let { SearchManager.normalizeText(it) } }
            if (fields.isEmpty()) return@mapNotNull null

            var totalScore = 0.0

            for (field in fields) {
                // Exact match
                if (field == normQuery) totalScore += 60.0
                else if (field.startsWith(normQuery)) totalScore += 35.0
                else if (field.contains(normQuery)) totalScore += 20.0

                // Token checks
                for (tok in tokens) {
                    if (field.contains(tok)) {
                        totalScore += 15.0
                    } else if (SearchManager.isFuzzyMatch(tok, field)) {
                        totalScore += 10.0
                    }
                }
            }

            if (totalScore > 0.0) Pair(item, totalScore) else null
        }

        // Return sorted by highest relevance score
        return scored.sortedByDescending { it.second }.map { it.first }
    }
}
