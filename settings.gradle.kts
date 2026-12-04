pluginManagement {
    repositories {
        val googleMirror = System.getenv("MOTIONCAM_GOOGLE_MAVEN_MIRROR")
        if (googleMirror.isNullOrBlank()) google() else maven(googleMirror)
        // Also available to plugin resolution, which global project repositories do not cover.
        maven("https://maven.myket.ir")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    // Keep settings repositories authoritative while tolerating global init scripts.
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        val googleMirror = System.getenv("MOTIONCAM_GOOGLE_MAVEN_MIRROR")
        if (googleMirror.isNullOrBlank()) google() else maven(googleMirror)
        maven("https://maven.myket.ir")
        mavenCentral()
    }
}
rootProject.name = "MotionCamera"
include(":app")
