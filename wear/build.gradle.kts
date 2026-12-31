plugins { id("com.android.application"); kotlin("android"); id("org.jetbrains.kotlin.plugin.compose") }
val keyPath = providers.environmentVariable("REPLAY_SIGNING_PATH").orElse("").get()
android {
    namespace = "replay.watch"
    compileSdk = 36
    defaultConfig {
        // Data Layer requires the exact same application ID and signing certificate.
        applicationId = "replay.app.autolab"
        minSdk = 30
        targetSdk = 36
        versionCode = providers.environmentVariable("REPLAY_BUILD_CODE").orElse("1").get().toInt()
        versionName = "0.9.4-lab"
    }
    sourceSets.getByName("main").java.srcDir(rootProject.file("shared/wear"))
    buildFeatures { compose = true; buildConfig = true }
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
    implementation("androidx.wear:wear:1.3.0")
    implementation("androidx.wear:wear-ongoing:1.0.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.ui:ui:1.8.2")
    implementation("androidx.compose.foundation:foundation:1.8.2")
    implementation("androidx.compose.material3:material3:1.3.2")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")
    implementation("androidx.wear.tiles:tiles:1.4.1")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("androidx.wear.protolayout:protolayout:1.2.1")
    implementation("androidx.wear.watchface:watchface-complications-data-source:1.2.1")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}
