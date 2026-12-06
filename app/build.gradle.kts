import java.util.Properties

plugins {
    id("com.android.application")
}

// Release signing. The key lives outside the repo: by default in
// ~/Android/keys/zplprint-release.properties (storeFile, storePassword,
// keyAlias, keyPassword), or wherever -Pzplprint.signing=<file> points.
// Without it, release builds are unsigned.
val signingFile = file(
    providers.gradleProperty("zplprint.signing").orNull
        ?: "${System.getProperty("user.home")}/Android/keys/zplprint-release.properties",
)
val signing = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use { load(it) } }

android {
    namespace = "io.github.mooseontehloose.zplprint"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.mooseontehloose.zplprint"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-alpha"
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
}
