package eu.kanade.tachiyomi

import eu.kanade.tachiyomi.source.model.SManga
import it.dogior.hadEnough.BuildConfig
import it.dogior.hadEnough.mihon.MihonSettings

/** Used by Mihon extensions: same API as Mihon's AppInfo, answered for StreamCenter. */
@Suppress("UNUSED")
object AppInfo {
    fun getVersionCode(): Int = BuildConfig.PLUGIN_VERSION.toIntOrNull() ?: 1

    fun getVersionName(): String = "StreamCenter ${BuildConfig.PLUGIN_VERSION}"

    fun getSupportedImageMimeTypes(): List<String> =
        listOf("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif", "image/heif", "image/jxl")

    fun getMaxContentRating(): SManga.ContentRating =
        if (MihonSettings.allowAdult()) SManga.ContentRating.Adults else SManga.ContentRating.Mature
}
