plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.mt.internetbridge.receiver"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mt.internetbridge.receiver"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.0-mesh-alpha"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.github.UstadMobile.Meshrabiya:lib-meshrabiya:0.1d11-snapshot")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
