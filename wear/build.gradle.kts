import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Wear OS companion for OpenCfMoto. It MUST keep the phone app's applicationId and signing key:
// the Wearable Data Layer only delivers messages between apps that share both.
// versionCode of the phone app, read from its build file (the phone's value is not touched).
val phoneVersionCode: Int = Regex("\\bversionCode\\s*=\\s*(\\d+)")
    .find(rootProject.file("app/build.gradle.kts").readText())?.groupValues?.get(1)?.toInt()
    ?: error("versionCode not found in app/build.gradle.kts")

val playBuild = ((project.findProperty("playBuild") as String?)?.toInt() ?: 1).also { require(it in 1..499) { "playBuild 1..499" } }
// Same upload key as the phone app (see app/build.gradle.kts).
val playKey = file((project.findProperty("playKeyFile") as String?) ?: "${System.getProperty("user.home")}/RideScreen-firma/play-upload.properties").takeIf { it.isFile }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    namespace = "dev.zanderp.opencfmoto.wear"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "dev.zanderp.opencfmoto"
        minSdk = 30          // Wear OS 3 (Galaxy Watch 4 and newer)
        targetSdk = 36
        // Same number as the phone app (single source: app/build.gradle.kts), so the pair always matches.
        versionCode = phoneVersionCode
        versionName = ((project.findProperty("appVersion") as String?) ?: "1") +
            ((project.findProperty("versionSuffix") as String?) ?: "-dev")
    }

    // Same channels as :app — the watch app must carry the phone app's applicationId.
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            isDefault = true
        }
        create("play") {
            dimension = "store"
            applicationId = "io.github.mgb1982.ridescreen"
            // Same listing as the phone bundle, so Play wants a different number: the phone's + 500.
            versionCode = phoneVersionCode * 1000 + 500 + playBuild
        }
    }

    signingConfigs {
        create("debugRelease") {
            storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        if (playKey != null) create("playUpload") {
            storeFile = file(playKey.getProperty("storeFile"))
            storePassword = playKey.getProperty("storePassword")
            keyAlias = playKey.getProperty("keyAlias")
            keyPassword = playKey.getProperty("storePassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debugRelease")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

androidComponents {
    onVariants(selector().withFlavor("store" to "play").withBuildType("release")) { v ->
        android.signingConfigs.findByName("playUpload")?.let { v.signingConfig?.setConfig(it) }
    }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303") // real org.json for JVM unit tests, as in :app
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.wear.compose.material3)
    implementation(libs.androidx.wear.compose.foundation)
    implementation(libs.androidx.wear)
    implementation(libs.androidx.wear.ongoing)
    implementation(libs.play.services.wearable)
    // Tile + watch-face complication (RideScreen AA v1.2).
    implementation(libs.androidx.wear.tiles)
    implementation(libs.androidx.wear.protolayout)
    implementation(libs.androidx.wear.complications)
    implementation(libs.androidx.concurrent.futures)
}
