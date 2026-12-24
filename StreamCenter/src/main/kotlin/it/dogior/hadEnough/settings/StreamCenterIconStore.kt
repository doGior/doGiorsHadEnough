package it.dogior.hadEnough.settings

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.lagradost.cloudstream3.app
import it.dogior.hadEnough.StreamCenterPlugin
import it.dogior.hadEnough.catalog.StreamCenterCatalogDefinition
import it.dogior.hadEnough.catalog.StreamCenterCatalogs
import it.dogior.hadEnough.extensions.InstalledExtensionLogos
import it.dogior.hadEnough.extensions.InstalledExtensionSources
import it.dogior.hadEnough.stremio.StreamCenterStremioAddon
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import it.dogior.hadEnough.util.runCatchingCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Icone di siti, add-on ed estensioni precaricate in memoria (nulla viene salvato sul dispositivo):
 * quando si apre una schermata sono già pronte e compaiono subito, senza passare dall'icona predefinita.
 */
internal object StreamCenterIconStore {
    private const val RETRY_FAILED_AFTER_MS = 30L * 60L * 1000L
    private const val MAX_ICON_BYTES = 1_500_000
    private const val MAX_ICON_SIZE_PX = 256
    private const val REQUEST_TIMEOUT_S = 12L
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private val memory = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount.coerceAtLeast(1)
    }
    private val failures = ConcurrentHashMap<String, Long>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun siteKey(siteUrl: String?): String? =
        siteUrl?.let(StreamCenterSiteIcons::origin)?.let { "site:$it" }

    fun urlKey(url: String?): String? = url?.trim()?.takeIf(String::isNotBlank)?.let { "url:$it" }

    fun extensionKey(downloadUrl: String?): String? =
        downloadUrl?.trim()?.takeIf(String::isNotBlank)?.let { "ext:$it" }

    /** Icona già precaricata in memoria, oppure null. */
    fun cached(key: String?): Bitmap? = key?.let(memory::get)

    /** True se l'icona non è ancora in memoria e non è fallita da poco. */
    fun needsRefresh(key: String?): Boolean {
        key ?: return false
        if (memory.get(key) != null) return false
        val failedAt = failures[key] ?: return true
        return System.currentTimeMillis() - failedAt >= RETRY_FAILED_AFTER_MS
    }

    /**
     * Precarica in sottofondo le icone di fonti, cataloghi, add-on Stremio ed estensioni installate,
     * così le schermate delle impostazioni le trovano già pronte.
     */
    fun preloadAll(sharedPref: SharedPreferences?, delayMs: Long = 0L) {
        preloadScope.launch {
            if (delayMs > 0L) delay(delayMs)
            if (!StreamCenterVpnGuard.canUseInternet(sharedPref)) return@launch
            val directIconUrls = runCatchingCancellable {
                StreamCenterPlugin.getStremioAddons(sharedPref).mapNotNull(StreamCenterStremioAddon::logoUrl) +
                    StreamCenterCatalogs.allCatalogs(sharedPref).mapNotNull(StreamCenterCatalogDefinition::iconUrl) +
                    TELEGRAM_ICON_URL
            }.getOrNull().orEmpty()
                .filterNot(StreamCenterBundledLogos::covers)
                .distinct()
            val siteUrls = runCatchingCancellable {
                StreamCenterCatalogs.allCatalogs(sharedPref)
                        .filter { it.iconUrl == null && it.stremioAddon == null }
                        .map(StreamCenterCatalogDefinition::websiteUrl) +
                    StreamCenterPlugin.streamingSources.map { source ->
                        StreamCenterPlugin.getSourceBaseUrl(sharedPref, source.key)
                    }
            }.getOrNull().orEmpty()
                .filter(String::isNotBlank)
                .filterNot(StreamCenterBundledLogos::covers)
                .distinct()
            val extensions = runCatchingCancellable { InstalledExtensionSources.available() }.getOrNull().orEmpty()
                .distinctBy { it.downloadUrl }
            directIconUrls.filter { needsRefresh(urlKey(it)) }.forEach { url ->
                launch { runCatchingCancellable { fetchUrl(url) } }
            }
            siteUrls.filter { needsRefresh(siteKey(it)) }.forEach { url ->
                launch { runCatchingCancellable { fetchSite(url) } }
            }
            extensions.filter { needsRefresh(extensionKey(it.downloadUrl)) }.forEach { extension ->
                launch {
                    runCatchingCancellable {
                        fetchExtension(extension.downloadUrl) { InstalledExtensionLogos.resolve(extension) }
                    }
                }
            }
        }
    }

    suspend fun fetchSite(siteUrl: String): Bitmap? {
        val key = siteKey(siteUrl) ?: return null
        return fetch(key) {
            listOfNotNull(
                StreamCenterSiteIcons.resolve(siteUrl),
                StreamCenterSiteIcons.origin(siteUrl)?.let(::faviconServiceUrl),
            )
        }
    }

    suspend fun fetchUrl(url: String): Bitmap? {
        val key = urlKey(url) ?: return null
        return fetch(key) { listOf(url) }
    }

    suspend fun fetchExtension(downloadUrl: String?, resolveIconUrl: suspend () -> String?): Bitmap? {
        val key = extensionKey(downloadUrl) ?: return null
        return fetch(key) { listOfNotNull(resolveIconUrl()) }
    }

    /** Scarica l'icona dal primo indirizzo che risponde con un'immagine e la tiene in memoria. */
    suspend fun fetch(key: String, candidates: suspend () -> List<String>): Bitmap? {
        if (!needsRefresh(key)) return cached(key)
        if (!StreamCenterVpnGuard.canUseInternet()) return null
        val lock = locks.computeIfAbsent(key) { Mutex() }
        return lock.withLock {
            if (!needsRefresh(key)) return@withLock cached(key)
            withContext(Dispatchers.IO) {
                val bitmap = runCatchingCancellable { candidates() }.getOrNull().orEmpty()
                    .distinct()
                    .firstNotNullOfOrNull { url -> runCatchingCancellable { download(url) }.getOrNull() }
                if (bitmap == null) {
                    failures[key] = System.currentTimeMillis()
                } else {
                    failures.remove(key)
                    memory.put(key, bitmap)
                }
                bitmap
            }
        }
    }

    fun clear() {
        memory.evictAll()
        failures.clear()
    }

    private suspend fun download(url: String): Bitmap? {
        val response = app.get(
            url,
            headers = mapOf("User-Agent" to USER_AGENT, "Accept" to "image/avif,image/webp,image/png,image/*;q=0.8,*/*;q=0.5"),
            timeout = REQUEST_TIMEOUT_S,
        )
        if (!response.isSuccessful) return null
        val contentType = response.headers["Content-Type"].orEmpty().lowercase()
        if (contentType.contains("svg") || contentType.contains("html")) return null
        val bytes = response.body.bytes()
        if (bytes.isEmpty() || bytes.size > MAX_ICON_BYTES) return null
        return decode(bytes)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_ICON_SIZE_PX && bounds.outHeight / (sample * 2) >= MAX_ICON_SIZE_PX) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?.takeIf { it.width > 1 && it.height > 1 }
    }

    private fun faviconServiceUrl(origin: String): String =
        "https://t1.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL&size=128&url=" +
            URLEncoder.encode(origin, "UTF-8")
}
