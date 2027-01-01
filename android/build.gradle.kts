plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.5.0" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
}

group = "com.venusta.app"
version = "2.0.0-beta.2"

allprojects {
    dependencyLocking { lockAllConfigurations() }
}
