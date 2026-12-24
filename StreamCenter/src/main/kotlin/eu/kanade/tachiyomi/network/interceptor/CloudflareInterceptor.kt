package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.AndroidCookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Port of Mihon's CloudflareInterceptor: when a site answers with a Cloudflare challenge, an invisible
 * WebView solves it and the clearance cookie is reused for the request. Extensions also check that the
 * default client contains this class. Uses only the plain WebView APIs (the path Mihon takes on WebViews
 * without isolated worlds), so it needs no androidx.webkit.
 */
class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    private val defaultUserAgentProvider: () -> String,
) : Interceptor {

    private val mainHandler = Handler(Looper.getMainLooper())

    // Requests to a host share its lock while a challenge is solved, so they wait for one WebView.
    private val hostLocks = ConcurrentHashMap<String, ReentrantReadWriteLock>()

    private val listenerScript = """
        addEventListener("message", ({data}) => {
            if (data?.source === "cloudflare-challenge") {
                mihon?.postMessage(data.event);
            }
        })
    """.trimIndent()

    private fun shouldIntercept(response: Response): Boolean =
        response.header("cf-mitigated") == "challenge" && response.header("Server") in SERVER_CHECK

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val lock = hostLocks.computeIfAbsent(request.url.host) { ReentrantReadWriteLock() }

        val (response, clearance) = lock.read {
            val response = chain.proceed(request)
            if (!shouldIntercept(response)) return response
            response to clearance(request.url)
        }

        lock.write {
            // Another request may have solved the challenge while this one waited.
            if (isCleared(request.url, clearance)) {
                response.close()
            } else {
                solve(request, response, clearance)
            }
        }
        return chain.proceed(request)
    }

    private fun clearance(url: HttpUrl): String? =
        cookieManager.get(url).firstOrNull { it.name == "cf_clearance" }?.value

    private fun isCleared(url: HttpUrl, previousClearance: String?): Boolean {
        val clearance = clearance(url)
        return !clearance.isNullOrBlank() && clearance != previousClearance
    }

    private fun solve(request: Request, response: Response, clearance: String?) {
        try {
            response.close()
            cookieManager.remove(request.url, COOKIE_NAMES, 0)
            resolveWithWebView(request, clearance)
        } catch (e: CloudflareBypassException) {
            throw IOException("Protezione Cloudflare non superata: riprova o apri il sito nel browser", e)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun resolveWithWebView(originalRequest: Request, originalClearance: String?) {
        // OkHttp interceptors are synchronous: wait here until the WebView is done.
        val latch = CountDownLatch(1)
        var webview: WebView? = null
        var challengeFound = false
        var cloudflareBypassed = false
        var challengeFailed = false
        var isRenderProcessGone = false

        val challengeUrl = if (originalRequest.method == "GET") {
            originalRequest.url.toString()
        } else {
            originalRequest.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        }
        val headers = originalRequest.headers.toWebViewHeaders()

        mainHandler.post {
            val view = try {
                WebView(context)
            } catch (e: Throwable) {
                latch.countDown()
                return@post
            }
            webview = view
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = originalRequest.header("User-Agent") ?: defaultUserAgentProvider()
            }
            CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(view, true)
            }

            fun onChallengeEvent(event: String) {
                when (event) {
                    // The challenge cannot be solved without the user, abort.
                    "interactiveBegin" -> latch.countDown()
                    "fail" -> {
                        challengeFailed = true
                        latch.countDown()
                    }
                }
            }

            view.addJavascriptInterface(
                object {
                    @Suppress("unused")
                    @JavascriptInterface
                    fun postMessage(event: String) {
                        mainHandler.post { onChallengeEvent(event) }
                    }
                },
                "mihon",
            )

            view.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    if (!challengeFailed && isCleared(originalRequest.url, originalClearance)) {
                        cloudflareBypassed = true
                        latch.countDown()
                    }
                    if (url == challengeUrl) {
                        if (!challengeFound) {
                            // The first request didn't return the challenge, abort.
                            latch.countDown()
                        } else {
                            view.evaluateJavascript(listenerScript, null)
                        }
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    errorResponse: WebResourceResponse?,
                ) {
                    if (request?.isForMainFrame == true) {
                        if (errorResponse?.responseHeaders?.get("cf-mitigated") == "challenge") {
                            challengeFound = true
                        } else {
                            latch.countDown()
                        }
                    }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    isRenderProcessGone = true
                    latch.countDown()
                    return true
                }
            }

            view.loadUrl(challengeUrl, headers)
        }

        latch.await(30, TimeUnit.SECONDS)

        mainHandler.post {
            webview?.run {
                if (!isRenderProcessGone) {
                    removeJavascriptInterface("mihon")
                    stopLoading()
                }
                destroy()
            }
        }

        if (!cloudflareBypassed) {
            // A clearance from a failed challenge would only be rejected again.
            cookieManager.remove(originalRequest.url, COOKIE_NAMES, 0)
            throw CloudflareBypassException()
        }
    }

    private fun Headers.toWebViewHeaders(): Map<String, String> =
        names().filterNot { it.lowercase() in WEBVIEW_SKIPPED_HEADERS }.associateWith { get(it).orEmpty() }

    private class CloudflareBypassException : Exception()

    private companion object {
        val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")
        val COOKIE_NAMES = listOf("cf_clearance")
        val WEBVIEW_SKIPPED_HEADERS = setOf("user-agent", "content-type", "content-length", "accept-encoding", "host")
    }
}
