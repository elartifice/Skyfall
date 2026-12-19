import java.io.File
import java.util.Base64
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

private data class ReleaseSigning(
    val file: File,
    val storePassword: String,
    val keyPassword: String,
)

private fun envText(name: String): String = System.getenv(name)?.trim().orEmpty()

// CI passes the keystore as base64. Release builds never fall back to the debug key.
private val releaseSigning: ReleaseSigning? = run {
    val encoded = envText("SKYFALL_KEYSTORE_BASE64")
    val storePassword = envText("SKYFALL_KEYSTORE_PASSWORD")
    val keyPassword = envText("SKYFALL_KEY_PASSWORD")
    val present = listOf(encoded, storePassword, keyPassword).map { it.isNotEmpty() }
    when {
        present.none { it } -> null
        present.any { !it } -> error(
            "Release signing needs SKYFALL_KEYSTORE_BASE64, SKYFALL_KEYSTORE_PASSWORD, and SKYFALL_KEY_PASSWORD together.",
        )
        else -> {
            val file = File(System.getProperty("java.io.tmpdir"), "skyfall-release.jks")
            try {
                file.writeBytes(Base64.getDecoder().decode(encoded.replace(Regex("\\s"), "")))
            } catch (_: IllegalArgumentException) {
                error("SKYFALL_KEYSTORE_BASE64 is not valid base64.")
            }
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            ReleaseSigning(file, storePassword, keyPassword)
        }
    }
}

private fun gitRevCount(rev: String): Int? {
    val process = ProcessBuilder("git", "rev-list", "--count", rev)
        .directory(rootProject.projectDir)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val text = process.inputStream.bufferedReader().readText().trim()
    if (process.waitFor() != 0) return null
    return text.toIntOrNull()
}

// CI passes SKYFALL_VERSION_CODE from `git rev-list --count HEAD` on the built
// commit (full history). Branches also ship updates directly. Never give a local
// build a lower code than the same commit gets in CI, even when main is behind.
private fun skyfallVersionCode(): Int {
    val fromEnv = envText("SKYFALL_VERSION_CODE")
    val code = if (fromEnv.isNotEmpty()) {
        fromEnv.toIntOrNull() ?: error("SKYFALL_VERSION_CODE must be an integer")
    } else {
        val head = gitRevCount("HEAD") ?: error("git rev-list --count HEAD failed")
        val main = gitRevCount("origin/main")
        if (main != null && head != main) maxOf(head, main + 1) else head
    }
    if (code <= 1 || code > 2_100_000_000) error("versionCode $code must be greater than 1")
    return code
}

android {
    namespace = "dev.skyfall"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "dev.skyfall"
        minSdk = 30
        targetSdk = 35
        versionCode = skyfallVersionCode()
        versionName = envText("SKYFALL_VERSION_NAME").ifEmpty { "0.1.${skyfallVersionCode()}" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DLLAMA_SRC=${rootProject.projectDir}/third_party/llama.cpp",
                    "-DANDROID_STL=c++_shared",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = releaseSigning.file
                storePassword = releaseSigning.storePassword
                keyAlias = "skyfall"
                keyPassword = releaseSigning.keyPassword
                storeType = "JKS"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (releaseSigning != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            if (providers.gradleProperty("uiShots").orNull != "true") {
                it.filter.excludeTestsMatching("dev.skyfall.ui.UiShots")
            }
        }
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-java-parameters")
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.code.gson:gson:2.14.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.14.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation("androidx.compose.ui:ui-tooling-preview")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

val llamaHeader = rootProject.layout.projectDirectory.file("third_party/llama.cpp/include/llama.h")
tasks.register<Exec>("fetchLlama") {
    onlyIf { !llamaHeader.asFile.exists() }
    commandLine(
        "git", "clone", "--depth", "1", "--branch", "b13465",
        "https://github.com/ggml-org/llama.cpp.git",
        rootProject.layout.projectDirectory.dir("third_party/llama.cpp").asFile.absolutePath,
    )
}
tasks.named("preBuild").configure { dependsOn("fetchLlama") }

tasks.matching { it.name == "assembleRelease" || it.name == "packageRelease" }.configureEach {
    doFirst {
        if (releaseSigning == null) {
            error("Release builds are signed with the skyfall release key (CN=Skyfall Release). Debug keys are not used.")
        }
    }
}
