plugins {
    id("com.android.application")
}

android {
    namespace = "kz.raiko.youreye"
    compileSdk = 35

    defaultConfig {
        applicationId = "kz.raiko.youreye"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        // Адрес сервера Raiko. Свой адрес: ./gradlew assembleDebug -PraikoServer=https://мой-адрес
        val server = (project.findProperty("raikoServer") as String?) ?: "https://raiko-your-eye.onrender.com"
        resValue("string", "server_url", server)
    }

    buildFeatures { resValues = true }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
