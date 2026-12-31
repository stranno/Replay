plugins { id("com.android.application"); kotlin("android"); id("org.jetbrains.kotlin.plugin.compose") }
val apiId = providers.environmentVariable("REPLAY_API_ID").orElse("").get().trim()
val apiHash = providers.environmentVariable("REPLAY_API_HASH").orElse("").get().trim()
require((apiId.isEmpty() && apiHash.isEmpty()) || ((apiId.toIntOrNull() ?: 0) > 0 && apiHash.matches(Regex("[0-9a-fA-F]{32}"))))
val keyPath = providers.environmentVariable("REPLAY_SIGNING_PATH").orElse("").get()
val updateRepo = providers.environmentVariable("REPLAY_UPDATE_REPO").orElse("stranno/Replay").get().trim()
require(updateRepo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")))
android {
    if (providers.gradleProperty("compatLint").isPresent) {
        lint { checkOnly.add("NewApi") }
    }
    namespace = "replay.app"
    compileSdk = 36
    buildFeatures { buildConfig = true; compose = true }
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/wear"))
    defaultConfig {
        applicationId = "replay.app.autolab"
        minSdk = 26
        targetSdk = 34
        versionCode = providers.environmentVariable("REPLAY_BUILD_CODE").orElse("1").get().toInt()
        versionName = "0.9.4-lab"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
        buildConfigField("int", "TELEGRAM_API_ID", (apiId.toIntOrNull() ?: 0).toString())
        buildConfigField("String", "TELEGRAM_API_HASH", "\"$apiHash\"")
    }
    signingConfigs {
        if (keyPath.isNotEmpty()) create("persistent") {
            storeFile = file(keyPath); storePassword = System.getenv("REPLAY_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("REPLAY_KEY_ALIAS"); keyPassword = System.getenv("REPLAY_KEY_PASSWORD")
        }
    }
    buildTypes { debug { if (keyPath.isNotEmpty()) signingConfig = signingConfigs.getByName("persistent") } }
    splits { abi { isEnable = true; reset(); include("armeabi-v7a", "arm64-v8a", "x86", "x86_64"); isUniversalApk = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.window:window:1.4.0")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.foundation:foundation:1.8.2")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("io.github.tdlib-android:core:0.1.4")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("com.google.zxing:core:3.5.3")
}
