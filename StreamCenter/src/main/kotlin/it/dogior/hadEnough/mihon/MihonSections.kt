package it.dogior.hadEnough.mihon

import android.content.SharedPreferences
import com.lagradost.cloudstream3.SearchResponse
import eu.kanade.tachiyomi.source.model.MangasPage
import it.dogior.hadEnough.StreamCenterPlugin
import it.dogior.hadEnough.catalog.StreamCenterHomeImport
import it.dogior.hadEnough.catalog.StreamCenterHomeImports
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A search with filters saved by the user, shown as a Home row. */
internal data class MihonSavedSection(
    val key: String = UUID.randomUUID().toString().take(8),
    val pkg: String,
    val sourceId: Long,
    val sourceLabel: String,
    val name: String,
    val query: String,
    val filters: String,
    /** True when it also has a row in the "StreamCenter [Mihon]" provider. */
    val inProvider: Boolean,
) {
    val sectionKey: String get() = MihonSections.SAVED_PREFIX + key

    val description: String
        get() = listOf(query.takeIf(String::isNotBlank)?.let { "«$it»" }.orEmpty(), MihonFilters.describe(filters))
            .filter(String::isNotBlank).joinToString(", ")
}

/**
 * The lists of titles a Mihon source offers: popular, latest updates and the searches with filters saved
 * by the user. The same sections feed the Mihon provider and the Home of StreamCenter.
 */
internal object MihonSections {
    const val POPULAR = "popular"
    const val LATEST = "latest"
    const val SAVED_PREFIX = "saved:"
    const val POPULAR_TITLE = "Popolari"
    const val LATEST_TITLE = "Ultimi aggiornamenti"

    private const val KEY_SAVED = "mihonSavedSections"
    private const val KEY_SEARCH_FILTERS = "mihonSearchFilters"

    private val prefs: SharedPreferences? get() = StreamCenterPlugin.activeSharedPref

    // ---- Saved sections ----

    fun saved(): List<MihonSavedSection> = runCatching {
        val array = JSONArray(prefs?.getString(KEY_SAVED, null) ?: "[]")
        List(array.length()) { array.getJSONObject(it) }.map { item ->
            MihonSavedSection(
                key = item.getString("key"),
                pkg = item.getString("pkg"),
                sourceId = item.getString("source").toLong(),
                sourceLabel = item.optString("sourceLabel"),
                name = item.getString("name"),
                query = item.optString("query"),
                filters = item.optString("filters", MihonFilters.NONE),
                inProvider = item.optBoolean("inProvider", true),
            )
        }
    }.getOrDefault(emptyList())

    fun save(section: MihonSavedSection) {
        val current = saved()
        write(if (current.any { it.key == section.key }) current.map { if (it.key == section.key) section else it } else current + section)
    }

    /** Deletes a saved section, also from the Home of StreamCenter. */
    fun remove(section: MihonSavedSection) {
        removeFromHome { it.sectionKey == section.sectionKey && it.requestData == section.pkg }
        write(saved().filterNot { it.key == section.key })
    }

    /** Forgets everything that depends on an extension being uninstalled. */
    fun removeExtension(pkg: String) {
        removeFromHome { it.requestData == pkg }
        write(saved().filterNot { it.pkg == pkg })
        val filters = searchFilters()
        filters.keys().asSequence().toList()
            .filter { filters.optJSONObject(it)?.optString("pkg") == pkg }
            .forEach(filters::remove)
        prefs?.edit()?.putString(KEY_SEARCH_FILTERS, filters.toString())?.apply()
    }

    fun countOf(pkg: String): Int = saved().count { it.pkg == pkg } +
        homeImports().count { it.requestData == pkg && !it.sectionKey.startsWith(SAVED_PREFIX) }

    private fun homeImports() = StreamCenterHomeImports.read(prefs).filter { it.kind == StreamCenterHomeImports.MIHON }

    private fun removeFromHome(matches: (StreamCenterHomeImport) -> Boolean) =
        homeImports().filter(matches).forEach { StreamCenterHomeImports.remove(prefs, it.key) }

