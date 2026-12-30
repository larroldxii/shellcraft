import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing key, in signing/ at the top of the repository (scripts/build-android.ps1 makes one the
// first time; it's never committed). Android only installs an update that's signed with the same key.
val signing = rootDir.resolve("../signing")
val keystore = Properties().apply {
    val f = signing.resolve("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

val version = "0.2.0"

android {
    namespace = "com.shellcraft.studio"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.shellcraft.studio"
        minSdk = 26
        targetSdk = 37
        versionName = version
        // 1.2.3 -> 1002003, the same scheme the earlier (Tauri) builds used, so updates install over them.
        versionCode = version.split(".").map(String::toInt).let { (a, b, c) -> a * 1_000_000 + b * 1_000 + c }
    }

    signingConfigs {
        if (keystore.containsKey("storeFile")) {
            create("release") {
                storeFile = signing.resolve(keystore.getProperty("storeFile"))
                storePassword = keystore.getProperty("password")
                keyAlias = keystore.getProperty("keyAlias")
                keyPassword = keystore.getProperty("password")
            }
        }
    }

    // Phones and tablets. x86_64 (the emulator) only when asked for: -Pemulator
    val abis = listOf("arm64-v8a", "armeabi-v7a") + if (project.hasProperty("emulator")) listOf("x86_64") else emptyList()
    defaultConfig.ndk.abiFilters += abis

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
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

    // The AI library is large: keep it compressed in the APK (a smaller download).
    packaging.jniLibs.useLegacyPackaging = true

    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxHeapSize = "3g"
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            it.systemProperty("shellcraft.reference", rootDir.resolve("../tests/reference").absolutePath)
            it.systemProperty("shellcraft.out", layout.buildDirectory.dir("test-output").get().asFile.absolutePath)
            System.getenv("SHELLCRAFT_MODELS")?.let { m -> it.systemProperty("shellcraft.models", m) }
            it.testLogging.showStandardStreams = true
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
