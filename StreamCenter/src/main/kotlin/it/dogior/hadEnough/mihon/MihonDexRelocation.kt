package it.dogior.hadEnough.mihon

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * CloudStream ships its own kotlinx.serialization, compiled for Android 6: its interfaces have lost their
 * default methods, which Mihon extensions (Android 8+) rely on, and a plugin cannot replace a class of the app.
 * So StreamCenter carries a second copy under another package name, and the extensions are renamed to match
 * before loading them. The build does the same to the plugin itself (see build.gradle.kts): keep them in step.
 *
 * The new name has the same length and the same place in alphabetical order, so inside a dex file only the
 * bytes of the strings change, never their position.
 */
internal object MihonDexRelocation {
    // Joined at run time on purpose: the build renames every "kotlinx/serialization" written in the plugin.
    private val from = listOf("kotlinx", "serialization", "").joinToString("/").toByteArray()
    private val to = listOf("kotlinx", "serializatioo", "").joinToString("/").toByteArray()

    /** Copies an extension to [target] with the renamed classes. Its resources stay as they are. */
    fun relocate(apk: File, target: File) {
        ZipFile(apk).use { input ->
            ZipOutputStream(target.outputStream().buffered()).use { output ->
                input.entries().asSequence().filterNot { it.isDirectory }.forEach { entry ->
                    val bytes = input.getInputStream(entry).use { it.readBytes() }
                    if (entry.name.matches(DEX_NAME)) relocateDex(bytes)
                    output.putNextEntry(ZipEntry(entry.name))
                    output.write(bytes)
                    output.closeEntry()
                }
            }
        }
    }

    /** Renames the strings of a dex file in place and returns how many changed. */
    fun relocateDex(dex: ByteArray): Int {
        check(dex.size > HEADER_SIZE && dex[0] == 'd'.code.toByte() && dex[1] == 'e'.code.toByte()) { "File dex non valido" }
        val header = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        val count = header.getInt(STRING_IDS_SIZE)
        val table = header.getInt(STRING_IDS_OFFSET)
        var changed = 0
        repeat(count) { index ->
            var position = header.getInt(table + index * 4)
            while (dex[position].toInt() and 0x80 != 0) position++ // Length of the string, in 7-bit groups.
            position++
            var found = false
            while (dex[position] != 0.toByte()) {
                if (from.indices.all { dex[position + it] == from[it] }) {
                    to.copyInto(dex, position)
                    position += to.size
                    found = true
                } else {
                    position++
                }
            }
            if (found) changed++
        }
        if (changed > 0) {
            val sha1 = MessageDigest.getInstance("SHA-1").apply { update(dex, 32, dex.size - 32) }.digest()
            sha1.copyInto(dex, 12)
            header.putInt(8, Adler32().apply { update(dex, 12, dex.size - 12) }.value.toInt())
        }
        return changed
    }

    private val DEX_NAME = Regex("classes\\d*\\.dex")
    private const val HEADER_SIZE = 0x70
    private const val STRING_IDS_SIZE = 0x38
    private const val STRING_IDS_OFFSET = 0x3C
}
