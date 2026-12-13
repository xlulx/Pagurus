plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.desktop"

    defaultConfig {
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
                targets += "pagurus-desktop"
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

dependencies {
    implementation(project(":runtime"))
    testImplementation(libs.junit)
}
