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
        maven {
            name = "NimbusContract"
            url = uri(
                providers.gradleProperty("nimbusContractRepository").orNull
                    ?: System.getenv("NIMBUS_CONTRACT_REPOSITORY")
                    // The copy in this repository (third_party/README.md); override it to test a newer Runtime build.
                    ?: file("third_party/maven").absolutePath
            )
            require(url.scheme == "file") { "NimbusContract must be a local folder; no registry credentials are needed." }
        }
    }
}

rootProject.name = "VenustaAndroid"
include(":app")
