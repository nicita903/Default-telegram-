pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}
val signalEnabled = providers.gradleProperty("default.enableSignal").orNull == "true"
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        if (signalEnabled) exclusiveContent {
            forRepository { maven { url = uri("https://build-artifacts.signal.org/libraries/maven/") } }
            filter { includeGroup("org.signal") }
        }
    }
}
rootProject.name = "Vector"
include(":app", ":default", ":defaultcore", ":providers:telegram")
include(":macrobenchmark")
if (signalEnabled) {
    include(":providers:signal")
}
