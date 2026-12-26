plugins {
    id("org.jetbrains.kotlin.jvm") version "2.3.0" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.0" apply false
}

group = "com.venusta.app"
version = "1.5.1-beta.1"

allprojects {
    dependencyLocking { lockAllConfigurations() }
}
