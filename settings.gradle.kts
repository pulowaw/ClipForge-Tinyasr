pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "ClipForge AI"
includeBuild("yt-dlp-android-src") {
    dependencySubstitution {
        substitute(module("dev.ffmpegkit-maintained:yt-dlp-android"))
            .using(project(":library"))
    }
}

include(":app")
