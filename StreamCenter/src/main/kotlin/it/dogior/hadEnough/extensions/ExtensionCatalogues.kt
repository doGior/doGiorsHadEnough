package it.dogior.hadEnough.extensions

import it.dogior.hadEnough.playback.siteLabel
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Pages of the public catalogues. Extensions built on one of them use the address of its page to name a title:
 * knowing the id is then enough to open it, without searching by name. Which extension accepts which catalogue
 * is found out from its main address, from the ids it declares and from the results it gives.
 */
internal object ExtensionCatalogues {
    private class Catalogue(val kind: String, val host: String, val path: (ExtensionPlaybackContext) -> String) {
        val site = siteLabel(host)
    }

    private val catalogues = listOf(
        Catalogue("tmdb", "www.themoviedb.org") { if (it.isMovie) "movie" else "tv" },
        Catalogue("kitsu", "kitsu.app") { "anime" },
        Catalogue("anilist", "anilist.co") { "anime" },
        Catalogue("mal", "myanimelist.net") { "anime" },
        Catalogue("imdb", "www.imdb.com") { "title" },
    )

    /** Address of the title in each catalogue accepted by [accepts], by kind of id. */
    fun pages(context: ExtensionPlaybackContext, accepts: (kind: String, site: String) -> Boolean): List<Pair<String, String>> =
        catalogues.filter { accepts(it.kind, it.site) }.mapNotNull { catalogue ->
            context.ids[catalogue.kind]?.let { id ->
                catalogue.kind to "https://${catalogue.host}/${catalogue.path(context)}/$id"
            }
        }

    fun kindOf(url: String): String? = catalogueOf(url.toHttpUrlOrNull())?.kind

    /** True when [url] is the page of this very title, whatever its name is. */
    fun isPageOf(context: ExtensionPlaybackContext, url: String): Boolean {
        val address = url.toHttpUrlOrNull() ?: return false
        val catalogue = catalogueOf(address) ?: return false
        val id = context.ids[catalogue.kind] ?: return false
        val position = address.pathSegments.indexOf(catalogue.path(context))
        val page = address.pathSegments.getOrNull(position + 1) ?: return false
        return position >= 0 && (page == id || page.startsWith("$id-"))
    }

    private fun catalogueOf(url: HttpUrl?): Catalogue? = url?.let { address ->
        siteLabel(address.host).let { site -> catalogues.firstOrNull { it.site == site } }
    }
}
