package it.dogior.hadEnough.mihon

import android.webkit.WebResourceResponse
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import it.dogior.hadEnough.manga.MangaReaderSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayInputStream
import java.util.UUID

/**
 * Feeds the manga player from a Mihon source. Chapters and pages get local placeholder addresses;
 * when the player asks for an image, it is downloaded through the extension itself, so the site's
 * headers, cookies and image decoding are applied. The next pages are downloaded ahead of time.
 */
internal class MihonReaderSource(
    private val loaded: MihonLoadedSource,
    chapters: List<SChapter>,
) : MangaReaderSource {
    private class Image(val mime: String, val bytes: ByteArray)

    private class Download {
        lateinit var image: Deferred<Image>
        @Volatile var started = false
    }

    private val chaptersByKey = linkedMapOf<String, SChapter>()
    private val pagesByToken = object : LinkedHashMap<String, List<Page>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Page>>?) = size > 12
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val preloadSlots = Semaphore(3)
    private val images = LinkedHashMap<String, Download>(32, 0.75f, true)
    private val maxImageBytes = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(64L * 1024 * 1024)

    /** Player chapter addresses, in the same order as the chapters passed in. */
    val chapterKeys: List<String> = chapters.map { chapter ->
        val key = "$CHAPTER_PREFIX${Integer.toHexString(chapter.url.hashCode())}-${chaptersByKey.size}"
        chaptersByKey[key] = chapter
        key
    }

    override val enabled: Boolean get() = MihonSettings.isEnabled(loaded.pkg)
    override val requiresInternet = true
    override val blockedMessage = "Lettura bloccata: estensione disattivata o Protezione VPN attiva."

    override suspend fun pages(chapterUrl: String): List<String> {
        val chapter = chaptersByKey[chapterUrl] ?: error("Capitolo non trovato")
        val pages = mihonCall { loaded.source.getPageList(chapter) }
        check(pages.isNotEmpty()) { "Il capitolo non ha pagine." }
        val token = UUID.randomUUID().toString()
        synchronized(pagesByToken) { pagesByToken[token] = pages }
        return pages.indices.map { "$PAGE_PREFIX$token/$it" }
    }

    override fun loadImage(url: String): WebResourceResponse? {
        if (!url.startsWith(PAGE_PREFIX)) return null
        return runCatching {
            val image = runBlocking { image(url, urgent = true).await() }
            WebResourceResponse(
                image.mime, null, 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(image.bytes),
            )
        }.getOrElse { failure() }
    }

    override fun preload(urls: List<String>) {
        urls.filter { it.startsWith(PAGE_PREFIX) }.forEach { image(it, urgent = false) }
    }

    override fun close() {
        scope.cancel()
        synchronized(images) { images.clear() }
    }

    /**
     * The image being downloaded, or already in memory: the player and the preload share the same request.
     * A page the reader is waiting for does not queue behind the preloaded ones.
     */
    private fun image(url: String, urgent: Boolean): Deferred<Image> = synchronized(images) {
        images[url]?.takeUnless { it.image.isCancelled || (urgent && !it.started) }?.let { return it.image }
        val request = Download()
        request.image = scope.async {
            if (urgent) {
                request.started = true
                download(url)
            } else {
                preloadSlots.withPermit {
                    request.started = true
                    download(url)
                }
            }
        }
        images.put(url, request)?.image?.cancel()
        request.image.invokeOnCompletion { error ->
            synchronized(images) {
                if (error == null) trim() else if (images[url] === request) images.remove(url)
            }
        }
        request.image
    }

    private suspend fun download(url: String): Image {
        val (token, index) = url.removePrefix(PAGE_PREFIX).split('/').let { it[0] to it.getOrNull(1)?.toIntOrNull() }
        val page = synchronized(pagesByToken) { pagesByToken[token] }?.getOrNull(index ?: -1) ?: error("Pagina non trovata")
        val source = loaded.source as? HttpSource ?: error("Fonte non supportata")
        if (page.imageUrl.isNullOrBlank()) page.imageUrl = source.getImageUrl(page)
        return source.getImage(page).use { response ->
            val type = response.body.contentType()
            val mime = type?.let { "${it.type}/${it.subtype}" }?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
            Image(mime, response.body.bytes().also { check(it.isNotEmpty()) { "Immagine vuota" } })
        }
    }

    /** Drops the images used least recently when they take too much memory. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun trim() {
        fun size(request: Download) = request.image
            .let { if (it.isCompleted && !it.isCancelled) it.getCompleted().bytes.size.toLong() else 0L }
        var total = images.values.sumOf(::size)
        val oldest = images.entries.iterator()
        while (total > maxImageBytes && oldest.hasNext()) {
            val bytes = size(oldest.next().value)
            if (bytes == 0L) continue
            oldest.remove()
            total -= bytes
        }
    }

    private fun failure() = WebResourceResponse(
        "text/plain", "UTF-8", 502, "Immagine non disponibile", emptyMap(), ByteArrayInputStream(ByteArray(0)),
    )

    companion object {
        const val CHAPTER_PREFIX = "https://mihon.streamcenter.invalid/chapter/"
        const val PAGE_PREFIX = "https://mihon-page.streamcenter.invalid/"
    }
}
