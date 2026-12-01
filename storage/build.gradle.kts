plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.storage"
}

dependencies {
    implementation(project(":core"))
    testImplementation(libs.junit)
}
