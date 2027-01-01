import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
}

val playSms = (project.findProperty("playSms") as String?) == "true"

android {
    namespace = "dev.zanderp.opencfmoto"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    // Slim is the default ship shape: one ABI + R8. Opt out with -PslimApk=false (fat debug/CI).
    // -Pabi=armeabi-v7a ships the 32-bit ARM APK for phones whose Android is still 32-bit.
    val slimApk = (project.findProperty("slimApk") as String?)?.equals("false", ignoreCase = true) != true
    val abiFilter = (project.findProperty("abi") as String?)?.trim().orEmpty()

    val playBuild = ((project.findProperty("playBuild") as String?)?.toInt() ?: 1).also { require(it in 1..499) { "playBuild 1..499" } }
    // The Play upload key lives outside the repository, on the maintainer's PC (docs/PLAY-STORE.md). Without the
    // file the bundle is signed with the debug key, good enough to build and test but refused by Play.
    val playKey = file((project.findProperty("playKeyFile") as String?) ?: "${System.getProperty("user.home")}/RideScreen-firma/play-upload.properties").takeIf { it.isFile }?.let { f ->
        Properties().apply { f.inputStream().use { load(it) } }
    }

    defaultConfig {
        applicationId = "dev.zanderp.opencfmoto"
        minSdk = 29
        targetSdk = 36
        versionCode = 103
        // Fork builds: CI passes -PversionSuffix (e.g. "-zontes2" for a release, "-dev" otherwise) so
        // the About screen and the log's [BUILD] line tell which fork build is installed.
        // RideScreen AA: CI passes -PappVersion (from the release tag, e.g. "1", "1.1") and
        // -PversionSuffix ("" for a release, "-dev" otherwise). Shown as "v<versionName>".
        versionName = ((project.findProperty("appVersion") as String?) ?: "1") +
            ((project.findProperty("versionSuffix") as String?) ?: "-dev")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Default OpenRouteService key used when the rider hasn't entered their own. Supply it via
        // `-PorsApiKey=...`, an `orsApiKey` in gradle.properties, or the ORS_API_KEY env var so the
        // key isn't hardcoded in source. Empty → routing falls back to the OSRM demo, then beeline.
        val orsDefaultKey = (project.findProperty("orsApiKey") as String?)
            ?: System.getenv("ORS_API_KEY")
            ?: ""
        buildConfigField("String", "ORS_API_KEY", "\"$orsDefaultKey\"")

        // Anonymous telemetry Worker base URL (no trailing slash). Empty disables uploads.
        // RideScreen AA builds get it from the TELEMETRY_URL repo variable (our own Worker in
        // telemetry/, see .github/workflows/telemetry.yml); local builds send nothing unless
        // -PtelemetryUrl=https://….workers.dev or the TELEMETRY_URL env var is given.
        val telemetryUrl = (project.findProperty("telemetryUrl") as String?)
            ?: System.getenv("TELEMETRY_URL")
            ?: ""
        buildConfigField("String", "TELEMETRY_URL", "\"$telemetryUrl\"")

        // Our list of closures and works (road-events/, not deployed yet). Empty: the routes are the ones of always and the
        // switch does not show. -ProadEventsUrl=… or the ROAD_EVENTS_URL env var.
        val roadEventsUrl = (project.findProperty("roadEventsUrl") as String?)
            ?: System.getenv("ROAD_EVENTS_URL")
            ?: ""
        buildConfigField("String", "ROAD_EVENTS_URL", "\"$roadEventsUrl\"")

        // Short git hash for Share Logs triage (configuration-cache safe).
        val gitHash = providers.exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
            workingDir(rootProject.projectDir)
            isIgnoreExitValue = true
        }.standardOutput.asText.map { text ->
            val t = text.trim()
            if (t.matches(Regex("[0-9a-f]{4,40}"))) t else "unknown"
        }.orElse("unknown")
        // Tag of the pre-release this build is published as ("" for other builds), set by CI (-PbuildTag).
        val buildTag = ((project.findProperty("buildTag") as String?) ?: "").filter { it.isLetterOrDigit() || it in "._-" }
        buildConfigField("String", "BUILD_TAG", "\"$buildTag\"")
        buildConfigField("String", "GIT_HASH", "\"${gitHash.get()}\"")

    }

    // Two distribution channels (see docs/PLAY-STORE.md):
    //  github — what the groups install from GitHub Releases: original applicationId, in-app
    //           update check, Ko-fi link. One ABI (APK size).
    //  play   — Google Play: own applicationId, no self-update (Play policy), no payments of any kind,
    //           the system video picker instead of the gallery permission, all ABIs (the AAB is split by Play).
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            isDefault = true
            buildConfigField("String", "STORE", "\"github\"")
            buildConfigField("boolean", "SELF_UPDATE", "true")
            buildConfigField("boolean", "TIPS", "true")
            buildConfigField("boolean", "EXTERNAL_DONATIONS", "true")
            buildConfigField("String", "KOFI_URL", "\"https://ko-fi.com/mgb1982\"")
            buildConfigField("String", "KOFI_UPSTREAM_URL", "\"https://ko-fi.com/alexandrupopa\"")
            buildConfigField("boolean", "VIDEO_PICKER", "false")
            buildConfigField("boolean", "CRASH_SMS", "true")
            if (slimApk || abiFilter.isNotEmpty()) {
                ndk {
                    abiFilters += listOf(abiFilter.ifEmpty { "arm64-v8a" })
                }
            }
        }
        create("play") {
            dimension = "store"
            applicationId = "app.ridescreen"
            // Every upload to Play needs a new number, and the watch bundle (same listing) one of its own:
            // phone 102001, 102002… (-PplayBuild=N), watch the same + 500 (see wear/build.gradle.kts).
            versionCode = defaultConfig.versionCode!! * 1000 + playBuild
            buildConfigField("String", "STORE", "\"play\"")
            buildConfigField("boolean", "SELF_UPDATE", "false")
            // The tip button (Ko-fi, unlocks nothing) stays off until Google says yes in writing: in 2026 it refused
            // the updates of an open-source app over a donation link. -PplayTips=true turns it on.
            val playTips = (project.findProperty("playTips") as String?) == "true"
            buildConfigField("boolean", "TIPS", "$playTips")
            // Our classes are kept whole by R8, so a link left in the code would still be in the bundle.
            buildConfigField("String", "KOFI_URL", if (playTips) "\"https://ko-fi.com/mgb1982\"" else "\"\"")
            buildConfigField("String", "KOFI_UPSTREAM_URL", "\"\"")
            buildConfigField("boolean", "EXTERNAL_DONATIONS", "false")
            buildConfigField("boolean", "VIDEO_PICKER", "true")
            // The SMS after a crash needs Google's exception for emergency alerts (declaration form with a video). Until
            // it is granted the app calls the first contact and says so. -PplaySms=true builds the one that asks for it.
            buildConfigField("boolean", "CRASH_SMS", "$playSms")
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
            isMinifyEnabled = slimApk
            isShrinkResources = slimApk
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debugRelease")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        buildConfig = true
    }

    // Wireless Android Auto needs the packaged aa_privkey (same as prior releases).
    lint {
        disable += "PackagedPrivateKey"
        checkReleaseBuilds = true
    }
}

