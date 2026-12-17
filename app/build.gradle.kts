import java.net.URI
import java.net.HttpURLConnection
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

buildscript {
    dependencies { classpath(libs.commons.compress) }
}

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

@DisableCachingByDefault(because = "The verified AAR is kept in app/libs between builds")
abstract class DownloadSherpaOnnxAar : DefaultTask() {
    @get:Input abstract val downloadUrl: Property<String>
    @get:Input abstract val expectedSha256: Property<String>
    @get:Input abstract val offline: Property<Boolean>
    @get:OutputFile abstract val aarFile: RegularFileProperty

    @TaskAction
    fun download() {
        val destination = aarFile.get().asFile.toPath()
        val expected = expectedSha256.get()
        val manualInstructions = "Place the matching AAR at $destination (SHA-256: $expected), " +
            "or set SHERPA_ONNX_AAR_URL / -PsherpaOnnxAarUrl to a reachable mirror."

        try {
            if (Files.isRegularFile(destination) && sha256(destination) == expected) return
            if (offline.get()) throw GradleException("The AAR is missing or invalid in offline mode.")

            Files.createDirectories(destination.parent)
            val temporary = Files.createTempFile(destination.parent, ".sherpa-onnx-", ".tmp")
            try {
                logger.lifecycle("Downloading and verifying ${destination.fileName}")
                val connection = URI(downloadUrl.get()).toURL().openConnection().apply {
                    connectTimeout = 30_000
                    readTimeout = 60_000
                }
                connection.getInputStream().use { Files.copy(it, temporary, REPLACE_EXISTING) }
                val actual = sha256(temporary)
                if (actual != expected) throw GradleException("SHA-256 mismatch: got $actual.")
                Files.move(temporary, destination, ATOMIC_MOVE, REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temporary)
            }
        } catch (exception: Exception) {
            throw GradleException("Could not prepare ${destination.fileName}: ${exception.message}\n$manualInstructions", exception)
        }
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { stream ->
            val buffer = ByteArray(64 * 1024)
            var count = stream.read(buffer)
            while (count != -1) {
                digest.update(buffer, 0, count)
                count = stream.read(buffer)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}

val sherpaOnnxVersion = "2.0.3"
val sherpaOnnxAarName = "sherpa-onnx-$sherpaOnnxVersion.aar"
val sherpaOnnxAarFile = layout.projectDirectory.file("libs/$sherpaOnnxAarName")
val sherpaOnnxOfficialUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$sherpaOnnxVersion/$sherpaOnnxAarName"
val sherpaOnnxSha256 = "4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50"
val downloadSherpaOnnxAar by tasks.registering(DownloadSherpaOnnxAar::class) {
    group = "build setup"
    description = "Downloads and verifies the pinned sherpa-onnx Android AAR."
    downloadUrl.set(
        providers.gradleProperty("sherpaOnnxAarUrl")
            .orElse(providers.environmentVariable("SHERPA_ONNX_AAR_URL"))
            .orElse(sherpaOnnxOfficialUrl),
    )
    expectedSha256.set(sherpaOnnxSha256)
    offline.set(gradle.startParameter.isOffline)
    aarFile.set(sherpaOnnxAarFile)
}

@DisableCachingByDefault(because = "The verified model archive is cached locally")
abstract class PrepareBundledSenseVoiceModel : DefaultTask() {
    @get:Optional @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val localArchive: RegularFileProperty
    @get:Input abstract val mirror: Property<String>
    @get:Input abstract val offline: Property<Boolean>
    @get:LocalState abstract val cache: RegularFileProperty
    @get:OutputDirectory abstract val assets: DirectoryProperty

    private data class Artifact(val bytes: Long, val sha256: String)

    private val official = Artifact(163002883L, "7d1efa2138a65b0b488df37f8b89e3d91a60676e416f515b952358d83dfd347e")
    private val direct = mapOf(
        "tokens.txt" to Artifact(315894L, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
        "model.int8.onnx" to Artifact(239233841L, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
    )

    private fun verified(file: File, expected: Artifact): Boolean {
        if (!file.isFile || file.length() != expected.bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return HexFormat.of().formatHex(digest.digest()) == expected.sha256
    }

    // JDK 17 HttpURLConnection does not automatically follow HF-Mirror's HTTP 308.
    private fun openModel(url: String): HttpURLConnection {
        var current = URI(url)
        repeat(8) {
            val connection = current.toURL().openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 60_000
            val code = connection.responseCode
            if (code in 200..299) return connection
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            check(code in listOf(301, 302, 303, 307, 308) && location != null) { "Model download HTTP $code" }
            val next = current.resolve(location)
            check(next.scheme == "https" || current.scheme == "http" && next.scheme == "http")
            current = next
        }
        throw GradleException("Too many model redirects")
    }

    private fun obtain(file: File, expected: Artifact, url: String) {
        if (verified(file, expected)) return
        check(!offline.get()) { "Provide -PsenseVoiceModelFile or a verified model cache for offline builds" }
        file.parentFile.mkdirs()
        val temp = File.createTempFile("sensevoice", ".tmp", file.parentFile)
        try {
            openModel(url).inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= expected.bytes) { "Oversized ${file.name}" }
                        output.write(buffer, 0, n)
                    }
                }
            }
            check(verified(temp, expected)) { "Invalid ${file.name} (size or SHA-256)" }
            Files.move(temp.toPath(), file.toPath(), REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    @TaskAction fun prepare() {
        val dir = assets.dir("bundled_asr_model").get().asFile
        val local = localArchive.orNull?.asFile
        val input = local ?: cache.get().asFile
        if (!verified(input, official)) {
            check(local == null) { "Invalid local SenseVoice archive (size or SHA-256)" }
            if (mirror.get().isBlank()) {
                val base = "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main"
                val files = input.parentFile.resolve("hf-mirror")
                val ready = try {
                    direct.forEach { (name, expected) -> obtain(files.resolve(name), expected, "$base/$name") }
                    true
                } catch (failure: Exception) {
                    if (offline.get()) throw failure
                    logger.warn("HF-Mirror failed (${failure.javaClass.simpleName}), trying GitHub Releases")
                    false
                }
                if (ready) {
                    logger.lifecycle("Using verified HF-Mirror SenseVoice files")
                    dir.mkdirs()
                    direct.keys.forEach { files.resolve(it).copyTo(dir.resolve(it), overwrite = true) }
                    return
                }
            }
            val url = mirror.get().ifBlank {
                "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${input.name}"
            }
            obtain(input, official, url)
        }
        dir.mkdirs()
        val required = mutableSetOf("tokens.txt", "model.int8.onnx")
        TarArchiveInputStream(BZip2CompressorInputStream(input.inputStream().buffered())).use { tar ->
            while (true) {
                // Gradle ships an older Commons Compress with a different getNextEntry return type.
                @Suppress("DEPRECATION")
                val entry = tar.nextTarEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (required.remove(name)) {
                    check(entry.isFile && !entry.isLink && !entry.isSymbolicLink)
                    check(dir.resolve(name).outputStream().use { tar.copyTo(it) } == entry.size)
                }
            }
        }
        check(required.isEmpty()) { "Missing SenseVoice files: $required" }
    }
}

val localModel = providers.gradleProperty("senseVoiceModelFile")
    .orElse(providers.environmentVariable("SENSE_VOICE_MODEL_FILE"))
val prepareModel = tasks.register<PrepareBundledSenseVoiceModel>("prepareBundledSenseVoiceModel") {
    localArchive.fileProvider(localModel.map { rootProject.file(it) })
    mirror.set(providers.gradleProperty("senseVoiceModelUrl").orElse(providers.environmentVariable("SENSE_VOICE_MODEL_URL")).orElse(""))
    cache.set(layout.projectDirectory.file("model-cache/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2"))
    offline.set(gradle.startParameter.isOffline)
}
androidComponents.onVariants(androidComponents.selector().withFlavor("model" to "bundled")) { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(prepareModel, PrepareBundledSenseVoiceModel::assets)
}

android {
    namespace = "com.listensync.audiobook"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.listensync.audiobook"
        minSdk = 26
        targetSdk = 35
        versionCode = 6
        versionName = "1.1.0"
    }

    flavorDimensions += "model"
    productFlavors {
        create("standard") {
            dimension = "model"
            isDefault = true
            buildConfigField("boolean", "HAS_BUNDLED_OFFLINE_MODEL", "false")
        }
        create("bundled") {
            dimension = "model"
            buildConfigField("boolean", "HAS_BUNDLED_OFFLINE_MODEL", "true")
        }
    }
    androidResources { noCompress += "onnx" }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["test"].resources.srcDir("schemas")

    packaging {
        jniLibs {
            // Keep the four-ABI APK compact. The Kotlin API uses JNI and ONNX Runtime.
            useLegacyPackaging = true
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
    }
}

kotlin {
    compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(files(sherpaOnnxAarFile) { builtBy(downloadSherpaOnnxAar) })
    implementation(libs.okhttp)
    implementation(libs.serialization.json)
    implementation(libs.commons.compress)
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.datastore)
    implementation(libs.coroutines.guava)
    ksp(libs.androidx.room.compiler)
    testImplementation(libs.junit)
    testImplementation(libs.kxml)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.sqlite.jdbc)
}
