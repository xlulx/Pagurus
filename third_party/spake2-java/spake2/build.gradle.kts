// SPAKE2 for wireless debugging pairing (GPL-3.0), from third_party/spake2-java unmodified.
// Kadb depends on it, but it is published only on JitPack.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.flyfish233.crypto.spake2"

    sourceSets {
        getByName("main") {
            java.directories += rootProject.file("third_party/spake2-java/src/src/main/java").path
        }
    }
}

dependencies {
    implementation(libs.curve25519.elisabeth)
    implementation(libs.ed25519.elisabeth)
}
