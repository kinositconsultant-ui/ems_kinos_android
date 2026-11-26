plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "tl.kinos.employeeattendance"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "tl.kinos.employeeattendance"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        buildConfig = true
    }

    // Backend base URL is configurable at build time:
    //   ./gradlew assembleDebug -PbackendBaseUrl=https://192.168.111.111:8443
    // If -PbackendBaseUrl is not provided, the default below is used. This
    // default is the local HTTPS reverse proxy (tools/https_proxy.py) that
    // forwards to Django on 127.0.0.1:8000. Change it here for permanent
    // builds launched from Android Studio (Run button) without needing a
    // Gradle property each time.
    val backendBaseUrl = providers.gradleProperty("backendBaseUrl")
        .getOrElse("https://192.168.111.111:8443")
    defaultConfig.buildConfigField(
        "String",
        "BACKEND_BASE_URL",
        "\"$backendBaseUrl\""
    )

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
