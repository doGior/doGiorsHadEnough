package it.dogior.hadEnough.mihon

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.lagradost.cloudstream3.app
import dalvik.system.DelegateLastClassLoader
import dalvik.system.DexClassLoader
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import it.dogior.hadEnough.StreamCenterPlugin
import it.dogior.hadEnough.util.StreamCenterLogger
import it.dogior.hadEnough.util.StreamCenterVpnGuard
import java.io.File
import java.security.MessageDigest

/** A source of an installed extension, ready to be used. */
internal class MihonLoadedSource(val pkg: String, val extensionName: String, val source: Source) {
    val id: Long get() = source.id
    val label: String
        get() = source.name + source.language.takeIf { it.isNotBlank() && it != "und" }?.let { " (${it.uppercase()})" }.orEmpty()
    val supportsLatest: Boolean get() = runCatching { source.supportsLatest }.getOrDefault(false)
}

/**
 * Runs code of an extension. One made for a different app fails with an Error, which would close CloudStream
 * or hide the other extensions: it becomes an ordinary exception, shown like any other failure.
 */
internal inline fun <T> mihonCall(block: () -> T): T = try {
    block()
} catch (error: LinkageError) {
    throw IllegalStateException("Estensione non compatibile (${error.javaClass.simpleName})", error)
} catch (error: NotImplementedError) {
    throw IllegalStateException("Funzione non disponibile in questa estensione", error)
}

/**
 * Installs Mihon extensions inside StreamCenter (no Android installation): the APK is downloaded,
 * checked (catalog signature, extension lib version) and its classes are loaded on demand.
 */
internal object MihonExtensions {
    /** Extension lib versions this StreamCenter can run (the API copied from Mihon). */
    val SUPPORTED_LIB_VERSIONS = listOf(1.6)

    private const val EXTENSION_FEATURE = "tachiyomi.extension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
    private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private val loaded = mutableMapOf<String, List<MihonLoadedSource>>()
    private val failures = mutableMapOf<String, String>()

    private val context: Context
        get() = StreamCenterPlugin.activeContext ?: error("StreamCenter non è ancora pronto")

    private fun directory(): File = File(context.filesDir, "streamcenter_mihon").apply { mkdirs() }

    private fun apkFile(pkg: String) = File(directory(), "$pkg.apk")

    /** The copy of the extension that is actually loaded: see [MihonDexRelocation]. */
    private fun codeFile(pkg: String) = File(directory(), "$pkg.r1.jar")

    private fun deleteCode(pkg: String) {
        codeFile(pkg).apply { setWritable(true); delete() }
    }

    private fun preparedCode(pkg: String): File {
        val code = codeFile(pkg)
        if (code.exists()) return code
        val staged = File(directory(), "$pkg.r1.jar.part")
        staged.delete()
        try {
            MihonDexRelocation.relocate(apkFile(pkg), staged)
            check(staged.renameTo(code)) { "Impossibile preparare l'estensione" }
        } finally {
            staged.delete()
        }
        // Android 14+ only loads code from read-only files.
        code.setReadOnly()
        return code
    }

    fun isInstalled(pkg: String): Boolean = MihonSettings.installed().any { it.pkg == pkg } && apkFile(pkg).exists()

    /** Extensions listed by a restored or synced configuration do not count until their file is here. */
    fun hasInstalled(): Boolean = MihonSettings.installed().any { apkFile(it.pkg).exists() }

    fun loadError(pkg: String): String? = synchronized(loaded) { failures[pkg] }

    suspend fun install(entry: MihonCatalogEntry, repo: MihonRepo): MihonInstalledExtension {
        check(entry.isSupported) {
            "Estensione per un'altra versione di Mihon (lib ${entry.libVersion ?: "?"}): StreamCenter supporta la ${SUPPORTED_LIB_VERSIONS.joinToString()}"
        }
        StreamCenterVpnGuard.requireInternetAccess()
        val response = app.get(entry.apkUrl, timeout = 180L)
        check(response.isSuccessful) { "Download non riuscito (HTTP ${response.code})" }
        val bytes = response.body.bytes()
        check(bytes.isNotEmpty()) { "Il file scaricato è vuoto" }

        val staged = File(directory(), "${entry.pkg}.apk.part")
        staged.delete()
        staged.writeBytes(bytes)
        try {
            val info = packageInfo(staged) ?: error("Il file scaricato non è un'estensione valida")
            check(info.packageName == entry.pkg) { "Il pacchetto scaricato non corrisponde al catalogo" }
            check(info.reqFeatures.orEmpty().any { it.name == EXTENSION_FEATURE }) { "Il file non è un'estensione Mihon" }
            val lib = info.applicationInfo?.metaData?.getFloat(METADATA_EXTENSION_LIB)
                ?.takeUnless { it == 0f }?.toString()?.toDouble()
            check(lib != null && lib in SUPPORTED_LIB_VERSIONS) { "Versione dell'estensione non supportata (lib ${lib ?: "?"})" }
            val signatures = signatures(info)
            check(signatures.isNotEmpty()) { "L'estensione non è firmata" }
            val key = repo.signingKey
            check(key == null || key.lowercase() in signatures) { "La firma dell'estensione non corrisponde a quella del catalogo" }

            val target = apkFile(entry.pkg)
            target.setWritable(true)
            target.delete()
            check(staged.renameTo(target)) { "Impossibile salvare l'estensione" }
            target.setReadOnly()
            deleteCode(entry.pkg)
        } finally {
            staged.delete()
        }
        synchronized(loaded) {
            loaded.remove(entry.pkg)
            failures.remove(entry.pkg)
        }
        val installed = MihonInstalledExtension(
            pkg = entry.pkg,
            name = entry.name,
            versionCode = entry.versionCode,
            versionName = entry.versionName,
            repoUrl = entry.repoUrl,
            iconUrl = entry.iconUrl,
            contentWarning = entry.contentWarning,
            languages = entry.languages,
        )
        MihonSettings.saveInstalled(installed)
        StreamCenterPlugin.refreshMihonProvider()
        return installed
    }

