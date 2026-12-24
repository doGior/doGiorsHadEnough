package it.dogior.hadEnough.manga

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Reading progress of one title: last page of each started chapter and the chapters already read. */
internal class MangaReaderProgress(private val preferences: SharedPreferences?, private val book: MangaReaderBook) {
    private val key = "mangaBook:${book.id}"
    private val pages = linkedMapOf<String, Int>()
    private val read = linkedSetOf<String>()

    init {
        runCatching {
            val saved = JSONObject(preferences?.getString(key, null) ?: "{}")
            saved.optJSONObject("pages")?.let { all -> all.keys().forEach { pages[it] = all.optInt(it) } }
            saved.optJSONArray("read")?.let { all -> repeat(all.length()) { read += all.optString(it) } }
        }
    }

    fun isRead(chapter: MangaReaderChapter) = chapter.id in read

    fun isStarted(chapter: MangaReaderChapter) = chapter.id in pages || legacyPage(chapter) != null

    fun page(chapter: MangaReaderChapter): Int = pages[chapter.id] ?: legacyPage(chapter) ?: 0

    fun save(chapter: MangaReaderChapter, page: Int, finished: Boolean) {
        if (pages[chapter.id] == page && (!finished || chapter.id in read)) return
        pages[chapter.id] = page
        if (finished) read += chapter.id
        preferences?.edit()
            ?.putString(key, JSONObject().put("pages", JSONObject(pages as Map<*, *>)).put("read", JSONArray(read)).toString())
            ?.remove(legacyKey(chapter))
            ?.apply()
    }

    // Until version 16 every chapter had its own preference.
    private fun legacyKey(chapter: MangaReaderChapter) = "mangaPage:${book.id}:${chapter.url}"

    private fun legacyPage(chapter: MangaReaderChapter): Int? =
        preferences?.getInt(legacyKey(chapter), -1)?.takeIf { it >= 0 }
}
