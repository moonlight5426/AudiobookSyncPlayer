import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.HexFormat
import org.gradle.work.DisableCachingByDefault
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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

android {
    namespace = "com.listensync.audiobook"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.listensync.audiobook"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.0.0"
    }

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
    implementation(libs.jsoup)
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
