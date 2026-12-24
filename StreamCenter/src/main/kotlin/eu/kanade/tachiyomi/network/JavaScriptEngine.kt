package eu.kanade.tachiyomi.network

import android.content.Context

/**
 * Same API as Mihon's JavaScriptEngine. StreamCenter does not ship QuickJS, so extensions
 * that need to run JavaScript fail with a clear message instead of crashing.
 */
@Suppress("UNUSED", "UNUSED_PARAMETER")
class JavaScriptEngine(context: Context) {
    suspend fun <T> evaluate(script: String): T =
        throw UnsupportedOperationException("Questa estensione richiede JavaScript, non supportato da StreamCenter.")
}
