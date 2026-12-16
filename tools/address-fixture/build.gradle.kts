plugins {
    id("com.android.application") version "8.3.0"
}
android {
    namespace = "com.uberanalyzer.addressfixture"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.uberanalyzer.addressfixture"
        minSdk = 26
        targetSdk = 33
        versionCode = 1
        versionName = "fixture"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
}