    private fun write(sections: List<MihonSavedSection>) {
        val array = JSONArray()
        sections.forEach { section ->
            array.put(JSONObject()
                .put("key", section.key)
                .put("pkg", section.pkg)
                .put("source", section.sourceId.toString())
                .put("sourceLabel", section.sourceLabel)
                .put("name", section.name)
                .put("query", section.query)
                .put("filters", section.filters)
                .put("inProvider", section.inProvider))
        }
        prefs?.edit()?.putString(KEY_SAVED, array.toString())?.apply()
    }

    // ---- Filters applied to CloudStream's search ----

    private fun searchFilters(): JSONObject =
        runCatching { JSONObject(prefs?.getString(KEY_SEARCH_FILTERS, null) ?: "{}") }.getOrDefault(JSONObject())

    fun searchFilters(sourceId: Long): String =
        searchFilters().optJSONObject(sourceId.toString())?.optString("filters")?.takeIf(String::isNotBlank) ?: MihonFilters.NONE

    fun setSearchFilters(loaded: MihonLoadedSource, filters: String) {
        val all = searchFilters()
        if (MihonFilters.count(filters) == 0) all.remove(loaded.id.toString())
        else all.put(loaded.id.toString(), JSONObject().put("pkg", loaded.pkg).put("filters", filters))
        prefs?.edit()?.putString(KEY_SEARCH_FILTERS, all.toString())?.apply()
    }

    // ---- Home of StreamCenter ----

    fun homeImport(loaded: MihonLoadedSource, sectionKey: String, title: String) = StreamCenterHomeImport(
        kind = StreamCenterHomeImports.MIHON,
        sourceKey = loaded.id.toString(),
        sourceName = loaded.label,
        sectionKey = sectionKey,
        title = title,
        requestData = loaded.pkg,
    )

    /** The sections of a source that can be added to the Home of StreamCenter. */
    fun homeImports(loaded: MihonLoadedSource): List<StreamCenterHomeImport> = buildList {
        add(homeImport(loaded, POPULAR, POPULAR_TITLE))
        if (loaded.supportsLatest) add(homeImport(loaded, LATEST, LATEST_TITLE))
        saved().filter { it.sourceId == loaded.id }.forEach { add(homeImport(loaded, it.sectionKey, it.name)) }
    }

    /** Whether an added section can load, without starting the extension. */
    fun isAvailable(section: StreamCenterHomeImport): Boolean = MihonExtensions.isUsable(section.requestData) &&
        (!section.sectionKey.startsWith(SAVED_PREFIX) || saved().any { it.sectionKey == section.sectionKey })

    suspend fun homePage(section: StreamCenterHomeImport, page: Int): Pair<List<SearchResponse>, Boolean> {
        val loaded = withContext(Dispatchers.IO) {
            section.sourceKey.toLongOrNull()?.let { MihonExtensions.findSource(it, section.requestData) }
        } ?: error("Fonte Mihon non installata o disattivata.")
        val result = page(loaded, section.sectionKey, page)
        return StreamCenterMihon.shared.cards(loaded, result.mangas) to result.hasNextPage
    }

    // ---- Titles ----

    suspend fun page(loaded: MihonLoadedSource, sectionKey: String, page: Int): MangasPage = when (sectionKey) {
        POPULAR -> withContext(Dispatchers.IO) { mihonCall { loaded.source.getPopularManga(page) } }
        LATEST -> withContext(Dispatchers.IO) { mihonCall { loaded.source.getLatestUpdates(page) } }
        else -> {
            val section = saved().firstOrNull { it.sectionKey == sectionKey } ?: error("Sezione Mihon eliminata.")
            search(loaded, section.query, section.filters, page)
        }
    }

    suspend fun search(loaded: MihonLoadedSource, query: String, filters: String, page: Int): MangasPage {
        val resolved = MihonFilters.resolve(loaded.source, filters)
        return withContext(Dispatchers.IO) { mihonCall { loaded.source.getSearchManga(page, query.trim(), resolved) } }
    }
}
