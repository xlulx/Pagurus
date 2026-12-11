package io.github.xlulx.pagurus.runtime

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.Properties

/**
 * The library makes most file calls itself, which proot lets through without stopping the process, and leaves to proot
 * the calls it cannot answer as proot would (link2symlink's hidden files, changes to files). Where [check] fails for an
 * app version, library and rootfs, plain proot runs.
 */
object FastPath {
    /** Also listed in /etc/ld.so.preload. */
    const val ASSET = "libpagurus-fastpath.so"
    const val GUEST_LIBRARY = "/usr/local/lib/libpagurus-fastpath.so"

    /** The library takes over only under a proot that has it, with the same key. */
    const val PROOT_ENV = "PROOT_FASTPATH"

    /** Read by pagurus-selftest. */
    const val GUEST_CHECK_LOG = "/var/lib/pagurus/fast-path-check"

    /** Files of this owner look like root's, as under proot's -0. */
    data class Ids(val uid: Int, val gid: Int)

    val CHECK_COMMAND = listOf("/usr/bin/stat", "-c", "%u:%g", "/", "/etc/passwd")
    val CHECK_ENV = mapOf("LD_PRELOAD" to GUEST_LIBRARY, "PROOT_FP_STATS" to "1")

    fun key(rootfs: String, binds: List<String>): String =
        sha256(("$rootfs\n" + binds.joinToString("\n")).toByteArray()).take(24)

    fun guestEnv(rootfs: String, binds: List<String>, key: String, ids: Ids): Map<String, String> = linkedMapOf(
        "PROOT_FP_ROOT" to rootfs,
        "PROOT_FP_BINDS" to binds.joinToString("|"),
        "PROOT_FP_KEY" to key,
        "PROOT_FP_FAKE_ID" to "${ids.uid}:${ids.gid}",
        "PROOT_FP_L2S" to "1",
    )

    /** The library must have answered some calls itself: otherwise it did not load, or proot did not let it. */
    fun verdict(finished: Boolean, exitCode: Int, output: String): String? {
        if (!finished) return "the check did not finish"
        val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (exitCode != 0) return "exit $exitCode: ${lines.lastOrNull().orEmpty().take(200)}"
        val (stats, rest) = lines.partition { it.startsWith("fastpath[") }
        // The library says why it stayed off, or went off (with PROOT_FP_STATS).
        stats.firstNotNullOfOrNull { OFF.find(it)?.groupValues?.get(1) }?.let { return "off: ${it.take(200)}" }
        if (rest != listOf("0:0", "0:0")) return "files do not look like root's: ${rest.joinToString(" ").take(200)}"
        val fast = stats.sumOf { STATS.find(it)?.groupValues?.get(1)?.toLongOrNull() ?: 0L }
        return if (fast > 0) null else "the library answered no calls"
    }

    fun checkLog(result: FastPathCheck.Result, output: String): String = buildString {
        append("Pagurus fast path check\n")
        append("result: ${if (result.passed) "passed" else "failed"}\n")
        if (!result.passed) append("reason: ${result.reason}\n")
        append("checked for: ${result.id}\n")
        append("command: ${CHECK_COMMAND.joinToString(" ")} (with ${CHECK_ENV.entries.joinToString(" ")})\n")
        append("output:\n")
        append(output.trimEnd())
        append("\n")
    }

    fun preload(existing: String?, enabled: Boolean): String? {
        val others = existing.orEmpty().lines().filter { it.trim() != GUEST_LIBRARY }.dropLastWhile { it.isBlank() }
        val lines = if (enabled) others + GUEST_LIBRARY else others
        return if (lines.isEmpty()) null else lines.joinToString("\n", postfix = "\n")
    }

    /**
     * Older libraries could not put their libc scan in place under proot's -0 and --link2symlink, and left one or two
     * in /tmp per process.
     */
    fun removeScanLeftovers(rootfs: File): Int =
        File(rootfs, "tmp").listFiles().orEmpty().count {
            SCAN_LEFTOVER.matches(it.name) && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS) && it.delete()
        }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val STATS = Regex("""^fastpath\[\d+] \S+: (\d+) fast""")
    private val SCAN_LEFTOVER = Regex("""^\.droiddeck-svc-v\d+-.+\.part-\d+$""")
    private val OFF = Regex("""^fastpath\[\d+] \S+: (?:.*, then )?off: (.+)$""")
}

/** [id] is what the guest sees in PAGURUS_FASTPATH. */
sealed class FastPathStatus(val id: String) {
    data object Off : FastPathStatus("off")

    /** Plain proot until then. */
    data object Checking : FastPathStatus("checking")

    data object On : FastPathStatus("on")

    data class Failed(val reason: String) : FastPathStatus("failed")
}

class FastPathCheck(private val file: File) {
    data class Result(val id: String, val passed: Boolean, val reason: String = "")

    fun read(): Result? {
        if (!file.isFile) return null
        val props = Properties()
        return try {
            file.inputStream().use { props.load(it) }
            Result(props.getProperty("id") ?: return null, props.getProperty("passed") == "true", props.getProperty("reason").orEmpty())
        } catch (e: Exception) {
            null
        }
    }

    fun resultFor(id: String): Result? = read()?.takeIf { it.id == id }

    fun write(result: Result) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        val props = Properties()
        props["id"] = result.id
        props["passed"] = result.passed.toString()
        props["reason"] = result.reason
        tmp.outputStream().use { props.store(it, null) }
        if (!tmp.renameTo(file)) throw java.io.IOException("cannot write $file")
    }

    fun forget() {
        file.delete()
    }
}
