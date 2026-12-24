package it.dogior.hadEnough.manga

import android.webkit.WebResourceResponse
import it.dogior.hadEnough.util.StreamCenterVpnGuard

/**
 * [url] is the address the source understands; [id] identifies the chapter in the saved progress
 * and must stay the same between one opening and the next. [episodeId] is the chapter in the
 * CloudStream details page, marked as watched when the chapter is finished; null if unknown.
 */
internal data class MangaReaderChapter(
    val title: String,
    val url: String,
    val id: String = url,
    val episodeId: Int? = null,
)

/** A title opened in the manga player. [id] keeps reading mode and progress separate per title. */
internal data class MangaReaderBook(
    val id: String,
    val title: String,
    val chapters: List<MangaReaderChapter>,
    val isManhwa: Boolean = false,
)

/**
 * Where the manga player gets its pages from. The player itself never contacts a website:
 * a source returns the image addresses of a chapter and says whether they may be loaded.
 */
internal interface MangaReaderSource {
    /** False when the source has been switched off. */
    val enabled: Boolean get() = true

    /** True when the pages come from the internet, so StreamCenter's VPN protection applies. */
    val requiresInternet: Boolean

    /** Shown in the player when [canLoad] is false. */
    val blockedMessage: String get() = "Lettura bloccata: controlla la fonte e la Protezione VPN."

    /** Image addresses (https or http) of a chapter, in reading order. */
    suspend fun pages(chapterUrl: String): List<String>

    /**
     * Serves a page image itself (with the site's headers, cookies and image decoding), or null to
     * let the viewer download [url] directly. Called off the main thread.
     */
    fun loadImage(url: String): WebResourceResponse? = null

    /** Starts downloading images that will be needed soon, most urgent first. */
    fun preload(urls: List<String>) = Unit

    /** The player has been closed: stop pending downloads and free memory. */
    fun close() = Unit

    fun canLoad(): Boolean = enabled && (!requiresInternet || StreamCenterVpnGuard.canUseInternet())
}
