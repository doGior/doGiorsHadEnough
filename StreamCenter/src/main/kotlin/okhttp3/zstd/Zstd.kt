package okhttp3.zstd

import okhttp3.CompressionInterceptor
import okio.BufferedSource
import okio.Source
import java.io.IOException

/**
 * Stand-in for okhttp-zstd, which Mihon extensions reference (e.g. CompressionInterceptor(Zstd, Brotli, Gzip)).
 * The real module needs a native library that a CloudStream plugin cannot load. This object keeps those
 * extensions working: it advertises an encoding no server uses (its name must not contain "zstd": servers match
 * the word), and NetworkHelper strips zstd from Accept-Encoding, so responses arrive as Brotli or Gzip instead.
 */
object Zstd : CompressionInterceptor.DecompressionAlgorithm {
    override val encoding: String get() = "x-streamcenter-none"

    override fun decompress(compressedSource: BufferedSource): Source =
        throw IOException("Compressione Zstd non supportata da StreamCenter")
}
