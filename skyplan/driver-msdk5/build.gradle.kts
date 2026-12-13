plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "app.skyplan.driver.msdk5"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    api(project(":core"))
    implementation(project(":wpml"))   // v5 ejecuta el MISMO KMZ que genera el exportador
    compileOnly(libs.dji.v5.aircraft)
    compileOnly(libs.dji.v5.provided)
}
