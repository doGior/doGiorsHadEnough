package it.dogior.hadEnough.catalog

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Extends a search to a second catalog when the first one does not have the exact title.
 * No results at all: the fallback replaces the primary search. Only similar titles: both are shown together.
 */
internal class StreamCenterSearchFallback<T> {
    private enum class Mode { PRIMARY, FALLBACK, BOTH }

    private class Route<T> {
        var mode = Mode.PRIMARY
        var primaryLastPage = Int.MAX_VALUE
        var fallbackLastPage = Int.MAX_VALUE
        var primaryItems = emptyList<T>()
    }

    private val routes = object : LinkedHashMap<String, Route<T>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Route<T>>?): Boolean = size > 32
    }

    suspend fun search(
        query: String,
        page: Int,
        enabled: Boolean,
        primary: suspend () -> Pair<List<T>, Boolean>,
        fallback: suspend (hasPrimaryResults: Boolean) -> Pair<List<T>, Boolean>,
        isExactMatch: (T) -> Boolean,
        isDuplicate: (known: List<T>, item: T) -> Boolean,
    ): Pair<List<T>, Boolean> {
        currentCoroutineContext().ensureActive()
        val empty = emptyList<T>() to false
        val key = query.trim()
        if (key.isEmpty() || page < 1) return empty
        val (route, mode) = synchronized(routes) {
            val current = if (page == 1) Route<T>().also { routes[key] = it } else routes[key]
            current to (current?.mode ?: Mode.PRIMARY)
        }
        if (mode == Mode.FALLBACK) return if (enabled) fallback(false) else empty

        val primaryResult = if (route == null || page <= synchronized(routes) { route.primaryLastPage }) {
            primary()
        } else {
            empty
        }
        currentCoroutineContext().ensureActive()
        if (!enabled || route == null) return primaryResult
        if (page == 1) {
            if (primaryResult.first.any(isExactMatch)) return primaryResult
        } else if (mode != Mode.BOTH) {
            return primaryResult
        }

        val fallbackResult = if (page <= synchronized(routes) { route.fallbackLastPage }) {
            fallback(primaryResult.first.isNotEmpty())
        } else {
            empty
        }
        if (page == 1 && fallbackResult.first.isEmpty()) return primaryResult
        val known = synchronized(routes) {
            if (page == 1) route.mode = if (primaryResult.first.isEmpty()) Mode.FALLBACK else Mode.BOTH
            if (!primaryResult.second) route.primaryLastPage = minOf(route.primaryLastPage, page)
            if (!fallbackResult.second) route.fallbackLastPage = minOf(route.fallbackLastPage, page)
            route.primaryItems = route.primaryItems + primaryResult.first
            route.primaryItems
        }
        val (exact, others) = fallbackResult.first
            .filterNot { item -> isDuplicate(known, item) }
            .partition(isExactMatch)
        return (exact + primaryResult.first + others) to (primaryResult.second || fallbackResult.second)
    }
}
