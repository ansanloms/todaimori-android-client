plugins {
    id("com.android.application")
}

android {
    namespace = "org.ansanloms.todaimori"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.ansanloms.todaimori"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.0"

        buildConfigField("String", "CONVERSATION_ID", "\"android:guide\"")
        buildConfigField("int", "VOICEVOX_SPEAKER", "13")
        buildConfigField("double", "VOICEVOX_SPEED_SCALE", "1.2")
        buildConfigField("double", "VOICEVOX_PITCH_SCALE", "-0.1")
        buildConfigField("double", "VOICEVOX_INTONATION_SCALE", "1.4")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
