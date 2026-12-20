plugins {
    kotlin("jvm") version "2.2.20" apply false
    // AGP 9.1.1: první s podporou API 37 (Gradle ≥ 9.3.1). AGP 9 má vestavěný Kotlin (plugin kotlin-android se neaplikuje); Compose compiler = verze Kotlinu.
    id("com.android.application") version "9.1.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}
