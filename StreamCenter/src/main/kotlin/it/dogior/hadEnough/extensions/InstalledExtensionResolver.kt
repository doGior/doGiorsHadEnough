package it.dogior.hadEnough.extensions

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.syncproviders.SyncIdName
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import it.dogior.hadEnough.cache.ExpiringCache
import it.dogior.hadEnough.playback.DuplicateLinks
import it.dogior.hadEnough.playback.PlaybackLinkIdentity
import it.dogior.hadEnough.playback.siteLabelOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import okhttp3.Interceptor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal object ExtensionCall : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<ExtensionCall>
}

internal object InstalledExtensionResolver {
    const val CONCURRENCY = 3
    private const val PROVIDER_TIMEOUT_MS = 70_000L
    private const val PERFORMANCE_TIMEOUT_MS = 15_000L
    private const val REQUEST_TIMEOUT_MS = 10_000L
    private const val LOAD_TIMEOUT_MS = 20_000L
    private const val SEARCH_TIMEOUT_MS = 25_000L
    private const val LINKS_TIMEOUT_MS = 50_000L
    private const val MAX_ATTEMPTS = 5
    private val syncNames = mapOf(
        "anilist" to SyncIdName.Anilist,
        "mal" to SyncIdName.MyAnimeList,
        "kitsu" to SyncIdName.Kitsu,
        "imdb" to SyncIdName.Imdb,
    )
    /** Sites seen in the results of each extension: more than one means that it collects several sources. */
    private val sitesOf = ConcurrentHashMap<String, MutableSet<String>>()
    private val linkOwners = ExpiringCache<List<Any>, Pair<MainAPI, ExtractorLink>>(512, 6 * 60 * 60_000L)
    private val verifierOwners = ExpiringCache<String, MainAPI>(512, 6 * 60 * 60_000L)

    private fun linkKey(link: ExtractorLink): List<Any> =
        listOf(link.source, link.name, link.url, link.referer, link.headers.toMap(), link.extractorData.orEmpty())

    fun videoInterceptor(link: ExtractorLink): Interceptor? {
        val (provider, originalLink) = linkOwners[linkKey(link)] ?: return null
        return provider.getVideoInterceptor(originalLink)
    }

    fun retainLinkOwner(original: ExtractorLink, playbackLink: ExtractorLink) {
        linkOwners[linkKey(original)]?.let { linkOwners.put(linkKey(playbackLink), it) }
    }

    suspend fun verify(extractorData: String?) {
        val provider = extractorData?.let { verifierOwners[it] } ?: return
        withContext(ExtensionCall) {
            providerCall("verifica", { _, _ -> }) { provider.extractorVerifierJob(extractorData) }
        }
    }

    suspend fun resolve(
        extension: InstalledExtension,
        context: ExtensionPlaybackContext,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        performanceMode: Boolean = false,
        onError: (String, Throwable) -> Unit = { _, _ -> },
        onSkippedForCasting: () -> Unit = {},
    ): Boolean {
        suspend fun resolveSource(source: InstalledExtensionSource) =
            resolve(source, context, isCasting, subtitleCallback, callback, performanceMode, onError, onSkippedForCasting)
        if (performanceMode) return extension.sources.any { resolveSource(it) }
        val slots = Semaphore(CONCURRENCY)
        return coroutineScope {
            extension.sources.map { source -> async { slots.withPermit { resolveSource(source) } } }.awaitAll().any { it }
        }
    }

    /** One way to reach the title inside an extension: the address of its page and what identified it. */
    private class Route(val url: String, val idKind: String? = null) {
        val site: String = siteLabelOf(url).orEmpty()
        val isCatalogue: Boolean get() = idKind != null
    }

    /** The pages found on one site: they are tried one at a time, until one of them gives links. */
    private class Site {
        val lock = Mutex()
        var attempts = 0
        var solved = false
    }

