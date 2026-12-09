pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: Central answers CI runners with 429 (Too Many Requests)
        // when the Gradle cache is cold. Central itself stays as the fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central first: Central answers CI runners with 429 (Too Many Requests)
        // when the Gradle cache is cold. Central itself stays as the fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

rootProject.name = "ZplLabelPrint"
include(":app")
