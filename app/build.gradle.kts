import java.util.Properties

plugins {
    id("com.android.application")
}

val localProps = Properties()
rootProject.file("local.defaults.properties").inputStream().use { localProps.load(it) }
val overrideProps = Properties()
val localOverride = rootProject.file("local.properties")
if (localOverride.exists()) localOverride.inputStream().use { overrideProps.load(it) }
localProps.putAll(overrideProps)

val urlKeys = listOf("todaimori.serverUrl", "todaimori.voicevoxUrl")
if (urlKeys.any { !overrideProps.containsKey(it) }) {
    logger.warn(
        "local.properties に ${urlKeys.joinToString(" と ")} が無いため、" +
            "local.defaults.properties のダミーの URL で build する",
    )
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

        buildConfigField("String", "SERVER_URL", "\"${localProps.getProperty("todaimori.serverUrl")}\"")
        buildConfigField("String", "CONVERSATION_ID", "\"android:guide\"")
        buildConfigField("String", "VOICEVOX_URL", "\"${localProps.getProperty("todaimori.voicevoxUrl")}\"")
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
