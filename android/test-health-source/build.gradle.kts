plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.worldrunner.testsource"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1.0"
    }

    flavorDimensions += "source"
    productFlavors {
        create("googlehealth") {
            dimension = "source"
            applicationId = "com.worldrunner.testsource.googlehealth"
            manifestPlaceholders["appLabel"] = "Google Health Test"
            buildConfigField("String", "SOURCE_KEY", "\"googlehealth\"")
            buildConfigField("String", "SOURCE_LABEL", "\"Google Health (Test)\"")
        }
        create("garmin") {
            dimension = "source"
            applicationId = "com.worldrunner.testsource.garmin"
            manifestPlaceholders["appLabel"] = "Garmin Connect Test"
            buildConfigField("String", "SOURCE_KEY", "\"garmin\"")
            buildConfigField("String", "SOURCE_LABEL", "\"Garmin Connect (Test)\"")
        }
        create("strava") {
            dimension = "source"
            applicationId = "com.worldrunner.testsource.strava"
            manifestPlaceholders["appLabel"] = "Strava Test"
            buildConfigField("String", "SOURCE_KEY", "\"strava\"")
            buildConfigField("String", "SOURCE_LABEL", "\"Strava (Test)\"")
        }
        create("wahoo") {
            dimension = "source"
            applicationId = "com.worldrunner.testsource.wahoo"
            manifestPlaceholders["appLabel"] = "Wahoo Test"
            buildConfigField("String", "SOURCE_KEY", "\"wahoo\"")
            buildConfigField("String", "SOURCE_LABEL", "\"Wahoo (Test)\"")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.health.connect.client)
}
