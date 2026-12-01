plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.kotlin)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

val mapFields = mapOf(
    "MAP_STYLE_URL" to "dogMapStyleUrl",
    "MAP_ATTRIBUTION" to "dogMapAttribution",
    "MAP_ATTRIBUTION_URL" to "dogMapAttributionUrl",
)

android {
    namespace = "com.example.dogfriendlog"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.dogfriendlog"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        mapFields.forEach { (field, property) ->
            buildConfigField("String", field, groovy.json.JsonOutput.toJson(providers.gradleProperty(property).orNull.orEmpty()))
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    if (mapFields.values.none { providers.gradleProperty(it).isPresent }) {
        // The Debug APK supports map evaluation without requiring a provider account.
        buildTypes.getByName("debug") {
            buildConfigField("String", "MAP_STYLE_URL", "\"https://tiles.openfreemap.org/styles/liberty\"")
            buildConfigField("String", "MAP_ATTRIBUTION", "\"OpenFreeMap · © OpenMapTiles · © OpenStreetMap contributors\"")
            buildConfigField("String", "MAP_ATTRIBUTION_URL", "\"https://openfreemap.org/#attribution\"")
        }
    }
    val releaseKeys = listOf("DOGFRIEND_KEYSTORE", "DOGFRIEND_STORE_PASSWORD", "DOGFRIEND_KEY_ALIAS", "DOGFRIEND_KEY_PASSWORD")
        .associateWith { providers.environmentVariable(it).orNull.orEmpty() }
    if (releaseKeys.values.any { it.isNotEmpty() }) {
        require(releaseKeys.values.all { it.isNotBlank() }) { "Set all four DOGFRIEND signing variables." }
        val localRelease = signingConfigs.create("localRelease") {
            storeFile = file(releaseKeys.getValue("DOGFRIEND_KEYSTORE"))
            storePassword = releaseKeys.getValue("DOGFRIEND_STORE_PASSWORD")
            keyAlias = releaseKeys.getValue("DOGFRIEND_KEY_ALIAS")
            keyPassword = releaseKeys.getValue("DOGFRIEND_KEY_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = localRelease
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.material)
    implementation(libs.compose.ui)
    implementation(libs.core)
    implementation(libs.activity)
    implementation(libs.navigation)
    implementation(libs.viewmodel)
    implementation(libs.lifecycle)
    implementation(libs.room)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.json)
    implementation(libs.jackson)
    implementation(libs.coil)
    implementation(libs.exif)
    implementation(libs.datastore)
    implementation(libs.work)
    implementation(libs.maplibre)
    testImplementation(libs.junit)
    androidTestImplementation(libs.test.runner)
    androidTestImplementation(libs.test.junit)
}

val robolectricSdk by configurations.creating { isTransitive = false }
dependencies {
    robolectricSdk(libs.robo.android)
    testImplementation(libs.robolectric)
    testImplementation(libs.test.core)
}
android.testOptions {
    unitTests.isIncludeAndroidResources = true
    unitTests.all {
        it.inputs.files(robolectricSdk)
        it.systemProperty("robolectric.offline", "true")
        it.doFirst { it.systemProperty("robolectric.dependency.dir", robolectricSdk.singleFile.parentFile.absolutePath) }
        it.maxHeapSize = "2g"
    }
}

android.sourceSets.getByName("test").java.srcDir("src/androidTest/java")
dependencies {
    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test)
    testImplementation(libs.compose.test)
    testImplementation(libs.test.junit)
}
