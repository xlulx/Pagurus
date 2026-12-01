plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.core"
}

dependencies {
    testImplementation(libs.junit)
}
