package it.dogior.hadEnough

import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.MutableLiveData
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.ui.result.ResultViewModel2
import com.lagradost.cloudstream3.ui.result.getId
import com.lagradost.cloudstream3.utils.AtomicMutableList
import com.lagradost.cloudstream3.utils.DataStoreHelper
import it.dogior.hadEnough.util.Reflect
import it.dogior.hadEnough.util.StreamCenterLogger
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Titolo, locandina e tipo delle card mostrate in Home e Ricerca, per aprire subito la scheda. */
internal object StreamCenterCardMemory {
    internal data class Seed(val name: String, val posterUrl: String?, val type: TvType?)

    private const val MAX_ENTRIES = 3_000

    private val seeds: MutableMap<String, Seed> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Seed>(256, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seed>?): Boolean = size > MAX_ENTRIES
        },
    )

    fun remember(apiName: String, items: Iterable<SearchResponse>) {
        items.forEach { item ->
            if (item.apiName != apiName) return@forEach
            val name = item.name.removePrefix(TMDB_RESULT_MARK).trim().takeIf(String::isNotBlank) ?: return@forEach
            seeds[item.url] = Seed(name, item.posterUrl?.takeIf(String::isNotBlank), item.type)
        }
    }

    fun seed(url: String): Seed? = seeds[url]
}

/** Schede mostrate in versione rapida: il caricamento completo continua qui e serve anche ai link. */
internal object StreamCenterPendingResults {
    const val DATA_PREFIX = "streamcenter-pending:"
    private const val KEEP_MS = 15 * 60_000L

    private class Entry(val response: Deferred<LoadResponse>, val createdAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun register(url: String, response: Deferred<LoadResponse>) {
        val now = System.currentTimeMillis()
        entries.entries.removeIf { now - it.value.createdAt > KEEP_MS }
        entries[url] = Entry(response, now)
    }

    fun isPending(data: String): Boolean = data.startsWith(DATA_PREFIX)

    /** Dati reali del film al posto del segnaposto, aspettando la scheda completa se serve. */
    suspend fun resolveMovieData(api: StreamCenter, data: String): String? {
        if (!isPending(data)) return data
        val url = data.removePrefix(DATA_PREFIX)
        val response = entries[url]?.response?.let { pending ->
            try {
                pending.await()
            } catch (error: CancellationException) {
                null
            } catch (error: Throwable) {
                null
            }
        } ?: runCatching { api.loadFresh(url) }.getOrNull()
        return (response as? MovieLoadResponse)?.dataUrl?.takeUnless { isPending(it) || it.isBlank() }
    }
}

/** Accesso alla schermata della scheda di CloudStream per aggiornarla quando arrivano i dettagli. */
internal object StreamCenterResultBridge {
    private val viewModelClass = ResultViewModel2::class.java

    private val repositoryClass: Class<*>? by lazy { Reflect.type("com.lagradost.cloudstream3.ui.APIRepository") }

    private val savedResponseConstructor by lazy {
        runCatching {
            Reflect.type("com.lagradost.cloudstream3.ui.APIRepository\$Companion\$SavedLoadResponse")
                ?.getConstructor(Long::class.javaPrimitiveType, LoadResponse::class.java, Pair::class.java)
        }.getOrNull()
    }

    private val postSuccessful: Method? by lazy {
        runCatching {
            viewModelClass.getDeclaredMethod(
                "postSuccessful",
                LoadResponse::class.java,
                Int::class.javaPrimitiveType,
                repositoryClass,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
                Continuation::class.java,
            ).apply { isAccessible = true }
        }.getOrNull()
    }

    private val loadTrailers: Method? by lazy {
        runCatching {
            viewModelClass.getDeclaredMethod("loadTrailers", LoadResponse::class.java).apply { isAccessible = true }
        }.getOrNull()
    }

    private fun field(name: String) = Reflect.field(viewModelClass, name)

    private val repositoryCache by lazy {
        runCatching { repositoryClass?.getDeclaredField("cache")?.apply { isAccessible = true } }.getOrNull()
    }

