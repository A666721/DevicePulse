import java.util.Properties

plugins {
    id("com.android.application")
}

// Release credentials are intentionally kept out of source control.
// Configure either keystore.properties (ignored by Git) or the matching environment variables.
val releaseSigningProperties = Properties().apply {
    val localFile = rootProject.file("keystore.properties")
    if (localFile.isFile) localFile.inputStream().use { load(it) }
}
fun signingValue(propertyName: String, environmentName: String): String? =
    System.getenv(environmentName)?.takeIf { it.isNotBlank() }
        ?: releaseSigningProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("storeFile", "DEVICEPULSE_STORE_FILE")
val releaseStorePassword = signingValue("storePassword", "DEVICEPULSE_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "DEVICEPULSE_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "DEVICEPULSE_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword
).all { !it.isNullOrBlank() } &&
    rootProject.file(releaseStoreFile ?: "").isFile

// Validate against the resolved task graph, not just command-line task names: aggregate
// tasks such as :app:build may schedule release packaging indirectly.
gradle.taskGraph.whenReady {
    val graph = this
    val releaseOutputRequested = graph.allTasks.any { task ->
        task.path in setOf(":app:assembleRelease", ":app:bundleRelease", ":app:packageRelease")
    }
    if (releaseOutputRequested && !hasReleaseSigning) {
        throw GradleException("Release signing is required: configure all four keystore.properties values (storeFile, storePassword, keyAlias, keyPassword) and ensure the keystore file exists.")
    }
}

android {
    namespace = "com.devpulse.monitor"

    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.devpulse.monitor"
        minSdk = 26
        targetSdk = 37
        versionCode = 31
        versionName = "1.0.28"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword!!
                keyAlias = releaseKeyAlias!!
                keyPassword = releaseKeyPassword!!
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        aidl = true
        buildConfig = false
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    // Shizuku：可选增强读取（无 Shizuku 时自动降级，不影响基础功能）
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    testImplementation("junit:junit:4.13.2")
}
