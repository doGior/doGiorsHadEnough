package it.dogior.hadEnough.mihon

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import java.util.Locale

/**
 * Turns what an extension says about a title and its chapters into the texts of a CloudStream page.
 * CloudStream has no fields for authors, scanlators and the like, so they go in the descriptions, which it
 * reads as HTML: line breaks have to be written as tags.
 */
internal object MihonMetadata {
    /** Not blank for CloudStream, but shown as nothing: see [chapterDescription]. */
    private const val INVISIBLE = "<b></b>"
    private const val BREAK = "<br>"

    private val NUMBER = Regex("""\d+(?:\.\d+)?[a-z]?""")
    private val UNKNOWN_LANGUAGES = setOf("", "mul", "und", "all", "other")
    private val NAME_SEPARATORS = charArrayOf(' ', '-', '_', ',', ':', '\u2013', '\u2014', '\t', '\u00a0')
    private val NOT_A_TAG = Regex("""<(?!/?(?:br|p|b|i|u|em|strong|a|div|span|ul|li)\b)""", RegexOption.IGNORE_CASE)
    private val LINE_BREAK = Regex("""\r\n|\r|\n""")
    private val MARKDOWN_RULE = Regex("""(?m)^[ \t]*(?:-{3,}|\*{3,}|_{3,})[ \t]*$""")
    private val MARKDOWN_HEADING = Regex("""(?m)^[ \t]*#{1,6}[ \t]+(.+?)[ \t#]*$""")
    private val MARKDOWN_BOLD = Regex("""\*\*(\S(?:.*?\S)?)\*\*|__(\S(?:.*?\S)?)__""")
    private val MARKDOWN_LINK = Regex("""\[([^\]\n]+)]\((?:https?://)[^)\s]+\)""")
    private val EMPTY_LINES = Regex("""\n[ \t]*(?:\n[ \t]*)+""")

    /** Keeps what the list already said about a title when its details leave it out, like Mihon does. */
    fun complete(details: SManga, known: SManga?): SManga {
        if (known == null) return details
        if (details.thumbnail_url.isNullOrBlank()) details.thumbnail_url = known.thumbnail_url
        if (details.author.isNullOrBlank()) details.author = known.author
        if (details.artist.isNullOrBlank()) details.artist = known.artist
        if (details.description.isNullOrBlank()) details.description = known.description
        if (details.genres.isEmpty()) details.genres = known.genres
        if (details.status == SManga.UNKNOWN) details.status = known.status
        return details
    }

    /** Chapter name without the title in front, as shown by Mihon. */
    fun chapterName(chapter: SChapter, mangaTitle: String): String {
        val name = chapter.name.trim()
        return name.removePrefix(mangaTitle).trim(*NAME_SEPARATORS)
            .ifEmpty { name }
            .ifEmpty { known(chapter.number)?.let { "Capitolo $it" }.orEmpty() }
    }

    fun plot(manga: SManga): String? {
        val author = manga.author?.trim()?.ifEmpty { null }
        val artist = manga.artist?.trim()?.ifEmpty { null }
        val heading = listOfNotNull(
            author?.let { line(if (it == artist) "Autore e disegnatore" else "Autore", it) },
            artist?.takeIf { it != author }?.let { line("Disegnatore", it) },
            status(manga.status)?.let { line("Stato", it) },
        )
        val details = buildList {
            manga.altTitles.filter(String::isNotBlank).takeIf { it.isNotEmpty() }
                ?.let { add(line("Titoli alternativi", it.joinToString(", "))) }
            language(manga.originalLanguage)?.let { add(line("Lingua originale", it)) }
            manga.extraInfo.forEach { add(line(it.label, it.value)) }
            manga.rating?.votes?.let { add(line("Voti", count(it.toLong()))) }
            manga.stats.views?.let { add(line("Visualizzazioni", count(it))) }
            manga.stats.likes?.let { add(line("Mi piace", count(it))) }
            manga.stats.followers?.let { add(line("Seguaci", count(it))) }
            manga.externalLinks.forEach { add(line(it.label, it.url)) }
        }
        return listOfNotNull(
            heading.joinToString(BREAK),
            manga.description?.let(::html),
            details.joinToString(BREAK),
        ).filter(String::isNotEmpty).joinToString(BREAK + BREAK).ifEmpty { null }
    }

