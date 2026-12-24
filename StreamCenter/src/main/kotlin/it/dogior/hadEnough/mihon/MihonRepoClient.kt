package it.dogior.hadEnough.mihon

import com.lagradost.cloudstream3.app
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** One extension as listed in a Mihon catalog. */
internal data class MihonCatalogEntry(
    val repoUrl: String,
    val name: String,
    val pkg: String,
    val apkUrl: String,
    val iconUrl: String?,
    val libVersion: Double?,
    val versionCode: Long,
    val versionName: String,
    val contentWarning: Int,
    val languages: List<String>,
    val sourceCount: Int = 0,
    val homeUrls: List<String> = emptyList(),
) {
    val isSupported: Boolean get() = libVersion != null && libVersion in MihonExtensions.SUPPORTED_LIB_VERSIONS

    /** Short id as shown by catalogs, e.g. "all.mangadex" for eu.kanade.tachiyomi.extension.all.mangadex. */
    val shortId: String get() = pkg.removePrefix("eu.kanade.tachiyomi.extension.")

    /** Language group of the extension (first part of the short id): "all", "it", "en", ... */
    val group: String get() = shortId.substringBefore('.', "all").lowercase()
}

internal class MihonCatalog(val repo: MihonRepo, val extensions: List<MihonCatalogEntry>)

/**
 * Reads Mihon catalogs. Supports the current format (index.json, the same folder as index.pb)
 * and the older index.min.json + repo.json one.
 */
internal object MihonRepoClient {
    private val cache = mutableMapOf<String, MihonCatalog>()

    /** Turns what the user pasted into the address of a readable index. */
    fun normalizeUrl(input: String): String {
        var url = input.trim()
        require(url.isNotBlank()) { "Inserisci il link del catalogo" }
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        val path = runCatching { URI(url).path.orEmpty() }.getOrDefault("")
        url = when {
            path.endsWith("/index.pb") -> url.substringBeforeLast("/index.pb") + "/index.json"
            path.endsWith(".json") -> url
            else -> url.trimEnd('/') + "/index.json"
        }
        return url
    }

    fun cached(indexUrl: String): MihonCatalog? = synchronized(cache) { cache[indexUrl] }

    suspend fun fetch(input: String, existing: MihonRepo? = null): MihonCatalog {
        StreamCenterVpnGuard.requireInternetAccess()
        val indexUrl = normalizeUrl(input)
        val text = download(indexUrl)
        val trimmed = text.trimStart()
        val catalog = when {
            trimmed.startsWith("{") -> parseCurrent(indexUrl, JSONObject(trimmed))
            trimmed.startsWith("[") -> parseLegacy(indexUrl, JSONArray(trimmed), existing)
            else -> error("Il link non contiene un catalogo Mihon")
        }
        synchronized(cache) { cache[indexUrl] = catalog }
        return catalog
    }

    private suspend fun download(url: String): String {
        val response = app.get(url, timeout = 60L)
        check(response.isSuccessful) { "Catalogo non raggiungibile (HTTP ${response.code})" }
        return response.text
    }

    private fun parseCurrent(indexUrl: String, root: JSONObject): MihonCatalog {
        val list = root.optJSONObject("extensionList")?.optJSONArray("extensions")
            ?: error("Il link non contiene un catalogo Mihon")
        val repo = MihonRepo(
            indexUrl = indexUrl,
            name = root.optString("name").ifBlank { hostOf(indexUrl) },
            signingKey = root.optString("signingKey").takeIf { it.isNotBlank() }?.lowercase(),
            website = root.optJSONObject("contact")?.optString("website")?.takeIf { it.isNotBlank() },
        )
        val extensions = List(list.length()) { list.getJSONObject(it) }.mapNotNull { item ->
            val resources = item.optJSONObject("resources") ?: return@mapNotNull null
            val apk = resources.optString("apkUrl").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val sources = item.optJSONArray("sources")
            MihonCatalogEntry(
                repoUrl = indexUrl,
                name = item.optString("name").ifBlank { item.optString("packageName") },
                pkg = item.optString("packageName"),
                apkUrl = apk,
                iconUrl = resources.optString("iconUrl").takeIf { it.isNotBlank() },
                libVersion = item.optString("extensionLib").toDoubleOrNull(),
                versionCode = item.optString("versionCode").toLongOrNull() ?: item.optLong("versionCode"),
                versionName = item.optString("versionName"),
                contentWarning = when (item.optString("contentWarning")) {
                    "CONTENT_WARNING_NSFW" -> MihonSettings.CONTENT_NSFW
                    "CONTENT_WARNING_MIXED" -> MihonSettings.CONTENT_MIXED
                    else -> MihonSettings.CONTENT_SAFE
                },
                languages = sources?.let { array ->
                    List(array.length()) { array.optJSONObject(it)?.optString("language").orEmpty() }
                }.orEmpty().filter { it.isNotBlank() }.distinct(),
                sourceCount = sources?.length() ?: 0,
                homeUrls = sources?.let { array ->
                    List(array.length()) { array.optJSONObject(it)?.optString("homeUrl").orEmpty() }
                }.orEmpty().filter { it.isNotBlank() }.distinct(),
            )
        }.filter { it.pkg.isNotBlank() }.sortedBy { it.name.lowercase() }
        return MihonCatalog(repo, extensions)
    }

    private suspend fun parseLegacy(indexUrl: String, list: JSONArray, existing: MihonRepo?): MihonCatalog {
        val base = indexUrl.substringBeforeLast('/')
        val meta = existing ?: runCatching { JSONObject(download("$base/repo.json")).optJSONObject("meta") }.getOrNull()?.let { m ->
            MihonRepo(
                indexUrl = indexUrl,
                name = m.optString("name").ifBlank { hostOf(indexUrl) },
                signingKey = m.optString("signingKeyFingerprint").takeIf { it.isNotBlank() }?.lowercase(),
                website = m.optString("website").takeIf { it.isNotBlank() },
            )
        } ?: MihonRepo(indexUrl, hostOf(indexUrl), null, null)
        val extensions = List(list.length()) { list.getJSONObject(it) }.mapNotNull { item ->
            val pkg = item.optString("pkg").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val version = item.optString("version")
            val sources = item.optJSONArray("sources")
            MihonCatalogEntry(
                repoUrl = indexUrl,
                name = item.optString("name").removePrefix("Tachiyomi: ").ifBlank { pkg },
                pkg = pkg,
                apkUrl = "$base/apk/${item.optString("apk")}",
                iconUrl = "$base/icon/$pkg.png",
                libVersion = version.split('.').take(2).joinToString(".").toDoubleOrNull(),
                versionCode = item.optLong("code"),
                versionName = version,
                contentWarning = if (item.optInt("nsfw") == 1) MihonSettings.CONTENT_NSFW else MihonSettings.CONTENT_SAFE,
                languages = (sources?.let { array -> List(array.length()) { array.optJSONObject(it)?.optString("lang").orEmpty() } }
                    .orEmpty() + item.optString("lang")).filter { it.isNotBlank() }.distinct(),
                sourceCount = sources?.length() ?: 0,
                homeUrls = sources?.let { array ->
                    List(array.length()) { array.optJSONObject(it)?.optString("baseUrl").orEmpty() }
                }.orEmpty().filter { it.isNotBlank() }.distinct(),
            )
        }.sortedBy { it.name.lowercase() }
        return MihonCatalog(meta.copy(indexUrl = indexUrl), extensions)
    }

    private fun hostOf(url: String): String = runCatching { URI(url).host }.getOrNull() ?: url
}
