pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.jvm") {
                useModule("org.jetbrains.kotlin:kotlin-gradle-plugin:${requested.version}")
            }
        }
    }
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx\\..*")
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

// Auto-discover local Android SDK when env vars and local.properties are absent.
val localPropertiesFile = file("local.properties")
if (providers.environmentVariable("ANDROID_HOME").orNull.isNullOrBlank() &&
    providers.environmentVariable("ANDROID_SDK_ROOT").orNull.isNullOrBlank() &&
    !localPropertiesFile.isFile
) {
    val sdkCandidates =
        listOf(
            "/opt/homebrew/share/android-commandlinetools",
            "${System.getProperty("user.home")}/Library/Android/sdk",
            "/usr/local/share/android-sdk",
        )
    sdkCandidates.firstOrNull { file(it).isDirectory }?.let { detectedSdk ->
        localPropertiesFile.writeText("sdk.dir=$detectedSdk\n")
    }
}

rootProject.name = "kladde"
include(":core-consent")
include(":core-network")
include(":core-domain")
include(":app")
