package it.dogior.hadEnough.mihon

import android.net.Uri
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.ui.result.getId
import com.lagradost.cloudstream3.utils.ExtractorLink
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import it.dogior.hadEnough.extensions.ExtensionCall
import it.dogior.hadEnough.manga.MangaReaderBook
import it.dogior.hadEnough.manga.MangaReaderChapter
import it.dogior.hadEnough.manga.MangaReaderDialog
import it.dogior.hadEnough.StreamCenterPlugin
import it.dogior.hadEnough.util.StreamCenterLogger
import it.dogior.hadEnough.util.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Mihon extensions inside CloudStream: for each source a home row with the popular titles, one with the
 * latest updates and the sections with filters saved by the user; search across the enabled sources,
 * chapters as episodes. CustomMedia makes the chapter click open the manga
 * player instead of a video player.
 */
class StreamCenterMihon : MainAPI() {
    override var name = "StreamCenter [Mihon]"
    override var mainUrl = "https://mihon.app"
    override var lang = "it"
    // CloudStream lists a provider only if one of its types is enabled in the preferred media; Custom media is
    // rarely enabled, so the provider also declares Others. Cards and details stay CustomMedia (manga reader).
    override val supportedTypes = setOf(TvType.CustomMedia, TvType.Others)
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val hasDownloadSupport = false

    override val mainPage: List<MainPageData>
        get() {
            val saved = MihonSections.saved().filter { it.inProvider }
            val titles = mutableMapOf<String, Int>()
            return MihonExtensions.enabledSources().flatMap { loaded ->
                buildList {
                    add(MihonSections.POPULAR to MihonSections.POPULAR_TITLE)
                    if (loaded.supportsLatest) add(MihonSections.LATEST to MihonSections.LATEST_TITLE)
                    saved.filter { it.sourceId == loaded.id }.forEach { add(it.sectionKey to it.name) }
                }.map { (key, name) ->
                    val title = "${loaded.label}: $name"
                    // CloudStream keeps one row per title.
                    val count = (titles[title] ?: 0) + 1
                    titles[title] = count
                    MainPageData(if (count == 1) title else "$title $count", "${loaded.id}|$key", false)
                }
            }
        }

    private suspend fun <T> logged(action: String, metadata: Map<String, Any?>, block: suspend () -> T): T =
        try {
            block()
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            StreamCenterLogger.logMenuError(action = action, throwable = error, metadata = metadata)
            throw error
        }

    private class MangaRef(val sourceId: Long, val mangaUrl: String, val title: String, val chapterUrl: String?)

    private fun encode(ref: MangaRef): String = Uri.Builder()
        .scheme(SCHEME).authority(ref.sourceId.toString())
        .appendQueryParameter("m", ref.mangaUrl)
        .appendQueryParameter("t", ref.title)
        .apply { ref.chapterUrl?.let { appendQueryParameter("c", it) } }
        .build().toString()

    private fun decode(value: String): MangaRef {
        // CloudStream "fixes" non-http addresses by putting mainUrl in front (https://mihon.app/streamcenter-mihon://…).
        val start = value.indexOf("$SCHEME://")
        check(start >= 0) { "Indirizzo Mihon non valido" }
        val uri = Uri.parse(value.substring(start))
        return MangaRef(
            sourceId = uri.authority?.toLongOrNull() ?: error("Fonte Mihon non valida"),
            mangaUrl = uri.getQueryParameter("m") ?: error("Titolo Mihon non valido"),
            title = uri.getQueryParameter("t").orEmpty(),
            chapterUrl = uri.getQueryParameter("c"),
        )
    }

    private fun source(id: Long): MihonLoadedSource =
        MihonExtensions.findSource(id) ?: throw ErrorLoadingException("Fonte Mihon non installata o disattivata.")

    private fun headersOf(loaded: MihonLoadedSource): Map<String, String>? =
        (loaded.source as? HttpSource)?.headers?.let { headers -> headers.names().associateWith { headers[it].orEmpty() } }

    private fun card(loaded: MihonLoadedSource, manga: SManga, withSource: Boolean): SearchResponse {
        KnownTitles.put(loaded.id, manga)
        val title = if (withSource) "${manga.title} · ${loaded.source.name}" else manga.title
        // Cards use Others: CloudStream drops Home and search items whose type is not among the enabled media
        // types, and Custom media usually is not. The details page stays CustomMedia, which opens the reader.
        return newTvSeriesSearchResponse(title, encode(MangaRef(loaded.id, manga.url, manga.title, null)), TvType.Others, fix = false) {
            posterUrl = manga.thumbnail_url
            posterHeaders = headersOf(loaded)
        }
    }

