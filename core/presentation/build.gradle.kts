plugins {
    alias(libs.plugins.convention.corePresentationPlugin)
}

android {
    namespace = "com.rtbishop.look4sat.core.presentation"
    testOptions.unitTests.isIncludeAndroidResources = true
}

dependencies {
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