    fun uninstall(pkg: String) {
        synchronized(loaded) {
            loaded.remove(pkg)
            failures.remove(pkg)
        }
        apkFile(pkg).apply { setWritable(true); delete() }
        deleteCode(pkg)
        MihonSections.removeExtension(pkg)
        MihonSettings.removeInstalled(pkg)
        StreamCenterPlugin.refreshMihonProvider()
    }

    /** The enabled extensions, hiding +18 ones unless allowed. */
    fun usable(): List<MihonInstalledExtension> = MihonSettings.installed()
        .filter { MihonSettings.isEnabled(it.pkg) }
        .filter { MihonSettings.allowAdult() || it.contentWarning != MihonSettings.CONTENT_NSFW }

    fun isUsable(pkg: String): Boolean = usable().any { it.pkg == pkg } && apkFile(pkg).exists()

    /** Sources of the enabled extensions. Extensions load on first use. */
    fun enabledSources(): List<MihonLoadedSource> = usable().flatMap { sourcesOf(it) }

    /** A source of a known extension, without loading the other ones. */
    fun findSource(id: Long, pkg: String): MihonLoadedSource? =
        usable().firstOrNull { it.pkg == pkg }?.let(::sourcesOf)?.firstOrNull { it.id == id }

    fun findSource(id: Long): MihonLoadedSource? = enabledSources().firstOrNull { it.id == id }

    fun sourcesOf(extension: MihonInstalledExtension): List<MihonLoadedSource> {
        synchronized(loaded) { loaded[extension.pkg]?.let { return it } }
        val result = runCatching { load(extension) }
        synchronized(loaded) {
            result.onSuccess { loaded[extension.pkg] = it; failures.remove(extension.pkg) }
                .onFailure { failures[extension.pkg] = rootMessage(it) }
        }
        result.onSuccess { sources ->
            StreamCenterLogger.logMenu(
                action = "Estensione Mihon caricata",
                metadata = mapOf("estensione" to extension.name, "fonti" to sources.joinToString { it.label }),
            )
        }.onFailure { error ->
            StreamCenterLogger.logMenuError(
                action = "Estensione Mihon non avviata",
                throwable = error,
                metadata = mapOf("estensione" to extension.name, "pacchetto" to extension.pkg),
            )
        }
        return result.getOrDefault(emptyList())
    }

    private fun load(extension: MihonInstalledExtension): List<MihonLoadedSource> {
        MihonRuntime.init(context)
        val file = apkFile(extension.pkg)
        check(file.exists()) { "File dell'estensione mancante: reinstallala" }
        val info = packageInfo(file) ?: error("Estensione danneggiata: reinstallala")
        val classes = info.applicationInfo?.metaData?.getString(METADATA_SOURCE_CLASS)
        check(!classes.isNullOrBlank()) { "L'estensione non dichiara le sue fonti" }
        val code = preparedCode(extension.pkg).absolutePath
        val parent = MihonRuntime::class.java.classLoader
        val classLoader = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            DelegateLastClassLoader(code, null, parent)
        } else {
            @Suppress("DEPRECATION")
            DexClassLoader(code, context.codeCacheDir.absolutePath, null, parent)
        }
        return classes.split(";")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith(".")) info.packageName + it else it }
            .flatMap { className ->
                when (val instance = Class.forName(className, false, classLoader).getDeclaredConstructor().newInstance()) {
                    is Source -> listOf(instance)
                    is SourceFactory -> instance.createSources()
                    else -> error("Tipo di fonte sconosciuto: ${instance.javaClass.name}")
                }
            }
            .map { MihonLoadedSource(extension.pkg, extension.name, it) }
    }

    private fun packageInfo(file: File): PackageInfo? {
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, PACKAGE_FLAGS) ?: return null
        // On recent Android the ApplicationInfo of an archive has no paths.
        info.applicationInfo?.let { app ->
            if (app.sourceDir == null) app.sourceDir = file.absolutePath
            if (app.publicSourceDir == null) app.publicSourceDir = file.absolutePath
        }
        return info
    }

    private fun signatures(info: PackageInfo): List<String> {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptyList()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptyList()
        return raw.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }

    private fun rootMessage(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return listOfNotNull(root::class.simpleName, root.message).joinToString(": ")
    }
}
