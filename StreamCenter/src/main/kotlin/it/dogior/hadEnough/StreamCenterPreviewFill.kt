package it.dogior.hadEnough

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.lagradost.cloudstream3.CommonActivity
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.home.HomeViewModel
import com.lagradost.cloudstream3.utils.DataStoreHelper
import it.dogior.hadEnough.util.Reflect
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Schede caricate in anticipo per il banner in cima alla Home. CloudStream le chiede una alla volta,
 * con load() completo e solo quando si scorre: qui le prepariamo in parallelo e le consegniamo
 * pronte appena CloudStream le chiede. Ogni scheda preparata vale una sola volta e per pochi minuti.
 */
internal object StreamCenterLoadPrefetch {
    private const val VALID_FOR_MS = 5 * 60_000L

    private class Entry(val response: Deferred<LoadResponse>, val createdAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    private fun key(api: StreamCenter, url: String) = "${api.name}|${DataStoreHelper.currentAccount}|$url"

    fun prefetch(api: StreamCenter, url: String): Deferred<LoadResponse> {
        val now = System.currentTimeMillis()
        entries.entries.removeIf { now - it.value.createdAt > VALID_FOR_MS }
        return entries.computeIfAbsent(key(api, url)) {
            Entry(api.backgroundScope.async { api.loadFresh(url) }, now)
        }.response
    }

    fun peek(api: StreamCenter, url: String): Deferred<LoadResponse>? = entries[key(api, url)]?.response

    fun take(api: StreamCenter, url: String): Deferred<LoadResponse>? {
        val entry = entries.remove(key(api, url)) ?: return null
        if (System.currentTimeMillis() - entry.createdAt > VALID_FOR_MS) return null
        return entry.response
    }

    private val openedByUser = AtomicInteger()

    /** Finché la scheda aperta dall'utente non è pronta, non partono altri caricamenti in anticipo. */
    fun pauseWhile(opened: Deferred<LoadResponse>) {
        openedByUser.incrementAndGet()
        opened.invokeOnCompletion { openedByUser.decrementAndGet() }
    }

    val isPaused: Boolean get() = openedByUser.get() > 0

    fun clear() = entries.clear()
}

/** Riempie il banner della Home: tiene pronte le prossime schede e le aggiunge senza aspettare lo scorrimento. */
internal class StreamCenterPreviewFill(private val api: StreamCenter) {
    private class PreviewState(
        val shuffled: List<SearchResponse>,
        val added: Set<String>,
        val shown: Int,
        val addJob: Job?,
        val ready: Boolean,
    )

    @Volatile
    private var job: Job? = null

    @Volatile
    private var stamp = 0L

    @Synchronized
    fun ensure(homeStamp: Long) {
        if (homeStamp <= 0L || StreamCenterComposeHome.isInstalled) return
        if (stamp == homeStamp && job?.isActive == true) return
        job?.cancel()
        stamp = homeStamp
        job = api.backgroundScope.launch { fill(homeStamp) }
    }

    private suspend fun fill(homeStamp: Long) {
        val target = if (api.performanceMode) TARGET_LIGHT else TARGET
        val ahead = if (api.performanceMode) AHEAD_LIGHT else AHEAD
        val deadline = System.currentTimeMillis() + MAX_FILL_MS
        var idle = 0
        while (System.currentTimeMillis() < deadline && api.lastHomepageRequest == homeStamp) {
            if (StreamCenterLoadPrefetch.isPaused) {
                delay(WAIT_MS)
                continue
            }
            val state = withContext(Dispatchers.Main) { readState() }
            if (state == null || !state.ready || state.shuffled.isEmpty()) {
                if (++idle > MAX_IDLE_ROUNDS) return
                delay(WAIT_MS)
                continue
            }
            idle = 0
            val pending = state.shuffled.filter { it.url !in state.added }
            if (state.shown >= target || pending.isEmpty()) return
            pending.take(ahead)
                .filter { it.apiName == api.name }
                .forEach { StreamCenterLoadPrefetch.prefetch(api, it.url) }
            val running = state.addJob?.takeIf { it.isActive }
            if (running != null) {
                withTimeoutOrNull(STEP_TIMEOUT_MS) { running.join() }
                continue
            }
            StreamCenterLoadPrefetch.peek(api, pending.first().url)?.let { next ->
                withTimeoutOrNull(STEP_TIMEOUT_MS) { runCatching { next.join() } }
            }
            if (api.lastHomepageRequest != homeStamp) return
            val requested = withContext(Dispatchers.Main) {
                val viewModel = homeViewModel() ?: return@withContext false
                runCatching { viewModel.loadMoreHomeScrollResponses() }.isSuccess
            }
            if (!requested) return
            delay(STEP_DELAY_MS)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun readState(): PreviewState? {
        val viewModel = homeViewModel() ?: return null
        val shuffled = runCatching { shuffledListField?.get(viewModel) as? List<SearchResponse> }.getOrNull()
            ?: return null
        val added = runCatching {
            (addedField?.get(viewModel) as? Set<String>)?.toHashSet()
        }.getOrNull() ?: return null
        val preview = viewModel.preview.value as? Resource.Success
        val shown = preview?.value?.second?.size ?: 0
        val addJob = runCatching { addJobField?.get(viewModel) as? Job }.getOrNull()
        return PreviewState(shuffled.toList(), added, shown, addJob, ready = preview != null)
    }

    private fun homeViewModel(): HomeViewModel? {
        if (StreamCenterComposeHome.isInstalled) return null
        val activity = CommonActivity.activity as? FragmentActivity ?: return null
        return runCatching { ViewModelProvider(activity)[HomeViewModel::class.java] }.getOrNull()
            ?.takeIf { Reflect.get(it, "repo")?.let { repo -> Reflect.get(repo, "api") } === api }
    }

    private companion object {
        const val TARGET = 12
        const val TARGET_LIGHT = 6
        const val AHEAD = 3
        const val AHEAD_LIGHT = 2
        const val MAX_FILL_MS = 3 * 60_000L
        const val STEP_TIMEOUT_MS = 25_000L
        const val STEP_DELAY_MS = 120L
        const val WAIT_MS = 500L
        const val MAX_IDLE_ROUNDS = 120

        fun field(name: String) = runCatching {
            HomeViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }
        }.getOrNull()

        val shuffledListField by lazy { field("currentShuffledList") }
        val addedField by lazy { field("previewResponsesAdded") }
        val addJobField by lazy { field("addJob") }
    }
}
