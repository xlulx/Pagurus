package io.github.xlulx.pagurus.runtime

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * [sharedStorageEnabled] also needs the permission; [fastPathEnabled] applies only where its check passes.
 * [desktopRuntimeDir]: the running desktop's folder, which new terminals get (see [DesktopBridge]), or null.
 */
class LinuxEnvironment(
    private val context: Context,
    private val sharedStorageEnabled: () -> Boolean = { false },
    private val fastPathEnabled: () -> Boolean = { false },
    private val desktopRuntimeDir: () -> File? = { null },
    private val gate: LinuxGate = LinuxGate.shared,
) {
    /** Holds a use of [LinuxGate] until the terminal it starts ends. */
    class Launch(val argv: List<String>, val env: Map<String, String>, val cwd: String, val use: AutoCloseable)

    private val baseDir = baseDir(context)
    val installer = RootfsInstaller(baseDir)

    init {
        val rootfs = installer.rootfsDir
        GuestDns.watch(context.applicationContext) { choice ->
            // While Linux is busy it is written at the next start instead.
            runCatching {
                gate.use {
                    installer.installed() != null && run { GuestFiles.writeResolvConf(rootfs, choice.servers); true }
                }
            }.getOrDefault(false)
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

    /** [desktop]: the running desktop's folder too, as terminals get it. */
    fun command(
        terminal: Boolean = false,
        backend: RuntimeBackend = RuntimeBackend.PROOT,
        user: GuestUser = guestUser(),
        desktop: Boolean = terminal,
    ): ProotCommand {
        val runtimeDir = if (desktop) desktopRuntimeDir() else null
        return ProotCommand(
            proot = File(nativeLibDir, "libproot.so"),
            loader = File(nativeLibDir, "libproot-loader.so"),
            tmpDir = File(context.cacheDir, "proot-tmp").apply { mkdirs() },
            rootfs = installer.rootfsDir,
            user = user,
            binds = (if (terminal) ProotCommand.TERMINAL_BINDS else ProotCommand.DEFAULT_BINDS) +
                ProcFakes.binds(File(baseDir, "proc")) +
                SharedMemory.binds(File(baseDir, "shm")) +
                listOfNotNull(SharedStorage.bind(sharedStorageEnabled(), SharedStorage.granted(context), SharedStorage.directory())) +
                DesktopBridge.binds(runtimeDir),
            guestEnv = ProotCommand.guestEnv(user) + deviceEnv(backend) + DesktopBridge.guestEnv(runtimeDir),
            fastPath = if (backend == RuntimeBackend.PROOT_FASTPATH) FastPath.Ids(Os.getuid(), Os.getgid()) else null,
        )
    }

    fun guestUser(): GuestUser = GuestUser.of(installer.rootfsDir)

    /**
     * Runs once and blocks; [start] and [terminalLaunch] call it too. sudo gets the set-user-ID bit an older app did
     * not keep when unpacking.
     */
    fun setUpUser(): GuestUser = gate.use { setUpUserIn() }

    private fun setUpUserIn(): GuestUser = synchronized(USER_LOCK) {
        val user = guestUser()
        if (user.isRoot) return user
        val rootfs = installer.rootfsDir
        val sudo = File(rootfs, "usr/bin/sudo")
        if (Os.stat(sudo.path).st_mode and SET_USER_ID == 0) Os.chmod(sudo.path, SUDO_MODE)
        // An update brings the image's /etc/passwd, so what it kept goes to the image's home.
        HomeMove.run(rootfs)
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
        beforeReplace: () -> Unit,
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

    // The restore's copy is left only if the app was stopped during one.
    private val leftovers: List<File>
        get() = listOf(File(context.cacheDir, DOWNLOADS), File(context.cacheDir, RESTORE_COPY)) + installer.leftovers()

    fun diskUsage(): DiskUsage = DiskUsage.measure(installer.rootfsDir, leftovers, context.filesDir)

    /** Not while an install runs. */
    fun cleanUp() = leftovers.forEach { FileTrees.deleteRecursively(it) }

    /**
     * [copying] hears the bytes copied so far, and is called while the document's provider is slow to give more: it
     * may throw to stop. A provider that gives nothing for a while fails the install.
     */
    fun installFromDocument(
        uri: Uri,
        expected: Component,
        progress: RootfsArchive.Progress? = null,
        copying: (Long) -> Unit = {},
        beforeReplace: () -> Unit,
    ): RootfsInstaller.Installed {
        val copy = File(context.cacheDir, expected.fileName)
        try {
            var copied = 0L
            val opening = CancellationSignal()
            val input = StalledInput(PROVIDER_IDLE_MS, cancelOpen = opening::cancel, waiting = { copying(copied) }) {
                context.contentResolver.openAssetFileDescriptor(uri, "r", opening)?.createInputStream()
                    ?: throw IOException("cannot open $uri")
            }
            input.use { src ->
                copy.outputStream().use {
                    SpaceKept.copy(src, it, free = { copy.absoluteFile.parentFile!!.usableSpace }) { bytes ->
                        copied = bytes
                        copying(bytes)
                    }
                }
            }
            return installer.install(copy, expected.sha256, expected.version, progress, beforeReplace)
        } finally {
            copy.delete()
        }
    }

    fun backUpHome(uri: Uri, progress: (Long) -> Unit): Long {
        try {
            val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("cannot open $uri")
            return output.use { HomeBackup.backUp(start(HomeBackup.backupCommand(setUpUser().home), mergeErrors = false), it, progress) }
        } catch (e: Exception) {
            // A partial backup would look like a whole one.
            runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
            throw e
        }
    }

    /**
     * Linux stays open while the backup is copied and checked, so a source that is slow or never ends cannot keep it
     * closed; [maintain] closes it only to extract the checked copy. [inLinux] opens a backup kept in Linux itself,
     * without its provider.
     */
    fun restoreHome(
        uri: Uri,
        maintain: () -> LinuxGate.Maintenance,
        inLinux: (Uri) -> InputStream? = { null },
        checking: (Long) -> Unit = {},
        progress: (Long) -> Unit,
    ): Long {
        val opening = CancellationSignal()
        val input = StalledInput(PROVIDER_IDLE_MS, "The backup", cancelOpen = opening::cancel) {
            inLinux(uri)
                ?: context.contentResolver.openAssetFileDescriptor(uri, "r", opening)?.createInputStream()
                ?: throw IOException("cannot open $uri")
        }
        return input.use {
            it.awaitStart()
            val copy = File(context.cacheDir, RESTORE_COPY)
            var during: LinuxGate.Maintenance? = null
            val run = { command: List<String> -> start(command, mergeErrors = false, during) }
            // Root's home may still have to move into it, links too: not between the last check and the extraction.
            val home = { (if (during == null) setUpUser() else setUpUserIn()).home }
            HomeBackup.restore(
                it, copy, installer.rootfsDir, home, run,
                ready = { during = maintain() }, checking = checking, progress = progress,
            )
        }
    }

    /** For changes the app makes to Linux files itself; refused like [start]. */
    fun enter(): AutoCloseable = gate.enter()

    /**
     * Refused with [LinuxGate.BusyException] while maintenance runs, unless it is [during] that maintenance. [holds]: a
     * use the caller took earlier, which keeps maintenance waiting until this has started. [desktop]: for programs that
     * use the running desktop, as terminals can.
     */
    fun start(
        command: List<String>,
        mergeErrors: Boolean = true,
        during: LinuxGate.Maintenance? = null,
        holds: AutoCloseable? = null,
        desktop: Boolean = false,
    ): Process {
        val use = when {
            during != null -> gate.enterDuring(during)
            holds != null -> gate.extend(holds)
            else -> gate.enter()
        }
        try {
            val (argv, env, cwd) = prepare(command, terminal = false, desktop = desktop)
            val builder = ProcessBuilder(argv).redirectErrorStream(mergeErrors).directory(File(cwd))
            builder.environment().apply {
                clear()
                putAll(env)
            }
            return builder.start().also { gate.holdUntilExit(it, use) }
        } catch (e: Throwable) {
            use.close()
            throw e
        }
    }

    /** Refused like [start]; the terminal closes the returned use when it ends. */
    fun terminalLaunch(shell: List<String> = listOf("/bin/bash", "--login")): Launch {
        val use = gate.enter()
        try {
            val (argv, env, cwd) = prepare(shell, terminal = true, desktop = true)
            return Launch(argv, env, cwd, use)
        } catch (e: Throwable) {
            use.close()
            throw e
        }
    }

    private fun prepare(
        command: List<String>,
        terminal: Boolean,
        desktop: Boolean,
    ): Triple<List<String>, Map<String, String>, String> {
        check(installer.installed() != null) { "the Linux environment is not installed" }
        installer.migrate()
        val user = setUpUserIn()
        HardLinks.prepare(installer.rootfsDir)
        GuestDns.install(context) { GuestFiles.writeResolvConf(installer.rootfsDir, it.servers) }
        for (tool in GUEST_TOOLS) {
            context.assets.open(tool).use { GuestFiles.installTool(installer.rootfsDir, tool, it.readBytes()) }
        }
        val proot = command(terminal, fastPathBackend(), user, desktop)
        return Triple(proot.argv(command), proot.hostEnv(System.getenv()), proot.hostCwd.path)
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

    private fun fastPathCheckId(): String? {
        val rootfs = installer.installed() ?: return null
        val library = fastPathLibrary?.let { FastPath.sha256(it).take(16) } ?: "none"
        return "${appVersionCode()}/$library/${rootfs.sha256}"
    }

    /** Plain proot until the check has run in the background. */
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

    /** Uses Linux until both the check's own writes and its process (even one killed after a timeout) end. */
    private fun runFastPathCheck(id: String): FastPathCheck.Result {
        val library = fastPathLibrary ?: return FastPathCheck.Result(id, false, "this build has no fast path library")
        return gate.use {
            // Taken first: once maintenance waits, no new use is given, and the process must not run without one.
            val processUse = gate.enter()
            var held = false
            try {
                runFastPathCheck(id, library) { process ->
                    gate.holdUntilExit(process, processUse)
                    held = true
                }
            } finally {
                if (!held) processUse.close()
            }
        }
    }

    private fun runFastPathCheck(id: String, library: ByteArray, started: (Process) -> Unit): FastPathCheck.Result {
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
            val process = builder.start().also(started)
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
        // How long a document's provider may give nothing before reading it fails.
        private const val PROVIDER_IDLE_MS = 60_000L

        fun baseDir(context: Context): File = File(context.filesDir, "linux")

        /** A rootfs whose version is not a number is never offered as an update. */
        fun updateAvailable(installed: RootfsInstaller.Installed, latest: Component): Boolean {
            val from = installed.version.toIntOrNull() ?: return false
            val to = latest.version.toIntOrNull() ?: return false
            return to > from && latest.sha256 != installed.sha256
        }

        private const val DOWNLOADS = "downloads"
        private const val RESTORE_COPY = "restore.tar.gz"

        private val GUEST_TOOLS = listOf("pagurus-bench", "pagurus-desktop", "pagurus-input", "pagurus-selftest")

        private const val CHECK_SECONDS = 30L

        private const val SET_USER_ID = 0b100_000_000_000
        private const val SUDO_MODE = 0b100_111_101_101

        private val USER_LOCK = Any()

        /** One check at a time, whichever [LinuxEnvironment] asks. */
        private val CHECK_LOCK = Any()
        private val checking = AtomicBoolean(false)
    }

    fun dns(): GuestDns.Choice = GuestDns.servers(context)
}