    /**
     * Scanlators and the other details of a chapter. CloudStream shows the date of an episode only if it also
     * has a description or a picture, so a chapter with nothing but the date gets a description without text.
     */
    fun chapterDescription(chapter: SChapter): String? {
        val name = chapter.name
        val summary = listOfNotNull(
            known(chapter.volume)?.takeIf { !name.contains("vol", ignoreCase = true) }?.let { "Volume $it" },
            known(chapter.number)?.takeIf { !mentions(name, it) }?.let { "Capitolo $it" },
            chapter.scanlators.filter(String::isNotBlank).joinToString(", ").ifEmpty { null },
            language(chapter.language),
            access(chapter.contentAccess),
            "Con musica".takeIf { chapter.hasMusic },
            chapter.stats.views?.let { "${count(it)} visualizzazioni" },
            chapter.stats.likes?.let { "${count(it)} mi piace" },
        ).joinToString(" · ", transform = ::escape)
        return listOfNotNull(summary, chapter.note?.let(::html)).filter(String::isNotEmpty).joinToString(BREAK)
            .ifEmpty { INVISIBLE.takeIf { chapter.date_upload > 0 } }
    }

    fun contentRating(manga: SManga): String? = when (manga.contentRating) {
        SManga.ContentRating.Everyone -> "Per tutti"
        SManga.ContentRating.Teen -> "Ragazzi"
        SManga.ContentRating.Mature -> "Pubblico maturo"
        SManga.ContentRating.Adults -> "+18"
        null -> null
    }

    /** The states CloudStream cannot show: it only knows ongoing and completed. */
    private fun status(status: Int): String? = when (status) {
        SManga.LICENSED -> "Con licenza"
        SManga.PUBLISHING_FINISHED -> "Pubblicazione terminata"
        SManga.CANCELLED -> "Cancellato"
        SManga.ON_HIATUS -> "In pausa"
        SManga.DROPPED -> "Abbandonato dalla fonte"
        SManga.UPCOMING -> "In arrivo"
        else -> null
    }

    private fun access(access: SChapter.ContentAccess): String? = when (access) {
        SChapter.ContentAccess.Open, SChapter.ContentAccess.Unlocked -> null
        SChapter.ContentAccess.Locked -> "Bloccato"
        is SChapter.ContentAccess.Scheduled -> "Disponibile dal " +
            DateFormat.getDateInstance(DateFormat.LONG, Locale.ITALY).format(Date(access.unlockAt.toEpochMilliseconds()))
    }

    private fun known(number: String?): String? = number?.trim()?.takeIf(NUMBER::matches)

    private fun mentions(name: String, number: String): Boolean =
        Regex("""(?<![\d.])0*${Regex.escape(number)}(?![\d])""").containsMatchIn(name)

    private fun language(tag: String?): String? = tag?.takeIf { it.lowercase(Locale.ROOT) !in UNKNOWN_LANGUAGES }
        ?.let { Locale.forLanguageTag(it).getDisplayName(Locale.ITALIAN).ifBlank { it } }
        ?.replaceFirstChar { it.titlecase(Locale.ITALIAN) }

    private fun count(value: Long): String = NumberFormat.getIntegerInstance(Locale.ITALY).format(value)

    private fun line(label: String, value: String) = "<b>${escape(label.trim())}:</b> ${escape(value.trim())}"

    private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;")

    /** Descriptions come as plain text, often with some Markdown (which Mihon shows formatted). */
    private fun html(text: String): String = text.trim()
        .replace(LINE_BREAK, "\n")
        .replace(NOT_A_TAG, "&lt;")
        .replace(MARKDOWN_RULE, "")
        .replace(MARKDOWN_HEADING) { "<b>${it.groupValues[1]}</b>" }
        .replace(MARKDOWN_LINK) { it.groupValues[1] }
        .replace(MARKDOWN_BOLD) { "<b>${it.groupValues[1].ifEmpty { it.groupValues[2] }}</b>" }
        .replace(EMPTY_LINES, "\n\n")
        .trim()
        .replace("\n", BREAK)
}
