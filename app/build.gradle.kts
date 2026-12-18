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

// CI passes the keystore as base64. Absent locally, release builds use the debug key.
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

private fun envInt(name: String, default: Int): Int {
    val raw = envText(name)
    if (raw.isEmpty()) return default
    val value = raw.toIntOrNull() ?: error("$name must be an integer")
    if (value < 1 || value > 2_100_000_000) error("$name must be from 1 to 2100000000")
    return value
}

android {
    namespace = "dev.skyfall"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.skyfall"
        minSdk = 30
        targetSdk = 35
        versionCode = envInt("SKYFALL_VERSION_CODE", 1)
        versionName = envText("SKYFALL_VERSION_NAME").ifEmpty { "0.1.0" }
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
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
            signingConfig = if (releaseSigning != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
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
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")

    testImplementation("junit:junit:4.13.2")
}
