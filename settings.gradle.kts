pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "0.10.0"
}
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "Vector"
include(":app", ":default", ":defaultcore", ":providers:telegram")
include(":macrobenchmark")
// Development only. Including the module does not register a session or package it in DEFAULT.
if (providers.gradleProperty("default.enableSignal").orNull == "true") {
    include(":providers:signal")
}
