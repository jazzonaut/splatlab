plugins {
    id("com.android.application") version "8.11.2"
    id("org.jetbrains.kotlin.android") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
}

kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}

android {
    namespace = "splatlab.android"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.splatlab.replay"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("splatCode").orElse("14").get().toInt()
        versionName = providers.gradleProperty("splatName").orElse("0.12.0").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets["main"].java.srcDirs("../../src/commonMain/kotlin", "../../src/jvmShared/kotlin")
    sourceSets["debug"].jniLibs.srcDir("../../build/brush/jniLibs")
    buildTypes { release { applicationIdSuffix = ".mobile" } }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(compose.material3)
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("com.google.ar:core:1.53.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.9.4")
}
