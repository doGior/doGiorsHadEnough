package it.dogior.hadEnough.playback

import com.lagradost.cloudstream3.utils.ExtractorLink
import java.util.Locale
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.decodeBase64

/** Name of a site without subdomain and extension, so it survives a change of domain: "v.site.co" is "site". */
internal fun siteLabel(host: String): String {
    val parts = host.lowercase(Locale.ROOT).split('.').filter(String::isNotEmpty)
    if (parts.size < 2 || ':' in host || parts.all { part -> part.all(Char::isDigit) }) return host.lowercase(Locale.ROOT)
    val shortSuffix = parts.size > 2 && parts.last().length == 2 && parts[parts.lastIndex - 1].length <= 3
    return parts[parts.lastIndex - if (shortSuffix) 2 else 1]
}

internal fun siteLabelOf(url: String?): String? = url?.trim()?.toHttpUrlOrNull()?.host?.let(::siteLabel)

/**
 * What a link says about where its video comes from: the address of the file, the page it was taken from, the
 * site and the name of the source. Everything is read from the link, no source is known by name here.
 */
internal class PlaybackLinkIdentity private constructor(
    private val address: Address?,
    private val pages: Set<Address>,
    private val homeSite: String?,
    private val names: Set<String>,
    private val languages: Set<String>,
    private val audio: AnimeAudio?,
    private val quality: Int?,
) {
    private class Address(val site: String, val path: String, val query: Map<String, String>, val hasId: Boolean) {
        fun isSameAs(other: Address): Boolean = hasId && site == other.site && path == other.path &&
            query.none { (key, value) -> other.query[key]?.let { it != value } == true }
    }

    fun isSameVideoAs(other: PlaybackLinkIdentity): Boolean {
        if (audio != null && other.audio != null && audio != other.audio) return false
        if (languages.isNotEmpty() && other.languages.isNotEmpty() && languages.none { it in other.languages }) return false
        if (address != null && other.address != null && address.isSameAs(other.address)) return true
        if (pages.any { page -> other.pages.any(page::isSameAs) }) return true
        return homeSite != null && homeSite == other.homeSite && names.any { it in other.names } &&
            languages == other.languages && audio == other.audio &&
            (quality == null || other.quality == null || quality == other.quality)
    }

    /** True when the link looks taken from the source called [sourceName] or from its [sourceSite]. */
    fun comesFrom(sourceName: String, sourceSite: String?): Boolean =
        normalizedName(sourceName)?.let { it in names } == true || sourceSite != null && (address?.site == sourceSite || homeSite == sourceSite || pages.any { it.site == sourceSite })

    companion object {
        private const val VOLATILE_LENGTH = 16
        private val embeddedUrl = Regex("https?://[^\\s\"'<>|]+", RegexOption.IGNORE_CASE)
        private val manifestExtension = Regex("\\.(m3u8|mpd)$", RegexOption.IGNORE_CASE)
        private val timestamp = Regex("\\d{10}|\\d{13}")
        private val longNumber = Regex("\\d{3,}")
        private val flag = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")
        private val firstWord = Regex("^[\\p{L}\\p{N}]+")

        fun of(link: ExtractorLink): PlaybackLinkIdentity {
            val headers = link.headers.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }
            return PlaybackLinkIdentity(
                address = link.url.trim().toHttpUrlOrNull()?.let(::addressOf),
                pages = embeddedUrl.findAll(link.extractorData.orEmpty())
                    .mapNotNull { it.value.toHttpUrlOrNull()?.let(::addressOf) }.filter { it.hasId }.toSet(),
                homeSite = listOf(link.referer, headers["referer"], headers["origin"]).firstNotNullOfOrNull(::siteLabelOf),
                names = setOfNotNull(normalizedName(link.source), firstWord.find(link.name.trim())?.value?.let(::normalizedName)),
                languages = flag.findAll(link.name).map { it.value }.toSet(),
                audio = AnimeAudio.of(link),
                quality = link.quality.takeIf { it > 0 },
            )
        }

        private fun normalizedName(value: String): String? =
            value.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit).takeIf { it.length > 2 }

        /** Signatures, expiry dates and other values made to change at every request are left out. */
        private fun addressOf(url: HttpUrl): Address {
            proxiedUrl(url)?.let { return addressOf(it) }
            val segments = url.pathSegments.filter(String::isNotEmpty)
            return Address(
                site = siteLabel(url.host),
                path = segments.joinToString("/").replace(manifestExtension, "").lowercase(Locale.ROOT),
                query = url.queryParameterNames.mapNotNull { key ->
                    url.queryParameter(key)?.takeUnless { it.isBlank() || it.length >= VOLATILE_LENGTH || timestamp.matches(it) }
                        ?.let { key.lowercase(Locale.ROOT) to it }
                }.toMap(),
                hasId = segments.any { segment ->
                    longNumber.containsMatchIn(segment) || segment.length >= 8 && segment.any(Char::isDigit)
                },
            )
        }

        /** The address inside a proxy link, plain or in Base64: the proxy itself says nothing about the video. */
        private fun proxiedUrl(url: HttpUrl): HttpUrl? = url.queryParameterNames.asSequence()
            .mapNotNull(url::queryParameter)
            .filter { it.length >= VOLATILE_LENGTH }
            .mapNotNull { value ->
                val text = if (value.startsWith("http", ignoreCase = true)) value
                else value.takeIf { it.startsWith("aHR0c") }?.decodeBase64()?.utf8()
                text?.toHttpUrlOrNull()
            }
            .firstOrNull { inner -> inner.pathSegments.any(String::isNotEmpty) }
    }
}

