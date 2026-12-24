package it.dogior.hadEnough.tmdb

import android.content.SharedPreferences
import it.dogior.hadEnough.StreamCenterPlugin

/** Senza una chiave API valida StreamCenter non chiede nulla a TMDB: i metadati arrivano dalle fonti. */
internal class TmdbApiKeyRequiredException :
    IllegalStateException("Metadati TMDB disponibili solo con una chiave API: aggiungila in Fonti › TMDB")

internal object StreamCenterTmdbAccess {
    /** True solo con una chiave API inserita e non segnata come non valida. */
    fun isEnabled(sharedPref: SharedPreferences? = StreamCenterPlugin.activeSharedPref): Boolean =
        StreamCenterTmdbCredential.isActive(sharedPref ?: StreamCenterPlugin.activeSharedPref)

    /** Da chiamare prima di ogni lettura delle pagine del sito TMDB. */
    fun requireEnabled(sharedPref: SharedPreferences? = StreamCenterPlugin.activeSharedPref) {
        if (!isEnabled(sharedPref)) throw TmdbApiKeyRequiredException()
    }
}
