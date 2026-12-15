pluginManagement {
    includeBuild("build-logic")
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
rootProject.name = "LiteBox"
include(
    ":app",
    ":core:model",
    ":core:ui",
    ":core:database",
    ":core:prefs",
    ":core:network",
    ":core:rustbridge",
    ":core:domain",
    ":core:webview",
    ":feature:browser",
    ":feature:admin",
    ":feature:shortcuts",
)
