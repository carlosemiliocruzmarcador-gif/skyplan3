plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.skyplan.driver.msdk4"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    api(project(":core"))
    // SOLO compileOnly: el runtime (AAR + .so) lo aporta el sabor `msdk4` de :app.
    // Así el módulo nunca arrastra libs nativas de v4 a un APK que use v5.
    compileOnly(libs.dji.v4)
    compileOnly(libs.dji.v4.provided)
}
