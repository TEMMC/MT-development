pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://devserver3.ustadmobile.com/maven2/") }
    }
}

rootProject.name = "NativOS"
include(":app", ":gnome", ":hosted-runtime", ":x11-runtime", ":internet-bridge:sender", ":internet-bridge:receiver")
project(":hosted-runtime").projectDir = file("../vendor/magicdesk/hosted-runtime")
project(":x11-runtime").projectDir = file("../vendor/magicdesk/x11-runtime")