    /**
     * CloudStream tiene in memoria per 10 minuti l'ultima risposta di ogni scheda: la versione rapida
     * va sostituita con quella completa (o tolta se il caricamento è fallito), altrimenti riaprendo
     * la scheda si rivedrebbe quella incompleta.
     */
    fun replaceCached(shown: LoadResponse, full: LoadResponse?) {
        @Suppress("UNCHECKED_CAST")
        val cache = runCatching { repositoryCache?.get(null) }.getOrNull()
            as? AtomicMutableList<Any> ?: return
        runCatching {
            cache.withLock {
                val index = cache.indexOfFirst { Reflect.call(it, "getResponse") === shown }
                if (index >= 0) {
                    val saved = cache[index]
                    if (full == null) {
                        cache.removeAt(index)
                    } else {
                        savedResponseConstructor
                            ?.newInstance(Reflect.call(saved, "getUnixTime"), full, Reflect.call(saved, "getHash"))
                            ?.let { cache[index] = it } ?: cache.removeAt(index)
                    }
                }
            }
        }
    }

    val isAvailable: Boolean
        get() = postSuccessful != null && field("currentResponse") != null && field("currentId") != null &&
            field("currentShowFillers") != null && field("_page") != null

    /** La scheda aperta che sta aspettando proprio questo indirizzo. */
    fun waitingViewModel(url: String): ResultViewModel2? {
        val activity = CommonActivity.activity as? FragmentActivity ?: return null
        return allFragments(activity.supportFragmentManager.fragments)
            .asSequence()
            .flatMap { viewModelsOf(it).asSequence() }
            .firstOrNull { viewModel -> (viewModel.page.value as? Resource.Loading)?.url == url }
    }

    /** True quando la scheda sta mostrando proprio la versione rapida indicata. */
    fun isShowing(viewModel: ResultViewModel2, shown: LoadResponse): Boolean =
        runCatching { field("currentResponse")?.get(viewModel) === shown }.getOrDefault(false)

    suspend fun publish(viewModel: ResultViewModel2, shown: LoadResponse, full: LoadResponse): Boolean {
        val method = postSuccessful ?: return false
        if (!isShowing(viewModel, shown)) return false
        val id = field("currentId")?.get(viewModel) as? Int ?: return false
        val repo = Reflect.call(viewModel, "getCurrentRepo") ?: return false
        val showFillers = field("currentShowFillers")?.getBoolean(viewModel) ?: false
        try {
            suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
                method.invoke(viewModel, full, id, repo, true, showFillers, continuation)
            }
        } catch (error: InvocationTargetException) {
            throw error.targetException ?: error
        }
        runCatching { loadTrailers?.invoke(viewModel, full) }
        return true
    }

    fun fail(viewModel: ResultViewModel2, shown: LoadResponse, message: String) {
        if (field("currentResponse")?.get(viewModel) !== shown) return
        @Suppress("UNCHECKED_CAST")
        val page = field("_page")?.get(viewModel) as? MutableLiveData<Any?> ?: return
        page.postValue(Resource.Failure(false, message))
    }

    private fun viewModelsOf(fragment: Fragment): List<ResultViewModel2> =
        Reflect.instanceFields(fragment.javaClass).mapNotNull { field ->
            when (val value = runCatching { field.get(fragment) }.getOrNull()) {
                is ResultViewModel2 -> value
                is Lazy<*> -> if (value.isInitialized()) value.value as? ResultViewModel2 else null
                else -> null
            }
        }

    private fun allFragments(fragments: List<Fragment>): List<Fragment> = fragments.flatMap { fragment ->
        listOf(fragment) + allFragments(runCatching { fragment.childFragmentManager.fragments }.getOrDefault(emptyList()))
    }
}

/**
 * Schede progressive: se i dettagli tardano, la scheda si apre subito con titolo e locandina
 * e si completa da sola appena il caricamento finisce, come le righe della Home progressiva.
 */
