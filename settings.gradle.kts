import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven {
            url = uri("https://download.agora.io/maven/")
            content {
                includeGroupByRegex("io\\.agora.*")
            }
        }
        google {
            content {
                excludeGroupByRegex("io\\.agora.*")
            }
        }
        mavenCentral {
            content {
                excludeGroupByRegex("io\\.agora.*")
            }
        }
    }
}

rootProject.name = "WatchParty"
include(":app")
