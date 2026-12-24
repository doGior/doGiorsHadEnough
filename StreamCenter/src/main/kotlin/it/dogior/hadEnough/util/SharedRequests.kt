package it.dogior.hadEnough.util

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/** Unisce le richieste uguali partite nello stesso momento: la seconda aspetta il risultato della prima. */
internal class SharedRequests<K : Any, V> {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<K, Deferred<V>>()

    suspend fun run(key: K, request: suspend () -> V): V {
        val created = scope.async(start = CoroutineStart.LAZY) { request() }
        val shared = running.putIfAbsent(key, created)
        if (shared != null) {
            created.cancel()
            return shared.await()
        }
        created.invokeOnCompletion { running.remove(key, created) }
        return created.await()
    }
}