    /** Cards of this provider, also for the Home of StreamCenter: opening one always leads back here. */
    internal fun cards(loaded: MihonLoadedSource, mangas: List<SManga>): List<SearchResponse> =
        mangas.map { card(loaded, it, false) }.distinctBy { it.url }

    /**
     * CloudStream loads every row of the Home together and drops them all if one fails, so a site that is
     * down or a broken extension gives an empty row. With a single source the error is shown instead.
     */
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse =
        runCatchingCancellable {
            logged("Home Mihon non caricata", mapOf("sezione" to request.name, "pagina" to page)) {
                val sourceId = request.data.substringBefore('|').toLongOrNull() ?: throw ErrorLoadingException("Sezione non valida")
                withTimeoutOrNull(HOME_TIMEOUT_MS) {
                    val loaded = source(sourceId)
                    val result = MihonSections.page(loaded, request.data.substringAfter('|', MihonSections.POPULAR), page)
                    newHomePageResponse(request.name, cards(loaded, result.mangas), result.hasNextPage)
                } ?: throw ErrorLoadingException("Il sito non risponde")
            }
        }.getOrElse { error ->
            if (MihonExtensions.enabledSources().size <= 1) throw error
            newHomePageResponse(request.name, emptyList(), false)
        }

    override suspend fun search(query: String): List<SearchResponse> = searchPage(query, 1).first

    override suspend fun search(query: String, page: Int): SearchResponseList {
        val (items, hasNext) = searchPage(query, page)
        return newSearchResponseList(items, hasNext)
    }

