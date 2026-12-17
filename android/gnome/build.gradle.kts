import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val signingFile = rootProject.file("signing/keystore.properties")
val signingProps = Properties().apply {
    if (signingFile.isFile) signingFile.inputStream().use(::load)
}

android {
    namespace = "com.mt.gnome"
    compileSdk = 36
    ndkVersion = "27.3.13750724"
    defaultConfig {
        applicationId = "com.mt.desktop"
        minSdk = 34
        targetSdk = 34
        versionCode = 5
        versionName = "0.5.0-alpha"
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild { cmake { cppFlags += "-std=c++17" } }
    }
    signingConfigs {
        if (signingFile.isFile) {
            create("release") {
                storeFile = rootProject.file(signingProps.getProperty("storeFile"))
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (signingFile.isFile) signingConfig = signingConfigs.getByName("release")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    sourceSets {
        getByName("main") {
            // Bundle the Xorg server and every JNI dependency from the proven
            // MT-OS Termux:X11 runtime. libXlorie alone is not a complete runtime.
            jniLibs.srcDirs(
                "../app/src/main/xlorie-upstream",
                "../app/src/main/jniLibs"
            )
        }
    }
    buildFeatures { aidl = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    // This MT-Desk host currently uses the bundled upstream Termux:X11 JNI ABI
    // (CmdEntryPoint + LorieView). Do not package MagicDesk's separate X11 ABI
    // under the same libXlorie.so name: it exports X11Session/X11Server JNI,
    // not com.termux.x11.CmdEntryPoint, and prevents the bundled server starting.
    // Keep MagicDesk Wayland runtime independently available.
    implementation(project(":wayland-runtime"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.annotation:annotation:1.8.0")
    implementation("org.tukaani:xz:1.10")
}
