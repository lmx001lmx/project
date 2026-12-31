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

rootProject.name = "HuangguoComicStudio"
include(
    ":app",
    ":core:model",
    ":core:domain",
    ":core:database",
    ":core:agent",
    ":core:comic",
    ":core:design",
    ":engine",
    ":engine:network-ai",
    ":engine:storage",
    ":engine:comic-pipeline",
    ":engine:agent-runtime",
    ":engine:worker",
    ":feature:comic",
    ":feature:queue",
    ":feature:director",
    ":feature:studio",
    ":feature:settings"
)