    private suspend fun searchPage(query: String, page: Int): Pair<List<SearchResponse>, Boolean> {
        if (query.isBlank()) return emptyList<SearchResponse>() to false
        val sources = MihonExtensions.enabledSources()
        val results = supervisorScope {
            sources.map { loaded ->
                async(Dispatchers.IO) {
                    withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                        runCatchingCancellable {
                            loaded to MihonSections.search(loaded, query, MihonSections.searchFilters(loaded.id), page)
                        }.getOrNull()
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val items = results.flatMap { (loaded, result) -> result.mangas.map { card(loaded, it, sources.size > 1) } }
        return items to results.any { it.second.hasNextPage }
    }

    override suspend fun load(url: String): LoadResponse = logged("Scheda Mihon non caricata", mapOf("indirizzo" to url)) {
        loadDetails(url)
    }

    private suspend fun loadDetails(url: String): LoadResponse {
        val ref = decode(url)
        val loaded = source(ref.sourceId)
        val known = KnownTitles.get(ref.sourceId, ref.mangaUrl)
        val start = (known?.copy() ?: SManga.create()).apply {
            this.url = ref.mangaUrl
            title = ref.title
        }
        val update = withContext(Dispatchers.IO) { mihonCall { loaded.source.getMangaUpdate(start, emptyList(), true, true) } }
        val manga = MihonMetadata.complete(withContext(Dispatchers.IO) { mihonCall { update.manga() } }, known)
        val title = manga.title.ifBlank { ref.title }
        val chapters = withContext(Dispatchers.IO) { mihonCall { update.chapters() } }.asReversed()
            .onEach { prepare(loaded, it, start, title) }
        val genres = manga.genres.ifEmpty { manga.genre?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty() }
        val related = related(loaded, update, ref)
        val response = newTvSeriesLoadResponse(title, url, TvType.CustomMedia,
            chapters.mapIndexed { index, chapter ->
                newEpisode(encode(MangaRef(ref.sourceId, ref.mangaUrl, title, chapter.url))) {
                    name = chapter.name.ifEmpty { null }
                    episode = index + 1
                    date = chapter.date_upload.takeIf { it > 0 }
                    description = MihonMetadata.chapterDescription(chapter)
                    posterUrl = chapter.thumbnail?.url
                }
            },
        ) {
            posterUrl = manga.thumbnail_url
            backgroundPosterUrl = manga.banner
            posterHeaders = headersOf(loaded)
            plot = MihonMetadata.plot(manga)
            tags = genres
            score = manga.rating?.let { Score.from(it.score, 100) }
            contentRating = MihonMetadata.contentRating(manga)
            recommendations = related
            showStatus = when (manga.status) {
                SManga.ONGOING -> ShowStatus.Ongoing
                SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> ShowStatus.Completed
                else -> null
            }
        }
        val isStrip = manga.readingMode == SManga.ReadingMode.LongStrip || genres.any { it.lowercase() in STRIP_GENRES }
        ChapterCache.put(ref, Chapters(chapters, isStrip, pageId = response.getId()))
        return response
    }

    /** Like Mihon, lets the extension complete each chapter (name, number, scanlators) before it is shown. */
    private fun prepare(loaded: MihonLoadedSource, chapter: SChapter, manga: SManga, title: String) {
        runCatching { mihonCall { (loaded.source as? HttpSource)?.prepareNewChapter(chapter, manga) } }
        chapter.name = MihonMetadata.chapterName(chapter, title)
    }

    /** Related titles are an extra request: the page does not wait long for them, nor fail without them. */
    private suspend fun related(loaded: MihonLoadedSource, update: SMangaUpdate, ref: MangaRef): List<SearchResponse>? {
        val request = update.related ?: return null
        val titles = withTimeoutOrNull(RELATED_TIMEOUT_MS) {
            runCatchingCancellable { withContext(Dispatchers.IO) { mihonCall { request() } } }.getOrNull()
        } ?: return null
        return cards(loaded, titles.filter { it.url != ref.mangaUrl }).ifEmpty { null }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        if (currentCoroutineContext()[ExtensionCall.Key] != null) return false
        if (isCasting) throw ErrorLoadingException("La lettura dei manga non supporta Chromecast.")
        val ref = decode(data)
        val chapterUrl = ref.chapterUrl ?: throw ErrorLoadingException("Capitolo non valido")
        val loaded = source(ref.sourceId)
        val cached = ChapterCache.get(ref) ?: withContext(Dispatchers.IO) {
            val start = SManga.create().apply {
                url = ref.mangaUrl
                title = ref.title
            }
            Chapters(
                mihonCall { loaded.source.getMangaUpdate(start, emptyList(), false, true).chapters() }.asReversed(),
                isStrip = false,
                pageId = null,
            )
        }.also { ChapterCache.put(ref, it) }
        val chapters = cached.list
        val index = chapters.indexOfFirst { it.url == chapterUrl }
        if (index < 0) throw ErrorLoadingException("Questo capitolo non è più disponibile.")
        val reader = MihonReaderSource(loaded, chapters)
        val book = MangaReaderBook(
            id = "mihon:${ref.sourceId}:${ref.mangaUrl}",
            title = ref.title,
            chapters = chapters.mapIndexed { i, chapter ->
                MangaReaderChapter(chapter.name, reader.chapterKeys[i], id = chapter.url, episodeId = cached.episodeId(i))
            },
            isManhwa = cached.isStrip,
        )
        val pages = withContext(Dispatchers.IO) { reader.pages(reader.chapterKeys[index]) }
        withContext(Dispatchers.Main) {
            val activity = CommonActivity.activity
                ?: throw ErrorLoadingException("Apri il manga da CloudStream per leggere il capitolo.")
            check(!activity.isFinishing && !activity.isDestroyed) { "La schermata è stata chiusa." }
            MangaReaderDialog(activity, StreamCenterPlugin.activeSharedPref, reader, book, index, pages).show()
        }
        return true
    }

    /**
     * Chapters of a title; [isStrip] when the genres say it is drawn as one long vertical strip.
     * [pageId] is the id CloudStream gives to the details page, null when that page was not loaded.
     */
    private class Chapters(val list: List<SChapter>, val isStrip: Boolean, private val pageId: Int?) {
        /** Id CloudStream gives to a chapter: page id + episode number + 1. loadDetails numbers episodes from 1. */
        fun episodeId(index: Int): Int? = pageId?.let { it + (index + 1) + 1 }
    }

    /** Keeps the chapter list of the last opened titles, so opening a chapter needs no new request. */
    private object ChapterCache {
        private val entries = object : LinkedHashMap<String, Chapters>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chapters>?) = size > 8
        }

        private fun key(ref: MangaRef) = "${ref.sourceId}|${ref.mangaUrl}"

        fun get(ref: MangaRef): Chapters? = synchronized(entries) { entries[key(ref)] }

        fun put(ref: MangaRef, chapters: Chapters) {
            synchronized(entries) { entries[key(ref)] = chapters }
        }
    }

    /** What the lists said about the last titles shown: details may leave out the cover or need the source's memo. */
    private object KnownTitles {
        private val entries = object : LinkedHashMap<String, SManga>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SManga>?) = size > 300
        }

        fun get(sourceId: Long, mangaUrl: String): SManga? = synchronized(entries) { entries["$sourceId|$mangaUrl"] }

        fun put(sourceId: Long, manga: SManga) {
            synchronized(entries) { entries["$sourceId|${manga.url}"] = manga }
        }
    }

    internal companion object {
        private const val SCHEME = "streamcenter-mihon"
        private const val SEARCH_TIMEOUT_MS = 20_000L
        private const val HOME_TIMEOUT_MS = 20_000L
        private const val RELATED_TIMEOUT_MS = 8_000L
        private val STRIP_GENRES = setOf("manhwa", "manhua", "webtoon", "webtoons", "long strip")

        /** The provider registered in CloudStream. */
        val shared by lazy { StreamCenterMihon() }

        fun handles(url: String): Boolean = "$SCHEME://" in url
    }
}