internal class StreamCenterLazyResult(private val api: StreamCenter) {
    /** [prefetched] è il caricamento già avviato in anticipo per questa scheda, se c'è. */
    suspend fun load(url: String, prefetched: Deferred<LoadResponse>? = null): LoadResponse {
        if (!StreamCenterPlugin.isLazyResultEnabled(api.sharedPref)) return loadFull(url, prefetched)
        val seed = StreamCenterCardMemory.seed(url) ?: return loadFull(url, prefetched)
        if (!StreamCenterResultBridge.isAvailable) return loadFull(url, prefetched)
        val full = api.backgroundScope.async { loadFull(url, prefetched) }
        val viewModel: ResultViewModel2
        val quick: LoadResponse
        try {
            withTimeoutOrNull(StreamCenterPlugin.lazyResultWaitMs(api.sharedPref).toLong()) { full.await() }
                ?.let { return it }
            viewModel = withContext(Dispatchers.Main) { StreamCenterResultBridge.waitingViewModel(url) }
                ?: return full.await()
            StreamCenterLoadPrefetch.pauseWhile(full)
            quick = quickResponse(url, seed) ?: return full.await()
        } catch (error: CancellationException) {
            // Chi ha chiesto la scheda non la vuole più: inutile continuare a caricarla.
            full.cancel()
            throw error
        }
        StreamCenterPendingResults.register(url, full)
        api.backgroundScope.launch { complete(viewModel, quick, full) }
        StreamCenterLogger.logTab(
            tabName = seed.name,
            action = "Scheda aperta in versione rapida",
            metadata = mapOf("destinazione" to url),
        )
        return quick
    }

    private suspend fun loadFull(url: String, prefetched: Deferred<LoadResponse>?): LoadResponse {
        if (prefetched != null) {
            try {
                return prefetched.await()
            } catch (error: Throwable) {
                currentCoroutineContext().ensureActive()
            }
        }
        return api.loadFresh(url)
    }

    private suspend fun complete(viewModel: ResultViewModel2, quick: LoadResponse, full: Deferred<LoadResponse>) {
        val response = try {
            full.await()
        } catch (error: Throwable) {
            StreamCenterResultBridge.replaceCached(quick, null)
            StreamCenterLogger.logTabError(quick.name, "Scheda rapida non completata", error)
            withContext(Dispatchers.Main) {
                StreamCenterResultBridge.fail(viewModel, quick, "Impossibile caricare i dettagli della scheda")
            }
            return
        }
        // CloudStream potrebbe non aver ancora mostrato la versione rapida: si aspetta che lo faccia.
        // La cache di CloudStream viene aggiornata prima e dopo, così vale anche se la scheda è già chiusa.
        StreamCenterResultBridge.replaceCached(quick, response)
        val shown = withTimeoutOrNull(SHOW_TIMEOUT_MS) {
            while (!StreamCenterResultBridge.isShowing(viewModel, quick)) delay(SHOW_POLL_MS)
            true
        } == true
        StreamCenterResultBridge.replaceCached(quick, response)
        if (!shown) return
        val published = runCatching { StreamCenterResultBridge.publish(viewModel, quick, response) }
        published.exceptionOrNull()?.let { error ->
            StreamCenterLogger.logTabError(quick.name, "Aggiornamento della scheda rapida non riuscito", error)
            withContext(Dispatchers.Main) {
                StreamCenterResultBridge.fail(viewModel, quick, "Impossibile mostrare i dettagli: riapri la scheda")
            }
        }
    }

    private companion object {
        const val SHOW_TIMEOUT_MS = 20_000L
        const val SHOW_POLL_MS = 100L
    }

    private suspend fun quickResponse(url: String, seed: StreamCenterCardMemory.Seed): LoadResponse? {
        val type = seed.type ?: return null
        val plot = "Caricamento dei dettagli…"
        val response = when (type) {
            TvType.Movie, TvType.AnimeMovie, TvType.Torrent, TvType.Others ->
                api.newMovieLoadResponse(seed.name, url, type, dataUrl = StreamCenterPendingResults.DATA_PREFIX + url) {
                    posterUrl = seed.posterUrl
                    this.plot = plot
                }
            TvType.TvSeries, TvType.AsianDrama, TvType.Cartoon, TvType.Documentary ->
                api.newTvSeriesLoadResponse(seed.name, url, type, emptyList()) {
                    posterUrl = seed.posterUrl
                    this.plot = plot
                }
            TvType.Anime, TvType.OVA ->
                api.newAnimeLoadResponse(seed.name, url, type) {
                    posterUrl = seed.posterUrl
                    this.plot = plot
                }
            else -> null
        } ?: return null
        // Con una visione in corso CloudStream può voler riprendere subito un episodio:
        // in quel caso serve l'elenco completo, quindi si aspetta la scheda intera.
        if (response !is MovieLoadResponse && hasResumeData(response)) return null
        return response
    }

    private fun hasResumeData(response: LoadResponse): Boolean = runCatching {
        DataStoreHelper.getLastWatched(response.getId()) != null
    }.getOrDefault(true)
}
