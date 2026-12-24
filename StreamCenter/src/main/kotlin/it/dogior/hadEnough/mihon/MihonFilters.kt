package it.dogior.hadEnough.mihon

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import it.dogior.hadEnough.util.StreamCenterLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Turns the filters chosen for a source into text and back. Only the filters changed from the source's
 * defaults are kept, found again by group, name and type: sites add and move genres all the time, so
 * positions alone would not last.
 */
internal object MihonFilters {
    const val NONE = "[]"
    private const val RETRIES = 3
    private const val RETRY_DELAY_MS = 1_200L

    /** The filters changed in [filters] compared to [defaults], as text. */
    fun encode(filters: FilterList, defaults: FilterList): String {
        val original = flatten(defaults).mapValues { (_, filter) -> state(filter)?.toString() }
        val result = JSONArray()
        flatten(filters).forEach { (key, filter) ->
            val state = state(filter) ?: return@forEach
            if (state.toString() != original[key]) result.put(state.put("key", key))
        }
        return result.toString()
    }

    /** Applies saved filters to a fresh list and returns the ones the source no longer has. */
    fun apply(filters: FilterList, encoded: String): List<String> {
        val byKey = flatten(filters)
        return entries(encoded).mapNotNull { saved ->
            val key = saved.optString("key")
            val filter = byKey[key]
            if (filter != null && restore(filter, saved)) null else key
        }
    }

    /**
     * The source's filter list with the saved choices applied. Many extensions download genres after the
     * first request of the list, so if something is missing the list is asked again for a few seconds.
     */
    suspend fun resolve(source: Source, encoded: String): FilterList = withContext(Dispatchers.IO) {
        var filters = mihonCall { source.getFilterList() }
        if (count(encoded) == 0) return@withContext filters
        var missing = apply(filters, encoded)
        var attempt = 0
        while (missing.isNotEmpty() && attempt++ < RETRIES) {
            delay(RETRY_DELAY_MS)
            filters = mihonCall { source.getFilterList() }
            missing = apply(filters, encoded)
        }
        if (missing.isNotEmpty()) {
            StreamCenterLogger.logMenu(
                action = "Filtri Mihon non più disponibili",
                metadata = mapOf("fonte" to source.name, "filtri" to missing.size),
            )
            // Without any of its filters the section would show the whole catalog under a wrong name.
            check(missing.size < count(encoded)) { "I filtri salvati non esistono più in ${source.name}" }
        }
        filters
    }

    fun count(encoded: String): Int = entries(encoded).size

    /** Short description, e.g. "Azione, Fantasy, senza Horror, Ordina per: Popolarità". */
    fun describe(encoded: String): String = entries(encoded).joinToString(", ") { saved ->
        val name = saved.optString("name").trim().trimEnd(':')
        when (saved.optString("type")) {
            "check" -> if (saved.optBoolean("on")) name else "senza $name"
            "tri" -> if (saved.optInt("index") == Filter.TriState.STATE_EXCLUDE) "senza $name" else name
            "text" -> "$name: ${saved.optString("text")}"
            else -> listOf(name, saved.optString("label")).filter(String::isNotBlank).joinToString(": ")
        }
    }

    fun labels(filter: Filter.Select<*>): List<String> = filter.values.map { it.toString() }

    private fun entries(encoded: String): List<JSONObject> = runCatching {
        val array = JSONArray(encoded)
        List(array.length()) { array.getJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun flatten(filters: List<*>, group: String = ""): LinkedHashMap<String, Filter<*>> {
        val result = linkedMapOf<String, Filter<*>>()
        filters.filterIsInstance<Filter<*>>().forEach { filter ->
            if (filter is Filter.Group<*>) {
                flatten(filter.state, "$group${filter.name}/").forEach { (key, child) -> result[unique(result, key)] = child }
            } else {
                type(filter)?.let { result[unique(result, "$group${filter.name}|$it")] = filter }
            }
        }
        return result
    }

    private fun unique(known: Map<String, *>, key: String): String =
        if (key !in known) key else generateSequence(2) { it + 1 }.map { "$key#$it" }.first { it !in known }

    private fun type(filter: Filter<*>): String? = when (filter) {
        is Filter.Select<*> -> "select"
        is Filter.Text -> "text"
        is Filter.CheckBox -> "check"
        is Filter.TriState -> "tri"
        is Filter.Sort -> "sort"
        else -> null
    }

    private fun state(filter: Filter<*>): JSONObject? {
        val result = JSONObject().put("type", type(filter) ?: return null).put("name", filter.name)
        when (filter) {
            is Filter.Select<*> -> result.put("index", filter.state).put("label", labels(filter).getOrNull(filter.state).orEmpty())
            is Filter.Text -> result.put("text", filter.state)
            is Filter.CheckBox -> result.put("on", filter.state)
            is Filter.TriState -> result.put("index", filter.state)
            is Filter.Sort -> filter.state?.let { sort ->
                result.put("index", sort.index).put("label", filter.values.getOrNull(sort.index).orEmpty())
                    .put("ascending", sort.ascending)
            }
            else -> return null
        }
        return result
    }

    private fun restore(filter: Filter<*>, saved: JSONObject): Boolean {
        fun position(labels: List<String>): Int? {
            val label = saved.optString("label")
            return labels.indexOf(label).takeIf { it >= 0 }
                ?: saved.optInt("index", -1).takeIf { label.isBlank() && it in labels.indices }
        }
        when (filter) {
            is Filter.Select<*> -> filter.state = position(labels(filter)) ?: return false
            is Filter.Text -> filter.state = saved.optString("text")
            is Filter.CheckBox -> filter.state = saved.optBoolean("on")
            is Filter.TriState -> filter.state = saved.optInt("index")
            is Filter.Sort -> filter.state = if (!saved.has("index")) null else {
                Filter.Sort.Selection(position(filter.values.toList()) ?: return false, saved.optBoolean("ascending"))
            }
            else -> return false
        }
        return true
    }
}
