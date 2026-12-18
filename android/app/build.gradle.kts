plugins {
    id("com.android.application") version "8.13.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
}

android {
    namespace = "app.espresso.mixer"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.espresso.mixer"
        minSdk = 26
        targetSdk = 36
        versionCode = 16
        versionName = "0.1.15"
    }

    val releaseKeystore = providers.environmentVariable("ESPRESSO_SIGNING_STORE_FILE").orNull
    if (releaseKeystore != null) {
        val releaseSigning = signingConfigs.create("espressoRelease") {
            storeFile = file(releaseKeystore)
            storePassword = providers.environmentVariable("ESPRESSO_SIGNING_STORE_PASSWORD").get()
            keyAlias = providers.environmentVariable("ESPRESSO_SIGNING_KEY_ALIAS").get()
            keyPassword = providers.environmentVariable("ESPRESSO_SIGNING_KEY_PASSWORD").get()
        }
        buildTypes.getByName("release").signingConfig = releaseSigning
    }

    buildFeatures { compose = true }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("androidx.core:core:1.17.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:4.12.0")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.compose.material3:material3:1.5.0-alpha08")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
}
