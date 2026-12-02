plugins {
    id("com.android.application") version "8.10.1" apply false
    id("com.android.library") version "8.10.1" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.0.21" apply false
}

group = "com.github.UstadMobile.Meshrabiya"
version = "0.1d11-snapshot"

// Version properties consumed by the pinned Meshrabiya upstream Android library.
extra["version_kotlin_mockito"] = "4.1.0"
extra["version_android_mockito"] = "5.1.1"
extra["version_turbine"] = "0.12.1"
extra["version_compose_bom"] = "2023.06.01"
extra["version_compose_accompanist"] = "0.33.0-alpha"
extra["version_code_scanner"] = "2.3.2"
extra["version_navigation"] = "2.5.3"
extra["version_kodein_di"] = "7.20.2"
extra["version_zxing_embedded"] = "4.3.0"
extra["version_datastore"] = "1.1.1"
extra["version_bouncycastle"] = "1.75"
extra["version_android_desugaring"] = "2.0.3"
extra["version_coroutines"] = "1.9.0"
extra["version_androidx_core"] = "1.10.1"
extra["version_rawhttp"] = "2.5.2"
extra["version_junit"] = "4.13.2"
extra["version_appcompat"] = "1.6.1"
extra["version_android_test_ext_junit"] = "1.1.5"
extra["version_acra"] = "5.11.0"
extra["version_android_lifecycle"] = "2.6.1"
extra["version_android_activity"] = "1.7.2"
extra["version_nanohttpd"] = "2.3.1"
extra["version_okhttp"] = "4.10.0"
extra["version_ip_address"] = "5.4.0"
extra["version_android_junit_runner"] = "1.5.2"
extra["version_androidx_test_rules"] = "1.5.0"
extra["version_androidx_orchestrator"] = "1.4.2"
extra["version_kotlinx_serialization"] = "1.7.3"


// The upstream Meshrabiya Groovy build scripts resolve these values on their own
// project objects, so copy the pinned dependency versions into every subproject.
val meshrabiyaVersions = mapOf(
    "version_kotlin_mockito" to "4.1.0",
    "version_android_mockito" to "5.1.1",
    "version_turbine" to "0.12.1",
    "version_compose_bom" to "2023.06.01",
    "version_compose_accompanist" to "0.33.0-alpha",
    "version_code_scanner" to "2.3.2",
    "version_navigation" to "2.5.3",
    "version_kodein_di" to "7.20.2",
    "version_zxing_embedded" to "4.3.0",
    "version_datastore" to "1.1.1",
    "version_bouncycastle" to "1.75",
    "version_android_desugaring" to "2.0.3",
    "version_coroutines" to "1.9.0",
    "version_androidx_core" to "1.10.1",
    "version_rawhttp" to "2.5.2",
    "version_junit" to "4.13.2",
    "version_appcompat" to "1.6.1",
    "version_android_test_ext_junit" to "1.1.5",
    "version_acra" to "5.11.0",
    "version_android_lifecycle" to "2.6.1",
    "version_android_activity" to "1.7.2",
    "version_nanohttpd" to "2.3.1",
    "version_okhttp" to "4.10.0",
    "version_mockwebserver" to "4.10.0",
    "version_ip_address" to "5.4.0",
    "version_android_junit_runner" to "1.5.2",
    "version_androidx_test_rules" to "1.5.0",
    "version_androidx_orchestrator" to "1.4.2",
    "version_kotlinx_serialization" to "1.7.3"
)
subprojects {
    meshrabiyaVersions.forEach { (key, value) ->
        extensions.extraProperties.set(key, value)
    }
}
