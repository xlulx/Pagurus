plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

val appName = providers.gradleProperty("pagurus.appName").get()
val appId = providers.gradleProperty("pagurus.applicationId").get()

android {
    namespace = "io.github.xlulx.pagurus"

    defaultConfig {
        applicationId = appId
        targetSdk = providers.gradleProperty("pagurus.targetSdk").get().toInt()
        // Set by the release workflow from the version: 1.2.3 -> 10203
        // (see .github/workflows/release.yml). Local builds are "<version>-dev".
        versionName = providers.gradleProperty("versionName")
            .getOrElse(providers.gradleProperty("pagurus.version").get() + "-dev")
        versionCode = providers.gradleProperty("versionCode").getOrElse("1").toInt()
    }

    buildFeatures {
        compose = true
        resValues = true
        buildConfig = true
    }

    // proot is exec'd from nativeLibraryDir (Android 10+ allows exec only there), so native libraries must be
    // extracted: legacy packaging.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        // BouncyCastle's three jars (Kadb) carry the same license file.
        resources {
            pickFirsts += "META-INF/LICENSE.md"
        }
    }

    signingConfigs {
        // Test builds: the password is public on purpose. Using the same key
        // everywhere lets test APKs update each other in place.
        create("dev") {
            storeFile = file("keystores/dev.jks")
            storePassword = "pagurus-dev-public"
            keyAlias = "dev"
            keyPassword = "pagurus-dev-public"
        }
        // Real releases: the keystore and its password only exist in CI,
        // taken from GitHub secrets (see .github/workflows/release.yml).
        val releaseStore = System.getenv("RELEASE_KEYSTORE_PATH")
        val releasePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
        if (!releaseStore.isNullOrEmpty() && !releasePassword.isNullOrEmpty()) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = releasePassword
                keyAlias = "release"
                keyPassword = releasePassword
            }
        }
    }

    // "dev":  test build installed next to the real app (separate data).
    // "prod": the real app; release builds of it come only from CI.
    flavorDimensions += "channel"
    productFlavors {
        create("dev") {
            dimension = "channel"
            applicationIdSuffix = ".dev"
            resValue("string", "app_name", "$appName Dev")
            signingConfig = signingConfigs.getByName("dev")
        }
        create("prod") {
            dimension = "channel"
            resValue("string", "app_name", appName)
            // Without the release key, release builds stay unsigned: never the public dev key.
            signingConfig = signingConfigs.findByName("release")
        }
    }

    testOptions {
        // Robolectric tests start MainActivity, which needs the app's resources.
        unitTests.isIncludeAndroidResources = true
    }

    buildTypes {
        debug {
            // Debug builds of both flavors use the public dev key.
            signingConfig = signingConfigs.getByName("dev")
        }
        release {
            isMinifyEnabled = false
        }
    }
}

dependencies {
    implementation(project(":runtime"))
    implementation(project(":terminal"))
    implementation(project(":agent"))
    implementation(project(":adb"))
    implementation(project(":storage"))
    // The desktop is experimental: only test builds have it (DesktopEntry in src/dev and src/prod).
    "devImplementation"(project(":desktop"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.code)
    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

// Screenshot tests write to this directory when it is set (see ScreenshotTest).
tasks.withType<Test>().configureEach {
    environment("PAGURUS_SCREENSHOTS", providers.environmentVariable("PAGURUS_SCREENSHOTS").getOrElse(""))
}
