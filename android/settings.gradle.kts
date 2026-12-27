pluginManagement {
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.android.application" || requested.id.id == "com.android.library") {
                useModule("com.android.tools.build:gradle:${requested.version}")
            }
        }
    }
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
        // The Nimbus AI SDK, unpacked from its release, so this repository builds on its own.
        maven {
            url = uri("third_party/maven")
            content { includeGroup("com.nimbus.mobile") }
        }
    }
}

rootProject.name = "VenustaAndroid"
include(":app")