/** Recognizes the same video offered by two different sources. Links of a single source are never compared. */
internal class DuplicateLinks {
    private class Seen(val origin: String, val identity: PlaybackLinkIdentity)

    private val seen = mutableListOf<Seen>()

    /** Remembers the link and returns false when another [origin] already offered it. */
    fun add(origin: String, identity: PlaybackLinkIdentity): Boolean = synchronized(seen) {
        if (seen.any { it.origin != origin && it.identity.isSameVideoAs(identity) }) return false
        seen += Seen(origin, identity)
        true
    }
}

/**
 * Shows each video once. When an extension finds a link that StreamCenter is about to look for on its own, the
 * link waits for that source: it is dropped if the source works and shown if it does not.
 */
internal class DuplicateSourceFilter(private val emit: (PlaybackSource, ExtractorLink) -> Unit) {
    private class Expected(val name: String, val site: String?)

    private class Waiting(val source: PlaybackSource, val link: ExtractorLink, val identity: PlaybackLinkIdentity)

    private val lock = Any()
    private val pending = mutableMapOf<String, Expected>()
    private val waiting = mutableListOf<Waiting>()
    private val duplicates = DuplicateLinks()

    var hidden = 0
        private set

    /** Announces a source of StreamCenter that is going to be asked for its links. */
    fun expect(source: PlaybackSource, url: String) = synchronized(lock) {
        pending[source.key] = Expected(source.name, siteLabelOf(url))
    }

    fun add(source: PlaybackSource, link: ExtractorLink) = synchronized(lock) {
        val item = Waiting(source, link, PlaybackLinkIdentity.of(link))
        if (source.key !in pending && isExpected(item.identity)) waiting += item else show(item)
    }

    /** To call when a source of StreamCenter has finished, with or without links. */
    fun finished(sourceKey: String) = synchronized(lock) {
        if (pending.remove(sourceKey) != null) release { !isExpected(it.identity) }
    }

    fun finishedAll() = synchronized(lock) {
        pending.clear()
        release { true }
    }

    private fun release(ready: (Waiting) -> Boolean) {
        val (free, held) = waiting.partition(ready)
        waiting.clear()
        waiting += held
        free.forEach(::show)
    }

    private fun isExpected(identity: PlaybackLinkIdentity) =
        pending.values.any { identity.comesFrom(it.name, it.site) }

    private fun show(item: Waiting) {
        if (duplicates.add(item.source.key, item.identity)) emit(item.source, item.link) else hidden++
    }
}
