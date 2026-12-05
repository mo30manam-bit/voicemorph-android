plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.voicemorph.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.voicemorph.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.2.0"
    }
    signingConfigs {
        create("release") {
            val storeFilePath = System.getenv("VOICE_MORPH_KEYSTORE_FILE")
            if (!storeFilePath.isNullOrBlank()) {
                storeFile = file(storeFilePath)
                storePassword = System.getenv("VOICE_MORPH_STORE_PASSWORD")
                keyAlias = System.getenv("VOICE_MORPH_KEY_ALIAS")
                keyPassword = System.getenv("VOICE_MORPH_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("com.alphacephei:vosk-android:0.3.47")
}