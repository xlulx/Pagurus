pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Pagurus"

include(
    ":app",
    ":core",
    ":runtime",
    ":terminal",
    ":agent",
    ":adb",
    ":storage",
)

// Termux's terminal emulator and view, built from third_party/termux as is.
// Their build files live in libs/, since third_party/ is never edited.
include(":termux-terminal-emulator", ":termux-terminal-view")
project(":termux-terminal-emulator").projectDir = file("libs/termux-terminal-emulator")
project(":termux-terminal-view").projectDir = file("libs/termux-terminal-view")

// SPAKE2 for Kadb's wireless debugging pairing, built from third_party/spake2-java as is.
include(":spake2-java")
project(":spake2-java").projectDir = file("libs/spake2-java")
