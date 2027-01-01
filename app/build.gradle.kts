plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.kevinpostal.fiberirc"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.kevinpostal.fiberirc"
        minSdk = 26
        targetSdk = 36
        versionCode = 15
        versionName = "1.3.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Opt-in live tests (`@LiveE2e`) stay out of a plain connectedDebugAndroidTest, and TestLab's `testlab` argument
        // narrows a run to its selection; see androidTest LiveE2e.kt and tools/testlab/android.py.
        testInstrumentationRunnerArguments["filter"] = "com.kevinpostal.fiberirc.LiveE2eFilter"

        // Same URL as iOS AppGroup.swift:15-20's debug override. `-Pfiberirc.apiBaseUrl=…` overrides it.
        val apiBaseUrl = (project.findProperty("fiberirc.apiBaseUrl") as String?) ?: "https://ircfiber.com"
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")

        // Crash reports. Blank = SDK never starts; the release build type sets it.
        buildConfigField("String", "SENTRY_DSN", "\"\"")

        // An APK installation downloads and installs its own updates; the play build type turns this off.
        buildConfigField("boolean", "SELF_UPDATE", "true")
        // Stands in for GitHub's release list and assets. Always blank outside debug builds.
        buildConfigField("String", "UPDATE_TEST_ORIGIN", "\"\"")

        // Firebase Cloud Messaging (Android push), without the google-services plugin, mirroring
        // vanlife/android/app/build.gradle.kts's Firebase.init pattern. Blank = Firebase never starts (M12 §1).
        val fcmSenderId = ((project.findProperty("fiberirc.fcmSenderId") as String?) ?: "").trim()
        val fcmApiKey = ((project.findProperty("fiberirc.fcmApiKey") as String?) ?: "").trim()
        val fcmAppId = ((project.findProperty("fiberirc.fcmAppId") as String?) ?: "").trim()
        val fcmProjectId = ((project.findProperty("fiberirc.fcmProjectId") as String?) ?: "").trim()
        buildConfigField("String", "FCM_SENDER_ID", "\"$fcmSenderId\"")
        buildConfigField("String", "FCM_API_KEY", "\"$fcmApiKey\"")
        buildConfigField("String", "FCM_APP_ID", "\"$fcmAppId\"")
        buildConfigField("String", "FCM_PROJECT_ID", "\"$fcmProjectId\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // Release variants require the existing upgrade-compatible key; never fall back to a debug signature.
    val sideloadKeystore = file(System.getProperty("user.home") + "/.android/fiberirc-release.jks")
    signingConfigs {
        create("release") {
            storeFile = sideloadKeystore
            storePassword = "fiberirc-release"
            keyAlias = "fiberirc"
            keyPassword = "fiberirc-release"
        }
    }

    buildTypes {
        debug {
            // `-Pfiberirc.updateTestOrigin=http://10.0.2.2:8000` serves releases to an emulator from this machine.
            val updateTestOrigin = ((project.findProperty("fiberirc.updateTestOrigin") as String?) ?: "").trim()
            buildConfigField("String", "UPDATE_TEST_ORIGIN", "\"$updateTestOrigin\"")
        }
        release {
            // Bugsink, via the gateway's reverse proxy. `-Pfiberirc.sentryDsn=` turns it off.
            val sentryDsn = (project.findProperty("fiberirc.sentryDsn") as String?) ?: "https://17d819d8b4c14d159f613d2ec5b02ce6@ircfiber.com/8"
            buildConfigField("String", "SENTRY_DSN", "\"${sentryDsn.trim()}\"")
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        // The release build for Google Play, which forbids apps that install packages: src/play removes the
        // permissions and components, and Play alone updates it.
        create("play") {
            initWith(getByName("release"))
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin { jvmToolchain(21) }

    // Exercise the same synthetic workspace contract in JVM and device tests.
    sourceSets.getByName("test").resources.srcDir("src/androidTest/assets")

    testOptions {
        unitTests.isReturnDefaultValues = true
        managedDevices {
            localDevices {
                create("pixel6Api35") {
                    device = "Pixel 6"
                    sdkVersion = 35
                    systemImageSource = "google"
                    require64Bit = true
                }
            }
        }
    }

    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

// Allocation happens before Gradle starts, never during sync or a debug/test build.
val releaseVersionCode = providers.gradleProperty("fiberirc.releaseVersionCode").map { it.toInt() }

androidComponents {
    onVariants { variant ->
        if (variant.buildType == "release" || variant.buildType == "play") {
            releaseVersionCode.orNull?.let { code ->
                val floor = checkNotNull(android.defaultConfig.versionCode)
                require(code in floor..2_100_000_000) { "Invalid reserved versionCode: $code" }
                variant.outputs.single().versionCode.set(code)
            }
        }
    }
}

// A dependency, not doFirst: even an up-to-date or cached package needs a reservation.
if (!releaseVersionCode.isPresent) {
    val missingCode = tasks.register("requireReleaseVersionCode") {
        doLast { error("Reserve a versionCode with python3 tools/release.py apk, play or both.") }
    }
    val signedTasks = setOf(
        "packageRelease", "packagePlay", "packageReleaseBundle", "packagePlayBundle",
        "signReleaseBundle", "signPlayBundle", "writeUpdateManifest",
    )
    tasks.configureEach {
        if (name in signedTasks) dependsOn(missingCode)
    }
}

// connected*AndroidTest installs on, and afterwards uninstalls from, every adb device. Require ANDROID_SERIAL so
// one run touches one device. Mirrors vanlife/android/app/build.gradle.kts:154-161.
tasks.configureEach {
    if (name.startsWith("connected") && name.endsWith("AndroidTest")) {
        val serial = providers.environmentVariable("ANDROID_SERIAL")
        doFirst { check(serial.isPresent) { "Set ANDROID_SERIAL to one device from `adb devices`." } }
    }
}

tasks.register("writeUpdateManifest") {
    dependsOn("assembleRelease")
    val applicationId = checkNotNull(android.defaultConfig.applicationId)
    val reservedCode = releaseVersionCode
    val versionName = checkNotNull(android.defaultConfig.versionName)
    val minSdk = checkNotNull(android.defaultConfig.minSdk)
    val apk = layout.buildDirectory.file("outputs/apk/release/app-release.apk")
    val manifest = layout.buildDirectory.file("outputs/updates/android-update.json")
    inputs.property("versionCode", reservedCode)
    inputs.properties(mapOf("applicationId" to applicationId, "versionName" to versionName, "minSdk" to minSdk))
    inputs.file(apk)
    outputs.file(manifest)
    doLast {
        val versionCode = reservedCode.get()
        check(versionCode > 0 && minSdk > 0) { "Update versionCode and minSdk must be positive." }
        check(Regex("[0-9]+(\\.[0-9]+)*").matches(versionName)
            && versionName.split('.').all { it.toLongOrNull() != null }) { "Invalid numeric update versionName." }
        check(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(applicationId)) {
            "Invalid update applicationId."
        }
        check(apk.get().asFile.isFile) { "Signed release APK is missing." }
        val output = manifest.get().asFile
        output.parentFile.mkdirs()
        output.writeText("""{"applicationId":"$applicationId","versionCode":$versionCode,"versionName":"$versionName","minSdk":$minSdk}""" + "\n")
    }
}

dependencies {
    implementation(libs.livekit)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.messaging)
    implementation(libs.sentry.android)
    implementation(libs.play.services.auth.blockstore)
    implementation(libs.play.app.update)
    implementation(libs.okhttp)
    implementation(libs.okio)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.gif)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.webkit)
    implementation(libs.zxing.core)
    // Native passkeys with the WebAuthn PRF extension (encryption backup/unlock); the Play Services module is the
    // Credential Manager provider bridge before Android 14.
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.okhttp.mockwebserver)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    debugImplementation(libs.compose.ui.test.manifest)
}
