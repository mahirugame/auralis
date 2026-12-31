plugins {
    id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose")
}
val msettingsStore = System.getenv("MSETTINGS_RELEASE_STORE")
val msettingsStorePassword = System.getenv("MSETTINGS_RELEASE_STORE_PASSWORD")
val msettingsKeyAlias = System.getenv("MSETTINGS_RELEASE_KEY_ALIAS")
val msettingsKeyPassword = System.getenv("MSETTINGS_RELEASE_KEY_PASSWORD")
android {
    namespace = "app.auralis"; compileSdk = 36
    defaultConfig { applicationId = "io.github.mahirugame.auralis"; minSdk = 28; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"; targetSdk = 36; versionCode = 11; versionName = "0.4.5-beta"
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") } }
    buildFeatures { compose = true }
    packaging {
        jniLibs {
            // CMakeでビルドした最小スタブをAAR同梱の壊れたlibavdevice*.soより優先する
            pickFirsts += listOf("**/libavdevice.so", "**/libavdevice_neon.so")
        }
    }
    // app/debug.keystore を置いた場合だけ使う。無ければ通常のdebug鍵
    signingConfigs {
        getByName("debug") { val k = file("debug.keystore"); if (k.exists()) storeFile = k }
        if (msettingsStore != null && msettingsStorePassword != null && msettingsKeyAlias != null && msettingsKeyPassword != null) {
            create("msettingsRelease") {
                storeFile = file(msettingsStore); storePassword = msettingsStorePassword
                keyAlias = msettingsKeyAlias; keyPassword = msettingsKeyPassword
            }
        }
    }
    buildTypes { getByName("release") {
        if (msettingsStore != null && msettingsStorePassword != null && msettingsKeyAlias != null && msettingsKeyPassword != null)
            signingConfig = signingConfigs.getByName("msettingsRelease")
    } }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer-midi:1.4.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    implementation("io.github.jamaismagic.ffmpeg:ffmpeg-kit-main-full-16kb:6.1.4") // LGPL-3.0 (JamaisMagic non-GPL full, binary-verified)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
}
