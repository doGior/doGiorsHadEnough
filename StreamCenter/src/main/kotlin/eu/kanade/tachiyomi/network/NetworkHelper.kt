package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * StreamCenter's version of Mihon's NetworkHelper: same public members that extensions use,
 * built on StreamCenter's rules (the VPN protection blocks every request while it is active).
 * Cloudflare challenges are solved by [CloudflareInterceptor], as in Mihon.
 */
class NetworkHelper(private val context: Context) {

    val cookieJar = AndroidCookieJar()

    private val vpnGuardInterceptor = Interceptor { chain ->
        if (!StreamCenterVpnGuard.canUseInternet()) throw IOException("VPN spenta: attivala o disattiva Protezione VPN in StreamCenter.")
        chain.proceed(chain.request())
    }

    // CloudStream has no Zstd decoder (it needs a native library), so never let a server answer with zstd:
    // drop it from Accept-Encoding, whoever set it (extensions often copy a browser's header).
    private val noZstdInterceptor = Interceptor { chain ->
        val request = chain.request()
        val accept = request.header("Accept-Encoding")
        if (accept == null || !accept.contains("zstd", ignoreCase = true)) return@Interceptor chain.proceed(request)
        val cleaned = accept.split(',').map { it.trim() }
            .filter { it.isNotEmpty() && !it.contains("zstd", ignoreCase = true) }
            .joinToString(", ")
        val builder = request.newBuilder()
        if (cleaned.isEmpty()) builder.removeHeader("Accept-Encoding") else builder.header("Accept-Encoding", cleaned)
        chain.proceed(builder.build())
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(30.seconds)
            .readTimeout(30.seconds)
            .callTimeout(2.minutes)
            .cache(Cache(directory = File(context.cacheDir, "streamcenter_mihon_network"), maxSize = 5L * 1024 * 1024))
            .addInterceptor(vpnGuardInterceptor)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addInterceptor(UserAgentInterceptor(::defaultUserAgentProvider))
            .addInterceptor(CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider))
            .addNetworkInterceptor(noZstdInterceptor)
            .build()
    }

    @Deprecated("The regular client handles Cloudflare by default")
    @Suppress("UNUSED")
    val cloudflareClient: OkHttpClient get() = client

    fun defaultUserAgentProvider() = DEFAULT_USER_AGENT

    private companion object {
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
