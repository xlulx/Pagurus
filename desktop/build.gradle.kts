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

    testOptions {
        // Robolectric tests build the menu from the module's resources.
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":runtime"))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
