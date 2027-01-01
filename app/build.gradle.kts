import com.android.build.api.variant.FilterConfiguration

plugins {
    id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose")
}
val msettingsStore = System.getenv("MSETTINGS_RELEASE_STORE")
val msettingsStorePassword = System.getenv("MSETTINGS_RELEASE_STORE_PASSWORD")
val msettingsKeyAlias = System.getenv("MSETTINGS_RELEASE_KEY_ALIAS")
val msettingsKeyPassword = System.getenv("MSETTINGS_RELEASE_KEY_PASSWORD")
// -PreleaseStrict=true のときは署名環境変数4点の欠落・空文字・鍵ファイル不在で即失敗させる
val releaseStrict = providers.gradleProperty("releaseStrict").map(String::toBoolean).getOrElse(false)
if (releaseStrict) {
    val missing = buildList {
        if (msettingsStore.isNullOrBlank()) add("MSETTINGS_RELEASE_STORE")
        if (msettingsStorePassword.isNullOrBlank()) add("MSETTINGS_RELEASE_STORE_PASSWORD")
        if (msettingsKeyAlias.isNullOrBlank()) add("MSETTINGS_RELEASE_KEY_ALIAS")
        if (msettingsKeyPassword.isNullOrBlank()) add("MSETTINGS_RELEASE_KEY_PASSWORD")
    }
    if (missing.isNotEmpty()) {
        throw GradleException("releaseStrict=true ですが署名環境変数が未設定です: ${missing.joinToString(", ")}")
    }
    if (!file(msettingsStore!!).isFile) {
        throw GradleException("releaseStrict=true ですがキーストアファイルが見つかりません: $msettingsStore")
    }
}
val hasReleaseSigning = !msettingsStore.isNullOrBlank() &&
    !msettingsStorePassword.isNullOrBlank() &&
    !msettingsKeyAlias.isNullOrBlank() &&
    !msettingsKeyPassword.isNullOrBlank() &&
    file(msettingsStore!!).isFile
// -PabiSplit=true のときだけ ABI 分割 APK を生成する（既定 false で 0.5-beta 移行期間・エミュレーター CI 互換を維持）
val enableAbiSplit = providers.gradleProperty("abiSplit").map(String::toBoolean).getOrElse(false)
// 次版リリースでは 14 に上げる（ABI 分割有効時は base * 10 + abiOffset -> 140..144 となり既存 13 から常に上書き可）
val baseVersionCode = 14

android {
    namespace = "app.auralis"; compileSdk = 36
    defaultConfig { applicationId = "io.github.mahirugame.auralis"; minSdk = 28; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"; targetSdk = 36; versionCode = baseVersionCode; versionName = "0.5.1-beta"
        // 注意: AGP では ndk.abiFilters と splits.abi を同時指定できないため排他にする
        if (!enableAbiSplit) {
            ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") }
        }
    }
    splits {
        abi {
            isEnable = enableAbiSplit
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }
    buildFeatures { compose = true }
    // app/debug.keystore を置いた場合だけ使う。無ければ通常のdebug鍵
    signingConfigs {
        getByName("debug") { val k = file("debug.keystore"); if (k.exists()) storeFile = k }
        if (hasReleaseSigning) {
            create("msettingsRelease") {
                storeFile = file(msettingsStore!!); storePassword = msettingsStorePassword
                keyAlias = msettingsKeyAlias; keyPassword = msettingsKeyPassword
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseSigning)
                signingConfig = signingConfigs.getByName("msettingsRelease")
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

if (enableAbiSplit) {
    val abiOffsets = mapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86" to 3, "x86_64" to 4)
    androidComponents {
        onVariants(selector().withBuildType("release")) { variant ->
            variant.outputs.forEach { output ->
                val abi = output.filters.find { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
                val offset = abiOffsets[abi] ?: 0 // universal は +0
                output.versionCode.set(baseVersionCode * 10 + offset)
            }
        }
    }
}
dependencies {
    implementation("androidx.media3:media3-exoplayer-midi:1.4.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    implementation("androidx.core:core-ktx:1.13.1")
    testImplementation("junit:junit:4.13.2")
    implementation("io.github.jamaismagic.ffmpeg:ffmpeg-kit-main-min-16kb:6.1.4") // LGPL-3.0 (JamaisMagic non-GPL min, 36/36 16KB, PLATFORM_hid_ 0)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-session:1.4.1")
}
