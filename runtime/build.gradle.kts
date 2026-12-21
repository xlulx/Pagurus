import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.xlulx.pagurus.runtime"

    // Tools the app installs into the rootfs at every start (GuestFiles.installTool).
    sourceSets {
        getByName("main") {
            assets.directories += rootProject.file("guest/bin").path
        }
    }

    defaultConfig {
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=none"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/c/CMakeLists.txt")
            version = providers.gradleProperty("pagurus.cmakeVersion").get()
        }
    }
}

/**
 * Builds proot and its loader from third_party/droiddeck with our patches (DroidDeck's build.sh), packaged as
 * libproot.so and libproot-loader.so so they can be exec'd. build.sh applies [prootPatches] to termux/proot after
 * DroidDeck's own.
 */
abstract class BuildProot : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val upstreamSources: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val patches: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val prootPatches: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val syncScript: RegularFileProperty

    @get:Internal
    abstract val ndkDirectory: DirectoryProperty

    @get:Input
    abstract val ndkVersion: Property<String>

    /** Optional termux/proot checkout, for hosts that cannot download GitHub archives. */
    @get:Input
    @get:Optional
    abstract val prootSourceDir: Property<String>

    @get:Internal
    abstract val workDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val src = workDirectory.dir("src").get().asFile
        exec.exec {
            commandLine("python3", "-I", syncScript.get().asFile.path, "apply", "droiddeck", src.path)
        }
        // build.sh applies tools/proot/patches/*.patch in name order: the prefix puts ours after DroidDeck's.
        for (patch in prootPatches.asFileTree.files.sortedBy { it.name }) {
            patch.copyTo(File(src, "tools/proot/patches/pagurus-${patch.name}"))
        }
        val abiDir = outputDirectory.dir("arm64-v8a").get().asFile
        abiDir.deleteRecursively()
        abiDir.mkdirs()
        exec.exec {
            commandLine("bash", File(src, "tools/proot/build.sh").path, abiDir.path)
            environment("NDK", ndkDirectory.get().asFile.path)
            prootSourceDir.orNull?.let { environment("PROOT_SOURCE_DIR", it) }
        }
    }
}

val buildProot = tasks.register<BuildProot>("buildProot") {
    val root = rootProject.layout.projectDirectory
    upstreamSources.set(root.dir("third_party/droiddeck/src"))
    patches.from(root.dir("third_party/droiddeck/patches"))
    prootPatches.from(root.dir("third_party/droiddeck/proot-patches"))
    syncScript.set(root.file("tools/upstream-sync"))
    ndkDirectory.set(androidComponents.sdkComponents.ndkDirectory)
    ndkVersion.set(providers.gradleProperty("pagurus.ndkVersion"))
    prootSourceDir.set(providers.gradleProperty("pagurus.prootSourceDir"))
    workDirectory.set(layout.buildDirectory.dir("proot/work"))
    outputDirectory.set(layout.buildDirectory.dir("proot/jniLibs"))
}

/**
 * Builds DroidDeck's fast path library, with our patches, for the Linux environment's glibc: a guest library, so an
 * asset (libpagurus-fastpath.so) that the app installs in the rootfs, not a native library of the app.
 */
abstract class BuildFastPath : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val upstreamSources: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val patches: ConfigurableFileCollection

    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val syncScript: RegularFileProperty

    /** A gcc for aarch64 glibc (Debian/Ubuntu: gcc-aarch64-linux-gnu). */
    @get:Input
    abstract val compiler: Property<String>

    @get:Internal
    abstract val workDirectory: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val src = workDirectory.dir("src").get().asFile
        exec.exec {
            commandLine("python3", "-I", syncScript.get().asFile.path, "apply", "droiddeck", src.path)
        }
        val out = outputDirectory.get().asFile
        out.deleteRecursively()
        out.mkdirs()
        val library = File(out, "libpagurus-fastpath.so")
        // As DroidDeck builds it (tools/components/build-arm64-preloads.sh).
        exec.exec {
            commandLine(
                compiler.get(), "-shared", "-fPIC", "-O2", "-Wall", "-pthread",
                "-o", library.path, File(src, "tools/proot/fastpath/fastpath.c").path, "-ldl",
            )
        }
        exec.exec { commandLine(compiler.get().replace(Regex("gcc$"), "strip"), "--strip-unneeded", library.path) }
    }
}

val buildFastPath = tasks.register<BuildFastPath>("buildFastPath") {
    val root = rootProject.layout.projectDirectory
    upstreamSources.set(root.dir("third_party/droiddeck/src"))
    patches.from(root.dir("third_party/droiddeck/patches"))
    syncScript.set(root.file("tools/upstream-sync"))
    compiler.set(providers.gradleProperty("pagurus.guestCompiler").orElse("aarch64-linux-gnu-gcc"))
    workDirectory.set(layout.buildDirectory.dir("fastpath/work"))
    outputDirectory.set(layout.buildDirectory.dir("fastpath/assets"))
}

/** Builds src/main/c for the host, with the JDK's JNI headers, so unit tests run the same code as devices. */
abstract class BuildHostLibrary : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val javaHome: Property<String>

    @get:Input
    abstract val javaVersion: Property<String>

    @get:OutputFile
    abstract val library: RegularFileProperty

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun build() {
        val headers = File(javaHome.get(), "include")
        exec.exec {
            commandLine(
                listOf(
                    "cc", "-std=c11", "-shared", "-fPIC", "-O1", "-Wall", "-Wextra", "-Werror",
                    "-I$headers", "-I$headers/linux", "-o", library.get().asFile.path,
                ) + sources.files.map { it.path }.sorted(),
            )
        }
    }
}

// The build script of the root project gives it to every module's tests.
tasks.register<BuildHostLibrary>("buildHostLibrary") {
    sources.from(fileTree("src/main/c") { include("*.c") })
    javaHome.set(providers.systemProperty("java.home"))
    javaVersion.set(providers.systemProperty("java.version"))
    library.set(layout.buildDirectory.file("host/libpagurus.so"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(buildProot, BuildProot::outputDirectory)
        variant.sources.assets?.addGeneratedSourceDirectory(buildFastPath, BuildFastPath::outputDirectory)
    }
}

// File names in a rootfs are UTF-8; make the test JVM's file name encoding
// match Android's, whatever the build host's locale is.
tasks.withType<Test>().configureEach {
    environment("LC_ALL", "C.UTF-8")
    environment("PAGURUS_TEST_ROOTFS", providers.environmentVariable("PAGURUS_TEST_ROOTFS").getOrElse(""))
}

dependencies {
    // Rootfs archives are .tar.xz (see guest/rootfs/build.sh).
    implementation(libs.commons.compress)
    implementation(libs.xz)
    testImplementation(libs.junit)
    // Android's org.json is a stub in local unit tests.
    testImplementation(libs.org.json)
}
