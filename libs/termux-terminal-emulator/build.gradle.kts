// Termux terminal-emulator (Apache-2.0), from third_party/termux unmodified.
// Patches to it would need an apply step like :runtime's buildProot.
plugins {
    alias(libs.plugins.android.library)
}

val src = rootProject.file("third_party/termux/src/terminal-emulator/src/main")

android {
    namespace = "com.termux.emulator"

    sourceSets {
        getByName("main") {
            java.directories += src.resolve("java").path
            manifest.srcFile(src.resolve("AndroidManifest.xml"))
        }
    }

    // libtermux.so (the PTY and process code), from Termux's termux.c.
    externalNativeBuild {
        cmake {
            path = file("CMakeLists.txt")
            version = providers.gradleProperty("pagurus.cmakeVersion").get()
        }
    }
}

dependencies {
    implementation(libs.androidx.annotation)
}
