import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("app.cash.paparazzi")
}

// signing material never lives in source: keystore.properties (not committed) or env vars
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.noshy.seshat"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.noshy.seshat"
        minSdk = 24
        targetSdk = 34
        versionCode = 87
        versionName = "0.7.54"
        buildConfigField("boolean", "DEBUG_LOG", if (project.hasProperty("dist")) "false" else "true")
        // معرّف عميل الويب لجوجل: مكان واحد بس، وفاضي لحد ما أحمد يبعته
        val webClient = (project.findProperty("webClientId") as String?)
            ?: System.getenv("SESHAT_WEB_CLIENT_ID") ?: ""
        buildConfigField("String", "GOOGLE_WEB_CLIENT_ID", "\"" + webClient + "\"")
    }
    signingConfigs {
        create("release") {
            storeFile = file(signingProps.getProperty("storeFile") ?: "../keystore.jks")
            storePassword = System.getenv("SESHAT_STORE_PASSWORD") ?: signingProps.getProperty("storePassword")
            keyAlias = signingProps.getProperty("keyAlias") ?: "seshat"
            keyPassword = System.getenv("SESHAT_KEY_PASSWORD") ?: signingProps.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.8" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packagingOptions { resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/DEPENDENCIES") }
}
// Paparazzi's layoutlib needs a newer Guava than the Android plugin ships; tests only
configurations.matching { it.name.contains("UnitTest") }.all {
    resolutionStrategy.force("com.google.guava:guava:31.1-jre")
}
dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.7.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    implementation(platform("androidx.compose:compose-bom:2024.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    testImplementation("junit:junit:4.13.2")
}