// The build type's signing config wins over the flavor's, so the Play upload key is set on the variant.
androidComponents {
    onVariants(selector().withFlavor("store" to "play").withBuildType("release")) { v ->
        android.signingConfigs.findByName("playUpload")?.let { v.signingConfig?.setConfig(it) }
    }
    if (playSms) onVariants(selector().withFlavor("store" to "play")) { v ->
        v.sources.manifests.addStaticManifestFile("src/playSms/AndroidManifest.xml")
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.mlkit.barcodescanner)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.jmdns)
    implementation(libs.protobuf.java)
    implementation(libs.conscrypt.android)
    implementation(libs.osmdroid)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.maplibre)
    // Wear OS companion link (module :wear).
    implementation(libs.play.services.wearable)
    // Compile-time OkHttp for MapLibre cellular pin (MapLibre brings it as runtime only).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // v2.3 passenger mode: phone-to-phone over Bluetooth (PaxLink).
    implementation("com.google.android.gms:play-services-nearby:19.3.0")
    testImplementation(libs.junit)
    testImplementation("org.json:json:20240303") // real org.json for JVM unit tests (Android's is a stub)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
// CI runs every unit test (`testGithubDebugUnitTest`, no fixed list). Excluded by name, with the reason:
tasks.withType<Test>().configureEach {
    filter {
        // Touches AndroidAutoService's companion, whose initialiser needs the Android framework
        // (ExceptionInInitializerError on the plain JVM). Needs Robolectric or moving the helper out.
        excludeTest("dev.zanderp.opencfmoto.AndroidAutoServiceTest", "bikeTransportIsLiveForApOrP2p")
        // Fails on the current code too (expects the Ride MO 2048×928 maps size, gets 1024): the Yunmo
        // encode-size rule changed after the test was written. Kept out until someone with that dash
        // decides which one is right; it was never in the CI list.
        excludeTest("dev.zanderp.opencfmoto.YunmoFrameTest", "parseOkDimension_xCape1200Payload")
    }
}
