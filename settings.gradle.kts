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
    ":runtime",
    ":terminal",
    ":agent",
    ":adb",
    ":storage",
    ":desktop",
)

// Termux's terminal emulator and view, built from third_party/termux/src as is.
include(":termux-terminal-emulator", ":termux-terminal-view")
project(":termux-terminal-emulator").projectDir = file("third_party/termux/terminal-emulator")
project(":termux-terminal-view").projectDir = file("third_party/termux/terminal-view")

// SPAKE2 for Kadb's wireless debugging pairing, built from third_party/spake2-java as is.
include(":spake2-java")
project(":spake2-java").projectDir = file("third_party/spake2-java/spake2")
