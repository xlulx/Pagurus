import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.dsl.LibraryExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Settings every Android module shares. The values come from gradle.properties
// ("pagurus.*"), so SDK levels, the NDK and the ABI are set in one place.
val minSdkLevel = providers.gradleProperty("pagurus.minSdk").get().toInt()
// compileSdk may have a minor level, e.g. "37.2".
val compileSdkParts = providers.gradleProperty("pagurus.compileSdk").get().split(".")
val ndkVersionValue = providers.gradleProperty("pagurus.ndkVersion").get()

subprojects {
    tasks.withType<Test>().configureEach {
        dependsOn(":runtime:buildHostLibrary")
        val library = rootProject.layout.projectDirectory.file("runtime/build/host/libpagurus.so")
        inputs.file(library).withPropertyName("hostLibrary").withPathSensitivity(PathSensitivity.NONE)
        systemProperty("pagurus.hostLibrary", library.asFile.path)
    }
    plugins.withId("com.android.application") {
        extensions.configure<ApplicationExtension> {
            compileSdk {
                version = release(compileSdkParts[0].toInt()) {
                    minorApiLevel = compileSdkParts.getOrNull(1)?.toInt() ?: 0
                }
            }
            ndkVersion = ndkVersionValue
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            defaultConfig {
                minSdk = minSdkLevel
                // Only 64-bit ARM devices are supported.
                ndk { abiFilters += "arm64-v8a" }
            }
        }
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> {
            compileSdk {
                version = release(compileSdkParts[0].toInt()) {
                    minorApiLevel = compileSdkParts.getOrNull(1)?.toInt() ?: 0
                }
            }
            ndkVersion = ndkVersionValue
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            defaultConfig {
                minSdk = minSdkLevel
                ndk { abiFilters += "arm64-v8a" }
            }
        }
    }
}
