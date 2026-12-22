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

rootProject.name = "worx-suite"

include(
    ":platform:worx-contracts",
    ":platform:worx-render-android",
    ":platform:worx-input-android",
    ":platform:worx-ui-kit",
    ":platform:worx-code-editor",
    ":platform:worx-storage-android",
    ":platform:worx-opencode-android",
    ":platform:worx-onboarding",
    ":platform:worx-devtools",
    ":apps:linoworx:android",
)
