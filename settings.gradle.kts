pluginManagement {
    includeBuild("gradle/build-logic")
    repositories {
        google()
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
        maven(url = "https://www.jitpack.io")
    }
}

dependencyResolutionManagement {
    versionCatalogs {
        create("mihonx") {
            from(files("gradle/mihon.versions.toml"))
        }
    }

    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    @Suppress("UnstableApiUsage")
    repositories {
        google()
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven(url = "https://www.jitpack.io")
        // androidx.webgpu isn't on Google's Maven yet. It is carried in-tree, pinned: the build
        // :webgpuviewer's upstream uses republished its 1.0.0-dev06 in place with a native library
        // that no longer matched its classes, and every build after that shipped a reader that
        // couldn't start. See gradle/vendor/README.md.
        exclusiveContent {
            forRepository {
                maven(url = rootDir.resolve("gradle/vendor"))
            }
            filter { includeGroup("androidx.webgpu") }
        }
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Mihon"
include(":app")
include(":baseline-profile")
include(":core-metadata")
include(":core:archive")
include(":core:common")
include(":core:metro")
include(":data")
include(":domain")
include(":i18n")
include(":icons:material-symbols")
include(":icons:simple-icons")
include(":presentation-core")
include(":presentation-widget")
include(":source-api")
include(":source-local")
include(":webgpuviewer")
