package io.github.xlulx.pagurus.runtime

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** [sharedStorageEnabled] also needs the permission; [fastPathEnabled] applies only where its check passes. */
class LinuxEnvironment(
    private val context: Context,
    private val sharedStorageEnabled: () -> Boolean = { false },
    private val fastPathEnabled: () -> Boolean = { false },
) {
    data class Launch(val argv: List<String>, val env: Map<String, String>, val cwd: String)

    private val baseDir = baseDir(context)
    val installer = RootfsInstaller(baseDir)

    init {
        val rootfs = installer.rootfsDir
        GuestDns.watch(context.applicationContext) { choice ->
            if (installer.installed() != null) runCatching { GuestFiles.writeResolvConf(rootfs, choice.servers) }
        }
    }
    private val fastPathCheck = FastPathCheck(File(baseDir, "fastpath.properties"))

    private val fastPathLibrary: ByteArray? by lazy {
        try {
            context.assets.open(FastPath.ASSET).use { it.readBytes() }
        } catch (e: IOException) {
            null
        }
    }

    /** Read when proot starts, not when this is created (it can be unset in tests). */
    private val nativeLibDir: File get() = File(context.applicationInfo.nativeLibraryDir)

    /** [terminal] adds the /dev/std* binds. */
    fun command(
        terminal: Boolean = false,
        backend: RuntimeBackend = RuntimeBackend.PROOT,
        user: GuestUser = guestUser(),
    ): ProotCommand = ProotCommand(
        proot = File(nativeLibDir, "libproot.so"),
        loader = File(nativeLibDir, "libproot-loader.so"),
        tmpDir = File(context.cacheDir, "proot-tmp").apply { mkdirs() },
        rootfs = installer.rootfsDir,
        user = user,
        binds = (if (terminal) ProotCommand.TERMINAL_BINDS else ProotCommand.DEFAULT_BINDS) +
            ProcFakes.binds(File(baseDir, "proc")) +
            listOfNotNull(SharedStorage.bind(sharedStorageEnabled(), SharedStorage.granted(context), SharedStorage.directory())),
        guestEnv = ProotCommand.guestEnv(user) + deviceEnv(backend),
        fastPath = if (backend == RuntimeBackend.PROOT_FASTPATH) FastPath.Ids(Os.getuid(), Os.getgid()) else null,
    )

    /** Who terminals and the agent run as: the user of rootfs 4 and later, root in older ones. */
    fun guestUser(): GuestUser = GuestUser.of(installer.rootfsDir)

    /**
     * Gets the rootfs's user ready, once: root's home moves into the user's ([HomeMove]), and sudo gets the
     * set-user-ID bit an older app did not keep when unpacking. Blocking; [start] and [terminalLaunch] call it too.
     */
    fun setUpUser(): GuestUser = synchronized(USER_LOCK) {
        val user = guestUser()
        if (user.isRoot) return user
        val rootfs = installer.rootfsDir
        val sudo = File(rootfs, "usr/bin/sudo")
        if (Os.stat(sudo.path).st_mode and SET_USER_ID == 0) Os.chmod(sudo.path, SUDO_MODE)
        HomeMove.run(rootfs, user)
        return user
    }

    fun sharedStorageAvailable(): Boolean = sharedStorageEnabled() && SharedStorage.granted(context)

    private fun deviceEnv(backend: RuntimeBackend): Map<String, String> = mapOf(
        "PAGURUS_BACKEND" to backend.id,
        "PAGURUS_FASTPATH" to fastPathStatus().id,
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

    /** From the catalog when it can be read, otherwise the one this app was built with. */
    fun rootfsComponent(): Component = latestRootfs() ?: ComponentCatalog.BUILT_IN_ROOTFS

    fun latestRootfs(): Component? = try {
        ComponentCatalog.fetch(appVersionCode())["rootfs"]
    } catch (e: Exception) {
        null
    }

    fun downloadAndInstall(
        rootfs: Component,
        download: Downloader.Progress? = null,
        unpack: RootfsArchive.Progress? = null,
        beforeReplace: () -> Unit = {},
    ): RootfsInstaller.Installed {
        val file = File(File(context.cacheDir, DOWNLOADS), rootfs.fileName)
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

    private val leftovers: List<File> get() = listOf(File(context.cacheDir, DOWNLOADS)) + installer.leftovers()

    fun diskUsage(): DiskUsage = DiskUsage.measure(installer.rootfsDir, leftovers, context.filesDir)

    /** Interrupted downloads and installs. Not while an install runs. */
    fun cleanUp() = leftovers.forEach { FileTrees.deleteRecursively(it) }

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

    /** Backs up the guest user's home folder into the document at [uri] ([HomeBackup]). Returns the bytes written. */
    fun backUpHome(uri: Uri, progress: (Long) -> Unit): Long {
        try {
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            return output.use { HomeBackup.backUp(start(HomeBackup.BACKUP_COMMAND, mergeErrors = false), it, progress) }
        } catch (e: Exception) {
            // A partial backup would look like a whole one.
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            throw e
        }
    }

    /** Restores the backup at [uri] into the guest user's home folder ([HomeBackup]). Returns the bytes read. */
    fun restoreHome(uri: Uri, progress: (Long) -> Unit): Long {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot open $uri")
        return input.use { HomeBackup.restore(start(HomeBackup.RESTORE_COMMAND, mergeErrors = false), it, progress) }
    }

    /** [mergeErrors]: stderr into stdout, for commands whose output is only read. */
    fun start(command: List<String>, mergeErrors: Boolean = true): Process {
        val launch = prepare(command, terminal = false)
        val builder = ProcessBuilder(launch.argv).redirectErrorStream(mergeErrors).directory(File(launch.cwd))
        val env = builder.environment()
        env.clear()
        env.putAll(launch.env)
        return builder.start()
    }

    fun terminalLaunch(shell: List<String> = listOf("/bin/bash", "--login")): Launch =
        prepare(shell, terminal = true)

    private fun prepare(command: List<String>, terminal: Boolean): Launch {
        check(installer.installed() != null) { "the Linux environment is not installed" }
        installer.migrate()
        val user = setUpUser()
        HardLinks.prepare(installer.rootfsDir)
        GuestFiles.writeResolvConf(installer.rootfsDir, dns().servers)
        for (tool in GUEST_TOOLS) {
            context.assets.open(tool).use { GuestFiles.installTool(installer.rootfsDir, tool, it.readBytes()) }
        }
        val proot = command(terminal, fastPathBackend(), user)
        return Launch(proot.argv(command), proot.hostEnv(System.getenv()), proot.hostCwd.path)
    }

    fun fastPathStatus(): FastPathStatus {
        if (!fastPathEnabled()) return FastPathStatus.Off
        val result = fastPathCheckId()?.let(fastPathCheck::resultFor) ?: return FastPathStatus.Checking
        return status(result)
    }

    fun checkFastPath(): FastPathStatus = synchronized(CHECK_LOCK) {
        if (!fastPathEnabled()) return FastPathStatus.Off
        val id = fastPathCheckId() ?: return FastPathStatus.Failed("the Linux environment is not installed")
        val result = fastPathCheck.resultFor(id) ?: runFastPathCheck(id).also(fastPathCheck::write)
        status(result)
    }

    fun recheckFastPath() = synchronized(CHECK_LOCK) { fastPathCheck.forget() }

    private fun status(result: FastPathCheck.Result) =
        if (result.passed) FastPathStatus.On else FastPathStatus.Failed(result.reason)

    /** The check holds for this app version, library and rootfs. */
    private fun fastPathCheckId(): String? {
        val rootfs = installer.installed() ?: return null
        val library = fastPathLibrary?.let { FastPath.sha256(it).take(16) } ?: "none"
        return "${appVersionCode()}/$library/${rootfs.sha256}"
    }

    /**
     * The backend for a new process: the fast path once its check passed. Until the check has run, plain proot,
     * and the check runs in the background. Keeps the library and /etc/ld.so.preload in step.
     */
    private fun fastPathBackend(): RuntimeBackend {
        val rootfs = installer.rootfsDir
        val id = fastPathCheckId()
        val result = id?.takeIf { fastPathEnabled() }?.let(fastPathCheck::resultFor)
        val library = fastPathLibrary
        val use = result?.passed == true && library != null
        if (use) GuestFiles.writeFile(rootfs, FastPath.GUEST_LIBRARY, library!!)
        GuestFiles.writePreload(rootfs, use)
        if (id != null && fastPathEnabled() && result == null && checking.compareAndSet(false, true)) {
            Thread({
                try {
                    checkFastPath()
                } catch (e: Exception) {
                    // Not recorded: it runs again with the next process.
                } finally {
                    checking.set(false)
                }
            }, "fast-path-check").apply { isDaemon = true }.start()
        }
        return if (use) RuntimeBackend.PROOT_FASTPATH else RuntimeBackend.PROOT
    }

    private fun runFastPathCheck(id: String): FastPathCheck.Result {
        val library = fastPathLibrary ?: return FastPathCheck.Result(id, false, "this build has no fast path library")
        GuestFiles.writeFile(installer.rootfsDir, FastPath.GUEST_LIBRARY, library)
        // As root: what it checks does not depend on the user, and it writes the result outside the home.
        val proot = command(backend = RuntimeBackend.PROOT_FASTPATH, user = GuestUser.ROOT).let { it.copy(guestEnv = it.guestEnv + FastPath.CHECK_ENV) }
        if (proot.backend != RuntimeBackend.PROOT_FASTPATH) return FastPathCheck.Result(id, false, "a bind path has '|' in it")
        val output = File(context.cacheDir, "fast-path-check.txt")
        val builder = ProcessBuilder(proot.argv(FastPath.CHECK_COMMAND)).redirectErrorStream(true).redirectOutput(output)
            .directory(proot.hostCwd)
        builder.environment().apply {
            clear()
            putAll(proot.hostEnv(System.getenv()))
        }
        try {
            val process = builder.start()
            val finished = process.waitFor(CHECK_SECONDS, TimeUnit.SECONDS)
            if (!finished) process.destroyForcibly()
            val text = output.readText()
            val verdict = FastPath.verdict(finished, if (finished) process.exitValue() else -1, text)
            val result = FastPathCheck.Result(id, verdict == null, verdict.orEmpty())
            GuestFiles.writeFile(installer.rootfsDir, FastPath.GUEST_CHECK_LOG, FastPath.checkLog(result, text).toByteArray())
            // Here so that it runs once per app version, as the check does.
            FastPath.removeScanLeftovers(installer.rootfsDir)
            return result
        } finally {
            output.delete()
        }
    }

    companion object {
        /** Where the rootfs and the app's records of it live. */
        fun baseDir(context: Context): File = File(context.filesDir, "linux")

        /** Versions are numbers; a rootfs whose version is not one is never offered as an update. */
        fun updateAvailable(installed: RootfsInstaller.Installed, latest: Component): Boolean {
            val from = installed.version.toIntOrNull() ?: return false
            val to = latest.version.toIntOrNull() ?: return false
            return to > from && latest.sha256 != installed.sha256
        }

        private const val DOWNLOADS = "downloads"

        private val GUEST_TOOLS = listOf("pagurus-bench", "pagurus-selftest")

        private const val CHECK_SECONDS = 30L

        private const val SET_USER_ID = 0b100_000_000_000
        private const val SUDO_MODE = 0b100_111_101_101

        private val USER_LOCK = Any()

        /** One check at a time, whichever [LinuxEnvironment] asks. */
        private val CHECK_LOCK = Any()
        private val checking = AtomicBoolean(false)
    }

    /** The DNS servers the guest gets, and why. */
    fun dns(): GuestDns.Choice = GuestDns.servers(context)
}
