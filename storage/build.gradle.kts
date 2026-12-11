plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.storage"
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":runtime"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
