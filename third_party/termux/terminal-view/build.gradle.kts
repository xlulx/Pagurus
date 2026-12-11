// Termux terminal-view (Apache-2.0), from third_party/termux unmodified.
plugins {
    alias(libs.plugins.android.library)
}

val src = rootProject.file("third_party/termux/src/terminal-view/src/main")

android {
    namespace = "com.termux.view"

    sourceSets {
        getByName("main") {
            java.directories += src.resolve("java").path
            res.directories += src.resolve("res").path
            manifest.srcFile(src.resolve("AndroidManifest.xml"))
        }
    }
}

dependencies {
    api(project(":termux-terminal-emulator"))
    implementation(libs.androidx.annotation)
}
