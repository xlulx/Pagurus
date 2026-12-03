package io.github.xlulx.pagurus.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import java.io.File
import java.io.IOException

/**
 * The app's Linux environment: where it lives, installing it, starting processes in it. [sharedStorageEnabled]: the
 * user's choice to have shared storage at /sdcard (it also needs the permission).
 */
class LinuxEnvironment(private val context: Context, private val sharedStorageEnabled: () -> Boolean = { false }) {
    /** A command line and the environment to start it with, e.g. in a PTY. */
    data class Launch(val argv: List<String>, val env: Map<String, String>, val cwd: String)

    private val baseDir = File(context.filesDir, "linux")
    val installer = RootfsInstaller(baseDir)

    /** Read when proot starts, not when this is created (it can be unset in tests). */
    private val nativeLibDir: File get() = File(context.applicationInfo.nativeLibraryDir)

    /** The proot command for this device; [terminal] adds the /dev/std* binds. */
    fun command(terminal: Boolean = false): ProotCommand = ProotCommand(
        proot = File(nativeLibDir, "libproot.so"),
        loader = File(nativeLibDir, "libproot-loader.so"),
        tmpDir = File(context.cacheDir, "proot-tmp").apply { mkdirs() },
        rootfs = installer.rootfsDir,
        binds = (if (terminal) ProotCommand.TERMINAL_BINDS else ProotCommand.DEFAULT_BINDS) +
            ProcFakes.binds(File(baseDir, "proc")) +
            listOfNotNull(SharedStorage.bind(sharedStorageEnabled(), SharedStorage.granted(context), SharedStorage.directory())),
        guestEnv = ProotCommand.DEFAULT_GUEST_ENV + deviceEnv(),
    )

    /** Whether new processes see shared storage at /sdcard. */
    fun sharedStorageAvailable(): Boolean = sharedStorageEnabled() && SharedStorage.granted(context)

    /** What tools in the guest (e.g. pagurus-bench, pagurus-selftest) may report about the device. */
    private fun deviceEnv(): Map<String, String> = mapOf(
        "PAGURUS_BACKEND" to "proot",
        "PAGURUS_DEVICE" to "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
        "PAGURUS_ANDROID" to "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
        "PAGURUS_APP_VERSION" to appVersion(),
    )

    private fun appVersionCode(): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
    } catch (e: Exception) {
        1
    }

    private fun appVersion(): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
    } catch (e: Exception) {
        "unknown"
    }

    /**
     * The rootfs to install: from the components catalog when it can be read, otherwise the one this app was
     * built with.
     */
    fun rootfsComponent(): Component = latestRootfs() ?: ComponentCatalog.BUILT_IN_ROOTFS

    /** The catalog's rootfs for this app, or null when the catalog cannot be read. Blocking. */
    fun latestRootfs(): Component? = try {
        ComponentCatalog.fetch(appVersionCode())["rootfs"]
    } catch (e: Exception) {
        null
    }

    /**
     * Downloads [rootfs] (resuming an earlier partial download) and installs it; see [RootfsInstaller.install] for
     * [beforeReplace].
     */
    fun downloadAndInstall(
        rootfs: Component,
        download: Downloader.Progress? = null,
        unpack: RootfsArchive.Progress? = null,
        beforeReplace: () -> Unit = {},
    ): RootfsInstaller.Installed {
        val file = File(File(context.cacheDir, "downloads"), rootfs.fileName)
        Downloader.download(rootfs.url, file, rootfs.size, download)
        try {
            return installer.install(file, rootfs.sha256, rootfs.version, unpack, beforeReplace)
        } catch (e: RootfsInstaller.ChecksumMismatchException) {
            // Do not resume from a corrupt file next time.
            file.delete()
            throw e
        } finally {
            if (installer.installed()?.sha256 == rootfs.sha256) file.delete()
        }
    }

    /** Installs the rootfs from a document the user picked (e.g. the release asset downloaded in a browser). */
    fun installFromDocument(
        uri: Uri,
        expected: Component,
        progress: RootfsArchive.Progress? = null,
        beforeReplace: () -> Unit = {},
    ): RootfsInstaller.Installed {
        val copy = File(context.cacheDir, expected.fileName)
        try {
            val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
            input.use { src -> copy.outputStream().use { src.copyTo(it, 1 shl 16) } }
            return installer.install(copy, expected.sha256, expected.version, progress, beforeReplace)
        } finally {
            copy.delete()
        }
    }

    /** Starts [command] in the rootfs with stdout and stderr merged into a pipe. */
    fun start(command: List<String>): Process {
        val launch = prepare(command, terminal = false)
        val builder = ProcessBuilder(launch.argv).redirectErrorStream(true)
        val env = builder.environment()
        env.clear()
        env.putAll(launch.env)
        return builder.start()
    }

    /** What a terminal tab runs: a login shell in /root, for a PTY. */
    fun terminalLaunch(shell: List<String> = listOf("/bin/bash", "--login")): Launch =
        prepare(shell, terminal = true)

    private fun prepare(command: List<String>, terminal: Boolean): Launch {
        check(installer.installed() != null) { "the Linux environment is not installed" }
        installer.migrate()
        GuestFiles.writeResolvConf(installer.rootfsDir, dnsServers())
        for (tool in GUEST_TOOLS) {
            context.assets.open(tool).use { GuestFiles.installTool(installer.rootfsDir, tool, it.readBytes()) }
        }
        val proot = command(terminal)
        return Launch(proot.argv(command), proot.hostEnv(System.getenv()), installer.rootfsDir.path)
    }

    companion object {
        /**
         * Whether [latest] from the catalog is a newer rootfs than [installed]. Versions are numbers; a rootfs
         * whose version is not one is never offered as an update.
         */
        fun updateAvailable(installed: RootfsInstaller.Installed, latest: Component): Boolean {
            val from = installed.version.toIntOrNull() ?: return false
            val to = latest.version.toIntOrNull() ?: return false
            return to > from && latest.sha256 != installed.sha256
        }

        /** Scripts from bench/guest, packaged as assets. */
        private val GUEST_TOOLS = listOf("pagurus-bench", "pagurus-selftest")
    }

    private fun dnsServers(): List<String> {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val network = manager.activeNetwork ?: return emptyList()
        val properties = manager.getLinkProperties(network) ?: return emptyList()
        return properties.dnsServers.mapNotNull { it.hostAddress }
    }
}
