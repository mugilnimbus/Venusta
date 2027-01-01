import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.venusta.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.venusta.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 201
        versionName = "2.0.0-beta.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables.useSupportLibrary = true
        manifestPlaceholders["appLabel"] = "@string/app_name"
        manifestPlaceholders["nimbusPackage"] = "com.nimbus.ai.runtime"
        buildConfigField("String", "NIMBUS_PACKAGE", "\"com.nimbus.ai.runtime\"")
        // Empty: the released Nimbus AI, whose key the SDK knows.
        buildConfigField("String", "NIMBUS_DEV_KEY", "\"\"")
    }

    // Release signing comes from the environment, so the key never enters git. The release workflow
    // sets these from GitHub secrets; on this computer, set them in the shell to build a signed APK.
    val releaseKeystore = System.getenv("VENUSTA_KEYSTORE_FILE")?.takeIf { it.isNotBlank() }
    signingConfigs {
        if (releaseKeystore != null) create("release") {
            storeFile = file(releaseKeystore)
            storePassword = System.getenv("VENUSTA_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("VENUSTA_KEY_ALIAS")
            keyPassword = System.getenv("VENUSTA_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // The dev app: `assembleDebug -Pdev`. It installs beside the release app, with its own data, and uses Nimbus AI Dev.
        // With -PreleasedNimbus it uses the released Nimbus AI, whose models are already on the phone.
        if (providers.gradleProperty("dev").isPresent) debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            manifestPlaceholders["appLabel"] = "Venusta Dev"
            if (!providers.gradleProperty("releasedNimbus").isPresent) {
                manifestPlaceholders["nimbusPackage"] = "com.nimbus.ai.runtime.dev"
                buildConfigField("String", "NIMBUS_PACKAGE", "\"com.nimbus.ai.runtime.dev\"")
                // Nimbus AI Dev is built on this computer, so it has this computer's debug key.
                val keys = KeyStore.getInstance("PKCS12")
                signingConfigs.getByName("debug").storeFile!!.inputStream().use { keys.load(it, "android".toCharArray()) }
                val digest = MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("androiddebugkey").encoded)
                buildConfigField("String", "NIMBUS_DEV_KEY", "\"${digest.joinToString("") { "%02x".format(it) }}\"")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("test-fixtures"))
    packaging.resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    // The form tests open real screens on the computer, with the texts of the app.
    testOptions.unitTests.isIncludeAndroidResources = true
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    testImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("com.google.zxing:core:3.5.4")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // Bundled OCR remains available without Google Play or a network connection.
    implementation("com.google.mlkit:text-recognition:16.0.1")

    // Runs the model in the Nimbus AI app on this phone (ADR 0016).
    implementation("com.nimbus.mobile:nimbus-ai-sdk:2.0.0-beta.3")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.nimbus.mobile:nimbus-ai-sdk-testing:2.0.0-beta.3")
    // Runs Room on the JVM in unit tests (in-memory SQLite); supports SDK 35 and 36.
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

// The contract tests read these files, so a change there runs them again.
tasks.withType<Test>().configureEach {
    inputs.dir(rootProject.file("../docs/protocol")).withPropertyName("protocol").withPathSensitivity(PathSensitivity.RELATIVE)
}
