import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing. The key lives outside the repo: by default in
// ~/Android/keys/zplprint-release.properties (storeFile, storePassword,
// keyAlias, keyPassword), or wherever -Pzplprint.signing=<file> points.
// On GitHub (.github/workflows/release.yml) it comes from the environment
// instead: ZPLPRINT_STORE_FILE, ZPLPRINT_STORE_PASSWORD, ZPLPRINT_KEY_ALIAS
// and ZPLPRINT_KEY_PASSWORD. Without either, release builds are unsigned.
val signingFile = file(
    providers.gradleProperty("zplprint.signing").orNull
        ?: "${System.getProperty("user.home")}/Android/keys/zplprint-release.properties",
)
val signing = Properties().apply {
    val env = mapOf(
        "storeFile" to "ZPLPRINT_STORE_FILE",
        "storePassword" to "ZPLPRINT_STORE_PASSWORD",
        "keyAlias" to "ZPLPRINT_KEY_ALIAS",
        "keyPassword" to "ZPLPRINT_KEY_PASSWORD",
    ).mapValues { providers.environmentVariable(it.value).orNull }
    if (env.values.all { !it.isNullOrEmpty() }) {
        env.forEach { (k, v) -> setProperty(k, v) }
    } else if (signingFile.isFile) {
        signingFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "io.github.mooseontehloose.zplprint"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.mooseontehloose.zplprint"
        minSdk = 30
        targetSdk = 36
        versionCode = 9
        versionName = "0.1.0-beta.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signing.isNotEmpty()) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20260814")
    // On-device tests (./gradlew connectedDebugAndroidTest); not part of the app.
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
