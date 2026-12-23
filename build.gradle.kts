plugins {
    kotlin("multiplatform") version "2.2.21"
    kotlin("plugin.serialization") version "2.2.21"
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
    id("org.jetbrains.compose") version "1.9.3"
}

repositories {
    mavenCentral()
    google()
}

kotlin {
    jvmToolchain(21)
    jvm("desktop")
    sourceSets {
        commonMain.dependencies {
            implementation(compose.material3)
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
        getByName("desktopMain").kotlin.srcDir("src/jvmShared/kotlin")
        getByName("desktopMain").dependencies { implementation(compose.desktop.currentOs) }
        getByName("desktopTest").dependencies { implementation(kotlin("test")) }
    }
}

compose.desktop {
    application { mainClass = "splatlab.MainKt" }
}
