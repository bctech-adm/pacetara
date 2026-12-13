// Aplikasi jam Wear OS PaceTara. Proyek Gradle terpisah dari aplikasi Flutter (Flutter tidak mendukung Wear OS
// secara resmi). Versi plugin disamakan dengan mobile/android/settings.gradle.kts.
plugins {
    id("com.android.application") version "9.0.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
}
