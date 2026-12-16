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
        maven(rootDir.resolve("library_ui/build/host/outputs/repo")) {
            content { includeGroup("org.doufusion.media.library_ui") }
        }
        maven("https://storage.googleapis.com/download.flutter.io") {
            content { includeGroup("io.flutter") }
        }
        maven("https://api.xposed.info/") { content { includeGroup("de.robv.android.xposed") } }
    }
}

rootProject.name = "DouFusion"
include(":app")
