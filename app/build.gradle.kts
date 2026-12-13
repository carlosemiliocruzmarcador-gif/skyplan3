plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.skyplan"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.skyplan"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }   // lo que soportan ambos SDK
    }

    // MSDK v4 y v5 NO deben convivir en un mismo APK (ver README §2): un sabor por SDK.
    flavorDimensions += "sdk"
    productFlavors {
        // Sin SDK de DJI: Mavic 3 / Air 3S / Mini 5 Pro (KMZ para DJI Fly) + simulador. Es el sabor más seguro de compilar.
        create("fly") {
            dimension = "sdk"
            applicationIdSuffix = ".fly"
            manifestPlaceholders["djiAppKey"] = "none"
        }
        create("msdk4") {
            dimension = "sdk"
            applicationIdSuffix = ".v4"                 // la App Key de DJI va atada al applicationId
            manifestPlaceholders["djiAppKey"] = providers.gradleProperty("DJI_APP_KEY_V4").orElse("").get().trim()
        }
        create("msdk5") {
            dimension = "sdk"
            applicationIdSuffix = ".v5"
            manifestPlaceholders["djiAppKey"] = providers.gradleProperty("DJI_APP_KEY_V5").orElse("").get().trim()
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true                   // los SDK de DJI necesitan los .so extraídos
            keepDebugSymbols += "**/*.so"               // no strip de libs nativas de DJI
            pickFirsts += listOf("**/libc++_shared.so") // duplicado típico entre AAR
        }
        resources.excludes += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }

    // Firma: si defines SKYPLAN_KEYSTORE* en ~/.gradle/gradle.properties se usa tu llave; si no, la de depuración
    // (suficiente para instalar en tus propios equipos; NO sirve para publicar en Play Store).
    signingConfigs {
        providers.gradleProperty("SKYPLAN_KEYSTORE").orNull?.let { ks ->
            create("release") {
                storeFile = file(ks)
                storePassword = providers.gradleProperty("SKYPLAN_KEYSTORE_PASSWORD").get()
                keyAlias = providers.gradleProperty("SKYPLAN_KEY_ALIAS").get()
                keyPassword = providers.gradleProperty("SKYPLAN_KEY_PASSWORD").get()
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false          // los SDK de DJI no admiten ofuscación
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { buildConfig = true }

    // El lint de "release" no debe bloquear la generación del APK (sus avisos se ven con ./gradlew lint)
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":wpml"))                    // exportador KMZ: disponible en todos los sabores
    implementation(libs.osmdroid)                       // mapa base con caché en disco

    // ---- sabor msdk4: Mavic 2 Enterprise, Air 2S
    "msdk4Implementation"(project(":driver-msdk4"))
    "msdk4Implementation"(libs.dji.v4)
    "msdk4CompileOnly"(libs.dji.v4.provided)

    // ---- sabor msdk5: Mini 4 Pro, Mavic 3 Enterprise
    "msdk5Implementation"(project(":driver-msdk5"))
    "msdk5Implementation"(libs.dji.v5.aircraft)
    "msdk5CompileOnly"(libs.dji.v5.provided)
    "msdk5RuntimeOnly"(libs.dji.v5.network)
}

dependencies {
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.appcompat:appcompat:1.6.1")
}
