import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.text.SimpleDateFormat

import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.Adler32

apply(plugin = "org.jetbrains.kotlin.plugin.serialization")

fun escapeBuildConfigString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

fun resolveBuildCommitSha(): String {
    val githubSha = providers.environmentVariable("GITHUB_SHA").orNull?.trim()
    if (!githubSha.isNullOrEmpty()) return githubSha

    return runCatching {
        val process = ProcessBuilder("git", "rev-parse", "HEAD")
            .directory(projectDir)
            .redirectErrorStream(true)
            .start()
        process.inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrDefault("unknown")
}

fun resolveBuildCompletedAtRome(): String {
    val envValue = providers.environmentVariable("BUILD_COMPLETED_AT_ROME").orNull?.trim()
    if (!envValue.isNullOrEmpty()) return envValue

    return SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).apply {
        timeZone = TimeZone.getTimeZone("Europe/Rome")
    }.format(Date())
}

val buildCommitSha = resolveBuildCommitSha()
val buildCompletedAtRome = resolveBuildCompletedAtRome()

val mihonMinSdk = 24

version = 17
val pluginVersion = version.toString()

cloudstream {
    description = "Film, Serie TV, Anime e TV in un unico posto."
    authors = listOf("Italiani")

    status = 1

    tvTypes = listOf(
        "TvSeries", 
        "Movie", 
        "AsianDrama", 
        "Anime", 
        "Torrent",
        "Live",
        "Others",
        "CustomMedia"
    )

    requiresResources = true
    language = "it"

    iconUrl = "https://raw.githubusercontent.com/doGior/doGiorsHadEnough/master/StreamCenter/icon.png"
}

android {
    buildFeatures {
        buildConfig = true
    }

    defaultConfig {
        // Mihon extensions need interfaces with default methods, which exist from Android 7.
        minSdk = mihonMinSdk
        buildConfigField("String", "PLUGIN_VERSION", escapeBuildConfigString(pluginVersion))
        buildConfigField("String", "BUILD_COMMIT_SHA", escapeBuildConfigString(buildCommitSha))
        buildConfigField(
            "String",
            "BUILD_COMPLETED_AT_ROME",
            escapeBuildConfigString(buildCompletedAtRome)
        )
    }
}

// Libraries that Mihon extensions expect from the app. The CloudStream app does not have them, so they
// are added to the plugin's own dex (see compileDex below). Only the JVM artifacts, without kotlin-stdlib,
// coroutines, okhttp/okio and jsoup, which the app already provides.
val mihonRuntime: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

dependencies {
    mihonRuntime("io.reactivex:rxjava:1.3.8")
    mihonRuntime("uy.kohesive.injekt:injekt-core:1.16.1")
    mihonRuntime("uy.kohesive.injekt:injekt-api:1.16.1")
    mihonRuntime("org.jetbrains.kotlinx:kotlinx-serialization-core-jvm:1.11.0")
    mihonRuntime("org.jetbrains.kotlinx:kotlinx-serialization-json-jvm:1.11.0")
    mihonRuntime("org.jetbrains.kotlinx:kotlinx-serialization-json-okio-jvm:1.11.0")
    mihonRuntime("org.jetbrains.kotlinx:kotlinx-serialization-protobuf-jvm:1.11.0")
    // Brotli decoding used by many extensions (Mihon ships it; CloudStream has okhttp 5.3.2 but not this module).
    mihonRuntime("com.squareup.okhttp3:okhttp-brotli:5.3.2")
    mihonRuntime("org.brotli:dec:0.1.2")

    compileOnly("io.reactivex:rxjava:1.3.8")
    compileOnly("uy.kohesive.injekt:injekt-core:1.16.1")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-json-okio:1.11.0")
    compileOnly("org.jetbrains.kotlinx:kotlinx-serialization-protobuf:1.11.0")
    compileOnly("androidx.preference:preference-ktx:1.2.1")
    // CompressionInterceptor (okhttp 5), needed to compile the okhttp3.zstd.Zstd stand-in; the app ships okhttp 5.3.2.
    compileOnly("com.squareup.okhttp3:okhttp:5.3.2")
    compileOnly("io.coil-kt.coil3:coil:3.3.0")
    compileOnly("androidx.media3:media3-exoplayer:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("com.google.android.material:material:1.12.0")
}

tasks.withType<Zip>().matching { it.name == "make" }.configureEach {
    from("logos") {
        include("*.png")
        into("logos")
    }
}

// The Mihon API copied in eu.kanade.tachiyomi uses context parameters, like Mihon.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    compilerOptions { freeCompilerArgs.add("-Xcontext-parameters") }
}

// CloudStream's compileDex only converts the plugin's own classes, and it can read class folders but
// not jars: unpack the Mihon libraries into a folder and add that folder to it.
val unpackMihonRuntime = tasks.register<Sync>("unpackMihonRuntime") {
    from(provider { mihonRuntime.map { zipTree(it) } })
    include("**/*.class")
    exclude("META-INF/**", "module-info.class")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    into(layout.buildDirectory.dir("mihonRuntimeClasses"))
}

// CloudStream has its own kotlinx.serialization, without the default methods the extensions rely on, and its
// classes always win over the plugin's. The plugin's copy gets another name of the same length and in the same
// alphabetical position, so the dex can be changed in place. MihonDexRelocation does the same to the
// extensions when they are loaded: keep them in step.
fun relocateMihonSerialization(dexFile: File) {
    val dex = dexFile.readBytes()
    val version = String(dex, 4, 3, Charsets.US_ASCII).toInt()
    check(version >= 37) { "classes.dex è compilato per Android 6 o precedenti: le estensioni Mihon non funzionerebbero" }
    val from = "kotlinx/serialization/".toByteArray()
    val to = "kotlinx/serializatioo/".toByteArray()
    val header = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
    val count = header.getInt(0x38)
    val table = header.getInt(0x3C)
    var changed = 0
    for (index in 0 until count) {
        var position = header.getInt(table + index * 4)
        while (dex[position].toInt() and 0x80 != 0) position++
        position++
        while (dex[position] != 0.toByte()) {
            if (from.indices.all { dex[position + it] == from[it] }) {
                to.copyInto(dex, position)
                position += to.size
                changed++
            } else {
                position++
            }
        }
    }
    if (changed == 0) return
    MessageDigest.getInstance("SHA-1").apply { update(dex, 32, dex.size - 32) }.digest().copyInto(dex, 12)
    header.putInt(8, Adler32().apply { update(dex, 12, dex.size - 12) }.value.toInt())
    dexFile.writeBytes(dex)
}

afterEvaluate {
    val compileDex = tasks.findByName("compileDex")
        ?: error("Task compileDex non trovato: impossibile includere le librerie per Mihon")
    fun taskProperty(getter: String): Any? = compileDex.javaClass.getMethod(getter).invoke(compileDex)
    (taskProperty("getInput") as ConfigurableFileCollection).from(unpackMihonRuntime)
    val dexFile = taskProperty("getOutputFile") as RegularFileProperty
    compileDex.doLast { relocateMihonSerialization(dexFile.get().asFile) }
}
