package it.dogior.hadEnough.mihon

import android.app.Application
import android.content.Context
import eu.kanade.tachiyomi.network.JavaScriptEngine
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.addSingletonFactory

/**
 * Prepares what Mihon extensions expect to find in the app: Injekt with the application,
 * the network helper and the JSON/ProtoBuf parsers. Done once, before the first extension loads.
 */
internal object MihonRuntime {
    @Volatile private var initialized = false

    @OptIn(ExperimentalSerializationApi::class)
    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val application = context.applicationContext as Application
            Injekt.addSingleton<Application>(application)
            Injekt.addSingleton<Context>(application)
            Injekt.addSingletonFactory { NetworkHelper(application) }
            Injekt.addSingletonFactory { JavaScriptEngine(application) }
            Injekt.addSingletonFactory {
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                }
            }
            Injekt.addSingletonFactory<ProtoBuf> { ProtoBuf }
            initialized = true
        }
    }
}
