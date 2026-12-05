plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.adb"
}

dependencies {
    implementation(project(":core"))
    // Kadb's SPAKE2 comes from JitPack only; :spake2-java builds the same release from source.
    implementation(libs.kadb.android) { exclude(group = "com.github.Flyfish233") }
    implementation(project(":spake2-java"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