    suspend fun resolve(
        source: InstalledExtensionSource,
        context: ExtensionPlaybackContext,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
        performanceMode: Boolean = false,
        onError: (String, Throwable) -> Unit = { _, _ -> },
        onSkippedForCasting: () -> Unit = {},
    ): Boolean {
        if (currentCoroutineContext()[ExtensionCall.Key] != null) return false
        val api = source.api
        val movieTypes = setOf(TvType.Movie, TvType.AnimeMovie)
        val seriesTypes = setOf(TvType.TvSeries, TvType.Anime, TvType.OVA)
        if (api.supportedTypes.none { it in if (context.isMovie) movieTypes else seriesTypes }) return false
        if (isCasting && !api.hasChromecastSupport) {
            onSkippedForCasting()
            return false
        }
        // Not the context of the timeout below: an extension can hand over the links it was still holding
        // when its time is up, and those are good links.
        val caller = currentCoroutineContext()
        val closed = AtomicBoolean(false)
        val emitted = AtomicBoolean(false)
        val duplicates = DuplicateLinks()
        val knownSites = sitesOf.computeIfAbsent(source.key) { ConcurrentHashMap.newKeySet() }

        fun acceptSubtitle(subtitle: SubtitleFile) {
            caller.ensureActive()
            if (!closed.get()) subtitleCallback(subtitle)
        }

        fun acceptLink(route: Route, link: ExtractorLink) {
            caller.ensureActive()
            if (closed.get() || link.url.isBlank()) return
            if (isCasting && (link.type == ExtractorLinkType.MAGNET || link.type == ExtractorLinkType.TORRENT ||
                    link.url.startsWith("magnet:", ignoreCase = true))) {
                onSkippedForCasting()
                return
            }
            if (!duplicates.add(route.site, PlaybackLinkIdentity.of(link))) return
            linkOwners.put(linkKey(link), api to link)
            link.extractorData?.takeIf(String::isNotBlank)?.let { verifierOwners.put(it, api) }
            emitted.set(true)
            callback(link)
        }

        suspend fun open(route: Route): Boolean {
            val response = providerCall("scheda", onError, LOAD_TIMEOUT_MS) { api.load(route.url) } ?: return false
            if (!ExtensionMediaMatcher.matches(context, response, route.idKind)) return false
            val found = AtomicBoolean(false)
            for (payload in ExtensionMediaMatcher.playbackData(context, response, route.isCatalogue)) {
                providerCall("video", onError, if (performanceMode) null else LINKS_TIMEOUT_MS) {
                    api.loadLinks(payload, isCasting, ::acceptSubtitle) { link ->
                        found.set(true)
                        acceptLink(route, link)
                    }
                }
                if (performanceMode && emitted.get()) break
            }
            return found.get()
        }

        val sites = ConcurrentHashMap<String, Site>()
        suspend fun openFirst(site: String, routes: List<Route>) = sites.computeIfAbsent(site) { Site() }.let { state ->
            state.lock.withLock {
                for (route in routes) {
                    if (state.solved || state.attempts >= MAX_ATTEMPTS) break
                    if (performanceMode && emitted.get()) break
                    state.attempts++
                    if (open(route)) state.solved = true
                }
            }
        }

        val mainSite = siteLabelOf(api.mainUrl).orEmpty()
        suspend fun openById() {
            val synced = syncNames.filterValues { it in api.supportedSyncNames }.keys
            val routes = synced.mapNotNull { kind ->
                providerCall("identificativo", { _, _ -> }, REQUEST_TIMEOUT_MS) {
                    api.getLoadUrl(syncNames.getValue(kind), context.ids[kind] ?: return@providerCall null)
                }?.takeIf(String::isNotBlank)?.let { Route(it, kind) }
            } + ExtensionCatalogues.pages(context) { kind, site -> site == mainSite || kind in synced }
                .sortedByDescending { (_, url) -> siteLabelOf(url) == mainSite }
                .map { (kind, url) -> Route(url, kind) }
            openFirst(mainSite, routes.distinctBy(Route::url))
        }

        suspend fun openOtherCatalogues() = coroutineScope {
            ExtensionCatalogues.pages(context) { _, site -> site != mainSite && site in knownSites }
                .map { (kind, url) -> Route(url, kind) }.groupBy(Route::site)
                .forEach { (site, routes) -> launch { openFirst(site, routes) } }
        }

        suspend fun openByTitle() {
            val queries = context.titles.filter(String::isNotBlank)
                .distinctBy(ExtensionMediaMatcher::normalizedTitle).take(3)
            for (query in queries) {
                val results = providerCall("ricerca", onError, if (performanceMode) REQUEST_TIMEOUT_MS else SEARCH_TIMEOUT_MS) {
                    api.search(query, 1)?.items
                }.orEmpty()
                results.forEach { result -> siteLabelOf(result.url)?.let(knownSites::add) }
                val routes = results.mapNotNull { result ->
                    val kind = ExtensionCatalogues.kindOf(result.url)?.takeIf { context.ids[it] != null }
                    when {
                        kind != null -> Route(result.url, kind).takeIf { ExtensionCatalogues.isPageOf(context, result.url) }
                        ExtensionMediaMatcher.titleMatches(context, listOf(result.name)) -> Route(result.url)
                        else -> null
                    }
                }.distinctBy(Route::url)
                if (performanceMode) routes.groupBy(Route::site).forEach { (site, found) -> openFirst(site, found) }
                else coroutineScope {
                    launch { openOtherCatalogues() }
                    routes.groupBy(Route::site).forEach { (site, found) -> launch { openFirst(site, found) } }
                }
                if (emitted.get()) return
            }
        }

        val completed = withTimeoutOrNull(if (performanceMode) PERFORMANCE_TIMEOUT_MS else PROVIDER_TIMEOUT_MS) {
            withContext(ExtensionCall) {
                if (performanceMode) {
                    openById()
                    if (!emitted.get()) openByTitle()
                    return@withContext
                }
                coroutineScope {
                    val search = launch { openByTitle() }
                    launch { openOtherCatalogues() }
                    openById()
                    // An extension with a single site has nothing else to give once its page has been found.
                    if (emitted.get() && knownSites.isNotEmpty() && knownSites.all { it == mainSite }) search.cancel()
                }
            }
            true
        }
        closed.set(true)
        if (completed != true) onError("timeout", TimeoutException("Estensione: tempo scaduto"))
        return emitted.get()
    }

    private suspend fun <T> providerCall(
        stage: String,
        onError: (String, Throwable) -> Unit,
        timeoutMs: Long? = null,
        block: suspend () -> T,
    ): T? {
        return try {
            if (timeoutMs == null) block() else withTimeout(timeoutMs) { block() }
        } catch (error: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            onError(stage, error)
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onError(stage, error)
            null
        } catch (error: NotImplementedError) {
            onError(stage, error)
            null
        } catch (error: LinkageError) {
            onError(stage, error)
            null
        }
    }
}
