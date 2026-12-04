plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "ru.greenmain.chat"
    compileSdk = 34

    defaultConfig {
        applicationId = "ru.greenmain.chat"
        minSdk = 26
        targetSdk = 34
        versionCode = 610
        ndk { abiFilters += "arm64-v8a" }
        versionName = "6.10"
    }

    signingConfigs {
        // Постоянный ключ: без него каждая сборка в GitHub подписывается новым и обновление поверх не ставится.
        getByName("debug") {
            storeFile = file("greenmain.keystore")
            storePassword = "greenmain"
            keyAlias = "greenmain"
            keyPassword = "greenmain"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    packaging {
        // Ядро Xray лежит как libxray.so и запускается из каталога нативных библиотек.
        jniLibs { useLegacyPackaging = true }
    }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
