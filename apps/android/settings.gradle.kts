pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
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

rootProject.name = "KiraStream"
val desktopOnly = providers.gradleProperty("kirastream.desktopOnly").orNull?.toBoolean() == true
if (!desktopOnly) {
    include(":app", ":shared-ios")
}
include(":core-common", ":core-anime", ":core-music", ":desktop-shared", ":desktop-macos")
if (file("desktop-windows/build.gradle.kts").exists()) {
    include(":desktop-windows")
}
