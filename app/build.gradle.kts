plugins { id("com.android.application"); kotlin("android") }
val apiId = providers.environmentVariable("REPLAY_API_ID").orElse("").get().trim()
val apiHash = providers.environmentVariable("REPLAY_API_HASH").orElse("").get().trim()
require((apiId.isEmpty() && apiHash.isEmpty()) || ((apiId.toIntOrNull() ?: 0) > 0 && apiHash.matches(Regex("[0-9a-fA-F]{32}"))))
val keyPath = providers.environmentVariable("REPLAY_SIGNING_PATH").orElse("").get()
android {
    namespace = "replay.app"
    compileSdk = 36
    buildFeatures { buildConfig = true }
    defaultConfig {
        applicationId = "replay.app"
        minSdk = 26
        targetSdk = 34
        versionCode = providers.environmentVariable("REPLAY_BUILD_CODE").orElse("1").get().toInt()
        versionName = "0.1.0"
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
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("io.github.tdlib-android:core:0.1.4")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-session:1.6.1")
    implementation("com.google.zxing:core:3.5.3")
}
