plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.desktop"

    defaultConfig {
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
                // Nothing uses the libraries yet: build them without packaging a shared library.
                targets += listOf("ffi", "wayland-private", "wayland-server", "wayland-protocols", "wlr-protocols", "compositor")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = providers.gradleProperty("pagurus.cmakeVersion").get()
        }
    }
}
