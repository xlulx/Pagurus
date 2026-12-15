plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.agent"
}

dependencies {
    implementation(project(":runtime"))
    testImplementation(libs.junit)
    // Android's org.json is a stub in local unit tests.
    testImplementation(libs.org.json)
}
