package it.dogior.hadEnough.mihon

import android.content.SharedPreferences
import it.dogior.hadEnough.StreamCenterPlugin
import org.json.JSONArray
import org.json.JSONObject

/** A Mihon extension catalog ("repo") added by the user. [indexUrl] is the address actually read. */
internal data class MihonRepo(
    val indexUrl: String,
    val name: String,
    val signingKey: String?,
    val website: String?,
)

/** An extension installed in StreamCenter from a Mihon catalog. */
internal data class MihonInstalledExtension(
    val pkg: String,
    val name: String,
    val versionCode: Long,
    val versionName: String,
    val repoUrl: String,
    val iconUrl: String?,
    val contentWarning: Int,
    val languages: List<String>,
)

/** Mihon catalogs, installed extensions and options, stored in StreamCenter's preferences. */
internal object MihonSettings {
    private const val KEY_REPOS = "mihonRepos"
    private const val KEY_INSTALLED = "mihonInstalled"
    private const val KEY_DISABLED = "mihonDisabled"
    private const val KEY_ALLOW_ADULT = "mihonAllowAdult"

    const val CONTENT_SAFE = 0
    const val CONTENT_MIXED = 1
    const val CONTENT_NSFW = 2

    private val prefs: SharedPreferences? get() = StreamCenterPlugin.activeSharedPref

    private const val KEY_CATALOG_LANGUAGES = "mihonCatalogLanguages"
    private const val KEY_CATALOG_CONTENT = "mihonCatalogContent"

    /** Languages chosen in the catalog screen; empty means every language. */
    fun catalogLanguages(): Set<String> =
        prefs?.getStringSet(KEY_CATALOG_LANGUAGES, null)?.toSet() ?: setOf("it")

    fun setCatalogLanguages(languages: Set<String>) {
        prefs?.edit()?.putStringSet(KEY_CATALOG_LANGUAGES, languages)?.apply()
    }

    /** Content filter of the catalog screen: -1 every kind, otherwise one of the CONTENT_ values. */
    fun catalogContent(): Int = prefs?.getInt(KEY_CATALOG_CONTENT, -1) ?: -1

    fun setCatalogContent(value: Int) {
        prefs?.edit()?.putInt(KEY_CATALOG_CONTENT, value)?.apply()
    }

    fun allowAdult(): Boolean = prefs?.getBoolean(KEY_ALLOW_ADULT, false) ?: false

    fun setAllowAdult(value: Boolean) {
        prefs?.edit()?.putBoolean(KEY_ALLOW_ADULT, value)?.apply()
    }

    fun repos(): List<MihonRepo> = readArray(KEY_REPOS).mapNotNull { item ->
        val url = item.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MihonRepo(
            indexUrl = url,
            name = item.optString("name").ifBlank { url },
            signingKey = item.optString("signingKey").takeIf { it.isNotBlank() },
            website = item.optString("website").takeIf { it.isNotBlank() },
        )
    }

    fun saveRepo(repo: MihonRepo) {
        val updated = repos().filterNot { it.indexUrl == repo.indexUrl } + repo
        writeArray(KEY_REPOS, updated.map { r ->
            JSONObject().put("url", r.indexUrl).put("name", r.name)
                .put("signingKey", r.signingKey.orEmpty()).put("website", r.website.orEmpty())
        })
    }

    fun removeRepo(indexUrl: String) {
        writeArray(KEY_REPOS, repos().filterNot { it.indexUrl == indexUrl }.map { r ->
            JSONObject().put("url", r.indexUrl).put("name", r.name)
                .put("signingKey", r.signingKey.orEmpty()).put("website", r.website.orEmpty())
        })
    }

    fun installed(): List<MihonInstalledExtension> = readArray(KEY_INSTALLED).mapNotNull { item ->
        val pkg = item.optString("pkg").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MihonInstalledExtension(
            pkg = pkg,
            name = item.optString("name").ifBlank { pkg },
            versionCode = item.optLong("versionCode"),
            versionName = item.optString("versionName"),
            repoUrl = item.optString("repoUrl"),
            iconUrl = item.optString("iconUrl").takeIf { it.isNotBlank() },
            contentWarning = item.optInt("contentWarning"),
            languages = item.optJSONArray("languages")?.let { array -> List(array.length()) { array.optString(it) } }.orEmpty(),
        )
    }

    fun saveInstalled(extension: MihonInstalledExtension) {
        writeInstalled(installed().filterNot { it.pkg == extension.pkg } + extension)
    }

    fun removeInstalled(pkg: String) {
        writeInstalled(installed().filterNot { it.pkg == pkg })
        setEnabled(pkg, true)
    }

    fun isEnabled(pkg: String): Boolean = prefs?.getStringSet(KEY_DISABLED, emptySet())?.contains(pkg) != true

    fun setEnabled(pkg: String, enabled: Boolean) {
        val current = prefs?.getStringSet(KEY_DISABLED, emptySet()).orEmpty().toMutableSet()
        if (enabled) current.remove(pkg) else current.add(pkg)
        prefs?.edit()?.putStringSet(KEY_DISABLED, current)?.apply()
    }

    private fun writeInstalled(list: List<MihonInstalledExtension>) {
        writeArray(KEY_INSTALLED, list.map { e ->
            JSONObject().put("pkg", e.pkg).put("name", e.name).put("versionCode", e.versionCode)
                .put("versionName", e.versionName).put("repoUrl", e.repoUrl).put("iconUrl", e.iconUrl.orEmpty())
                .put("contentWarning", e.contentWarning).put("languages", JSONArray(e.languages))
        })
    }

    private fun readArray(key: String): List<JSONObject> {
        val raw = prefs?.getString(key, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { array.getJSONObject(it) }
        }.getOrDefault(emptyList())
    }

    private fun writeArray(key: String, items: List<JSONObject>) {
        prefs?.edit()?.putString(key, JSONArray(items).toString())?.apply()
    }
}
