pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }   // DJI MSDK v4 y v5 se publican en Maven Central
}
rootProject.name = "skyplan"

// Núcleo puro (JVM): geometría, fotogrametría, WPML. Se prueba sin dispositivo.
include(":core", ":wpml")
// Drivers Android: cada uno depende de UN SDK de DJI, solo en compileOnly.
include(":driver-msdk4", ":driver-msdk5")
// App: dos sabores (msdk4 / msdk5) => dos APK; el exportador WPML viaja en ambos.
include(":app")
