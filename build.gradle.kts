plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.google.ksp) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}

tasks.register("clean", Delete::class.java) {
    description = "Cleans the build directory"
    delete(rootProject.layout.buildDirectory)
}

// Robolectric's default repo1 endpoint is unreliable on some CI runners.
subprojects {
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
    }
}
