package it.dogior.hadEnough.manga

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Dialog
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.ui.result.VideoWatchState
import com.lagradost.cloudstream3.utils.DataStoreHelper
import it.dogior.hadEnough.settings.StreamCenterThemes
import it.dogior.hadEnough.util.StreamCenterLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Manga player, full screen. The interface is [MangaReaderPage], a local page; this class gives it
 * chapters, page images and settings, and saves the progress. Nothing from the websites runs here:
 * the only addresses the page can load are the images returned by the [MangaReaderSource].
 */
internal class MangaReaderDialog(
    private val activity: Activity,
    private val preferences: SharedPreferences?,
    private val source: MangaReaderSource,
    private val book: MangaReaderBook,
    private var chapterIndex: Int,
    firstPages: List<String>,
) : Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val progress = MangaReaderProgress(preferences, book)
    private val images: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private val chapterPages = object : LinkedHashMap<Int, Deferred<List<String>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Deferred<List<String>>>?) = size > 4
    }.also { it[chapterIndex] = CompletableDeferred(firstPages) }
    private var pages: List<String> = firstPages
    private var chapterJob: Job? = null
    private var cutout: Insets = Insets.NONE
    private var pageReady = false
    private var closed = false
    private var watchedChanged = false
    private lateinit var webView: WebView
    private val owner = activity as? LifecycleOwner
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_DESTROY) dismiss()
    }
    private val modeKey = "mangaMode:${book.id}"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(context).apply {
            setBackgroundColor(Color.BLACK)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true // Only the script of MangaReaderPage: see its Content-Security-Policy.
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                setSupportZoom(false)
                textZoom = 100
            }
            webViewClient = PageClient()
            addJavascriptInterface(Bridge(), "SC")
        }
        setContentView(webView, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                attributes = attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        hideSystemBars()
        ViewCompat.setOnApplyWindowInsetsListener(webView) { _, insets ->
            cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            sendInsets()
            WindowInsetsCompat.CONSUMED
        }
        owner?.lifecycle?.addObserver(lifecycleObserver)
        setOnDismissListener {
            closed = true
            owner?.lifecycle?.removeObserver(lifecycleObserver)
            scope.cancel()
            source.close()
            webView.stopLoading()
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
            // The details page behind the player still shows the chapters as they were before reading.
            if (watchedChanged) ResultFragment.updateUI()
        }
        webView.loadDataWithBaseURL(MangaReaderPage.ORIGIN, MangaReaderPage.HTML, "text/html", "UTF-8", null)
        webView.requestFocus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        val window = window ?: return
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!pageReady) return dismiss()
        // The page first closes an open panel; if there was nothing to close, the player closes.
        webView.evaluateJavascript("Reader.back()") { handled -> if (handled != "true" && !closed) dismiss() }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            else -> return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN && pageReady) js("Reader.key('$key')")
        return true
    }

    // ---- Towards the page ----

    private fun js(script: String) {
        if (!closed) webView.evaluateJavascript(script, null)
    }

    private fun send(function: String, data: JSONObject) {
        val json = data.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        js("Reader.$function($json)")
    }

    private fun sendInsets() {
        if (!pageReady) return
        val density = context.resources.displayMetrics.density
        fun css(value: Int) = (value / density).toInt()
        js("Reader.insets(${css(cutout.top)},${css(cutout.right)},${css(cutout.bottom)},${css(cutout.left)})")
    }

    private fun initialize() {
        val theme = StreamCenterThemes.active
        val savedMode = preferences?.getString(modeKey, null)
            ?: "v".takeIf { preferences?.getBoolean("mangaVertical:${book.id}", false) == true }
        val mode = savedMode ?: if (book.isManhwa) "v" else preferences?.getString(KEY_PAGED_MODE, null) ?: "ltr"
        val chapters = JSONArray()
        book.chapters.forEach { chapter ->
            val state = if (progress.isRead(chapter)) 2 else if (progress.isStarted(chapter)) 1 else 0
            chapters.put(JSONObject().put("t", chapter.title).put("s", state).put("p", progress.page(chapter)))
        }
        send("init", JSONObject()
            .put("title", book.title)
            .put("chapters", chapters)
            .put("modeSet", savedMode != null || book.isManhwa)
            .put("prefs", JSONObject()
                .put("mode", mode)
                .put("fit", preferences?.getString(KEY_OPTION + "fit", null) ?: "page")
                .put("bg", preferences?.getString(KEY_OPTION + "bg", null) ?: "black")
                .put("number", preferences?.getString(KEY_OPTION + "number", null) ?: "on")
                .put("light", preferences?.getString(KEY_OPTION + "light", null)?.toIntOrNull() ?: 100))
            .put("colors", JSONObject()
                .put("bg", theme.background)
                .put("surface", theme.surface)
                .put("sunken", theme.surfaceSunken)
                .put("text", theme.text)
                .put("muted", theme.muted)
                .put("stroke", theme.stroke)
                .put("accent", theme.accent)
                .put("tile", theme.accentTile)))
        sendInsets()
        openPages(chapterIndex, pages)
    }

    private fun openPages(index: Int, newPages: List<String>) {
        chapterIndex = index
        pages = newPages
        images += newPages
        send("open", JSONObject()
            .put("index", index)
            .put("pages", JSONArray(newPages))
            .put("saved", progress.page(book.chapters[index])))
        if (!source.canLoad()) showBlocked()
    }

    private fun showBlocked() = js("Reader.blocked(${JSONObject.quote(source.blockedMessage)})")

    // ---- Chapters ----

    /** Pages of a chapter, asked to the source once: the next chapter is requested ahead of time. */
    private fun pagesOf(index: Int): Deferred<List<String>> {
        chapterPages[index]?.takeUnless { it.isCancelled }?.let { return it }
        return scope.async(Dispatchers.IO) { source.pages(book.chapters[index].url) }.also { chapterPages[index] = it }
    }

    private fun openChapter(index: Int) {
        if (index !in book.chapters.indices) return
        chapterJob?.cancel()
        chapterJob = scope.launch {
            try {
                openPages(index, pagesOf(index).await())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                chapterPages.remove(index)
                val message = error.message?.takeIf(String::isNotBlank) ?: "Impossibile caricare il capitolo."
                send("fail", JSONObject().put("index", index).put("message", message))
            }
        }
    }

    private fun prefetchChapter(index: Int) {
        if (index !in book.chapters.indices || index in chapterPages || !source.canLoad()) return
        scope.launch {
            try {
                val next = pagesOf(index).await()
                images += next
                source.preload(next.take(2))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The reader will ask again, and show the error, when the chapter is opened.
                chapterPages.remove(index)
            }
        }
    }

    /** Same mark as "Segna come visto" in the CloudStream chapter list. */
    private fun markWatched(chapter: MangaReaderChapter) {
        val id = chapter.episodeId ?: return
        if (DataStoreHelper.getVideoWatchState(id) == VideoWatchState.Watched) return
        DataStoreHelper.setVideoWatchState(id, VideoWatchState.Watched)
        watchedChanged = true
    }

    private fun savePreference(name: String, value: String) {
        preferences?.edit()?.apply {
            if (name == "mode") {
                putString(modeKey, value)
                if (value != "v") putString(KEY_PAGED_MODE, value)
            } else {
                putString(KEY_OPTION + name, value)
            }
        }?.apply()
    }

    /** Called by the page on a WebView thread: everything moves to the main thread. */
    @Suppress("unused")
    internal inner class Bridge {
        private fun onMain(block: () -> Unit) {
            activity.runOnUiThread { if (!closed) block() }
        }

        @JavascriptInterface
        fun ready() = onMain { pageReady = true; initialize() }

        @JavascriptInterface
        fun close() = onMain { dismiss() }

        @JavascriptInterface
        fun chapter(index: Int) = onMain { openChapter(index) }

        @JavascriptInterface
        fun prefetch(index: Int) = onMain { prefetchChapter(index) }

        @JavascriptInterface
        fun page(chapter: Int, page: Int, finished: Boolean) = onMain {
            book.chapters.getOrNull(chapter)?.let {
                progress.save(it, page, finished)
                if (finished) markWatched(it)
            }
        }

        @JavascriptInterface
        fun near(page: Int) = onMain {
            if (source.canLoad()) source.preload((listOf(page) + (page + 1..page + 4) + (page - 1)).mapNotNull(pages::getOrNull))
        }

        @JavascriptInterface
        fun pref(name: String, value: String) = onMain { savePreference(name, value) }

        @JavascriptInterface
        fun autoVertical() = onMain { savePreference("mode", "v") }

        @JavascriptInterface
        fun retry(url: String) = onMain { if (!source.canLoad()) showBlocked() }
    }

    private inner class PageClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun shouldOverrideUrlLoading(view: WebView?, url: String?) = true

        override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
            // Android asks here for the player's own page too: an error status would replace it with the
            // WebView error screen.
            if (request?.isForMainFrame == true) {
                return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(MangaReaderPage.HTML.toByteArray()))
            }
            val url = request?.url?.toString()
            if (closed || url == null || url !in images) return empty()
            if (!source.canLoad()) {
                activity.runOnUiThread { showBlocked() }
                return empty()
            }
            return source.loadImage(url)
        }

        private fun empty() = WebResourceResponse(
            "text/plain", "UTF-8", 404, "Non disponibile", emptyMap(), ByteArrayInputStream(ByteArray(0)),
        )

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (request?.isForMainFrame != true || pageReady || closed) return
            StreamCenterLogger.logMenuError(
                action = "Lettore manga non avviato",
                throwable = IllegalStateException("${error?.errorCode}: ${error?.description}"),
                metadata = mapOf("titolo" to book.title),
            )
            Toast.makeText(activity, "Impossibile aprire il lettore: ${error?.description}", Toast.LENGTH_LONG).show()
            dismiss()
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            if (!closed) {
                Toast.makeText(activity, "Memoria esaurita: riapri il capitolo", Toast.LENGTH_LONG).show()
                dismiss()
            }
            return true
        }
    }

    private companion object {
        const val KEY_PAGED_MODE = "mangaPagedMode"
        const val KEY_OPTION = "mangaReader:"
    }
}
