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

rootProject.name = "HuangguoDramaStudio"
include(
    ":app",
    ":core:model",
    ":core:domain",
    ":core:database",
    ":core:media",
    ":core:agent",
    ":core:comic",
    ":core:design",
    ":engine",
    ":feature:comic",
    ":feature:playback",
    ":feature:queue",
    ":feature:director",
    ":feature:studio",
    ":feature:settings"
)
