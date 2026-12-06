plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI pasa -PappVersion=<número de build>; ese número es el versionCode y la versión del release SYNCOV<n>.
val appVersion: Int = (project.findProperty("appVersion") as String?)?.toIntOrNull() ?: 1

android {
    namespace = "com.synco.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.synco.app"
        minSdk = 26
        targetSdk = 35
        versionCode = appVersion
        versionName = appVersion.toString()
    }

    signingConfigs {
        // Firma fija (incluida en el proyecto) para que cada versión nueva se instale encima de la anterior.
        create("fija") {
            storeFile = rootProject.file("firma/synco.jks")
            storePassword = "synco-firma"
            keyAlias = "synco"
            keyPassword = "synco-firma"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("fija")
        }
        debug { signingConfig = signingConfigs.getByName("fija") }
    }

    buildFeatures { buildConfig = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
