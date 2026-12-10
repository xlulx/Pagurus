package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class FastPathTest {
    @get:Rule val tmp = TemporaryFolder()

    private val ids = FastPath.Ids(10123, 10123)
    private val rootfs = File("/data/linux/rootfs")

    private fun command(binds: List<String> = ProotCommand.DEFAULT_BINDS, fastPath: FastPath.Ids? = ids) = ProotCommand(
        proot = File("/lib/libproot.so"),
        loader = File("/lib/libproot-loader.so"),
        tmpDir = File("/cache/proot-tmp"),
        rootfs = rootfs,
        binds = binds,
        fastPath = fastPath,
    )

    private fun guestEnv(argv: List<String>): Map<String, String> {
        val env = argv.indexOf("/usr/bin/env")
        val wrapper = argv.indexOf(ProotCommand.UMASK_WRAPPER.first())
        return argv.subList(env + 2, wrapper).associate { it.substringBefore('=') to it.substringAfter('=') }
    }

    @Test
    fun `without the fast path the guest and proot get none of its variables`() {
        val proot = command(fastPath = null)
        assertEquals(RuntimeBackend.PROOT, proot.backend)
        assertTrue(guestEnv(proot.argv(listOf("true"))).keys.none { it.startsWith("PROOT_FP_") })
        assertFalse(proot.hostEnv(mapOf(FastPath.PROOT_ENV to "stale")).containsKey(FastPath.PROOT_ENV))
    }

    @Test
    fun `with the fast path the guest gets proot's rootfs, binds and key, and the fake root's settings`() {
        val proot = command()
        assertEquals(RuntimeBackend.PROOT_FASTPATH, proot.backend)
        val env = guestEnv(proot.argv(listOf("true")))
        assertEquals("/data/linux/rootfs", env["PROOT_FP_ROOT"])
        assertEquals(ProotCommand.DEFAULT_BINDS.joinToString("|"), env["PROOT_FP_BINDS"])
        assertEquals("10123:10123", env["PROOT_FP_FAKE_ID"])
        assertEquals("1", env["PROOT_FP_L2S"])
        assertEquals(proot.hostEnv(emptyMap())[FastPath.PROOT_ENV], env["PROOT_FP_KEY"])
        assertEquals(24, env["PROOT_FP_KEY"]?.length)
    }

    @Test
    fun `the key follows the rootfs and the binds`() {
        val key = FastPath.key("/r", listOf("/dev"))
        assertEquals(key, FastPath.key("/r", listOf("/dev")))
        assertNotEquals(key, FastPath.key("/r", listOf("/dev", "/sdcard")))
        assertNotEquals(key, FastPath.key("/s", listOf("/dev")))
    }

    @Test
    fun `a bind with a bar in it turns the fast path off`() {
        val proot = command(binds = ProotCommand.DEFAULT_BINDS + "/a|b:/c")
        assertEquals(RuntimeBackend.PROOT, proot.backend)
        assertTrue(guestEnv(proot.argv(listOf("true"))).keys.none { it.startsWith("PROOT_FP_") })
        assertFalse(proot.hostEnv(emptyMap()).containsKey(FastPath.PROOT_ENV))
    }

    @Test
    fun `the check passes when both paths look like root's and the library answered calls`() {
        val output = "0:0\n0:0\nfastpath[42] stat: 17 fast, 3 to proot\n"
        assertNull(FastPath.verdict(true, 0, output))
    }

    @Test
    fun `the check fails on a timeout, an error, other owners or no fast calls`() {
        assertEquals("the check did not finish", FastPath.verdict(false, -1, ""))
        assertEquals(
            "exit 127: ERROR: ld.so: object cannot be preloaded",
            FastPath.verdict(true, 127, "ERROR: ld.so: object cannot be preloaded\n"),
        )
        assertEquals(
            "files do not look like root's: 10123:10123 0:0",
            FastPath.verdict(true, 0, "10123:10123\n0:0\nfastpath[1] stat: 5 fast, 0 to proot\n"),
        )
        assertEquals("the library answered no calls", FastPath.verdict(true, 0, "0:0\n0:0\nfastpath[1] stat: 0 fast, 9 to proot\n"))
        assertEquals("the library answered no calls", FastPath.verdict(true, 0, "0:0\n0:0\n"))
    }

    @Test
    fun `the check reports why the library stayed off or went off`() {
        assertEquals(
            "off: the tracer has no matching PROOT_FASTPATH",
            FastPath.verdict(true, 0, "fastpath[7] stat: off: the tracer has no matching PROOT_FASTPATH\n0:0\n0:0\n"),
        )
        assertEquals(
            "off: proot refused a trampoline call",
            FastPath.verdict(true, 0, "0:0\n0:0\nfastpath[7] stat: 2 fast, 9 to proot, then off: proot refused a trampoline call\n"),
        )
    }

    @Test
    fun `the check's log has the result, the reason and the output`() {
        val log = FastPath.checkLog(FastPathCheck.Result("5/abc/def", false, "off: not traced"), "fastpath[7] stat: off: not traced\n0:0\n")
        assertTrue(log, log.startsWith("Pagurus fast path check\nresult: failed\nreason: off: not traced\nchecked for: 5/abc/def\n"))
        assertTrue(log, log.endsWith("output:\nfastpath[7] stat: off: not traced\n0:0\n"))
        assertFalse(FastPath.checkLog(FastPathCheck.Result("1", true), "").contains("reason:"))
    }

    @Test
    fun `ld so preload gets the library's line, and loses only it`() {
        val line = FastPath.GUEST_LIBRARY
        assertEquals("$line\n", FastPath.preload(null, true))
        assertNull(FastPath.preload(null, false))
        assertNull(FastPath.preload("$line\n", false))
        assertEquals("/usr/lib/mine.so\n$line\n", FastPath.preload("/usr/lib/mine.so\n", true))
        assertEquals("/usr/lib/mine.so\n$line\n", FastPath.preload("/usr/lib/mine.so\n$line\n", true))
        assertEquals("# mine\n/usr/lib/mine.so\n", FastPath.preload("# mine\n$line\n/usr/lib/mine.so\n", false))
    }

    @Test
    fun `writePreload writes, keeps and removes the file, and replaces a symlink`() {
        val root = tmp.newFolder("rootfs")
        val preload = File(root, "etc/ld.so.preload")
        File(root, "etc").mkdirs()
        GuestFiles.writePreload(root, enabled = false)
        assertFalse(preload.exists())

        val outside = tmp.newFile("outside")
        Files.createSymbolicLink(preload.toPath(), outside.toPath())
        GuestFiles.writePreload(root, enabled = true)
        assertEquals("", outside.readText())
        assertFalse(Files.isSymbolicLink(preload.toPath()))
        assertEquals("${FastPath.GUEST_LIBRARY}\n", preload.readText())

        GuestFiles.writePreload(root, enabled = false)
        assertFalse(preload.exists())
    }

    @Test
    fun `writeFile puts the library at its guest path, readable by all`() {
        val root = tmp.newFolder("rootfs")
        GuestFiles.writeFile(root, FastPath.GUEST_LIBRARY, byteArrayOf(1, 2, 3))
        val library = File(root, FastPath.GUEST_LIBRARY.removePrefix("/"))
        assertTrue(library.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
        assertFalse(library.canExecute())
    }

    @Test
    fun `the check's result is kept for its id only, and can be forgotten`() {
        val check = FastPathCheck(File(tmp.root, "linux/fastpath.properties"))
        assertNull(check.read())
        check.write(FastPathCheck.Result("5/abc/def", passed = false, reason = "exit 1: no"))
        assertEquals(FastPathCheck.Result("5/abc/def", false, "exit 1: no"), check.resultFor("5/abc/def"))
        assertNull(check.resultFor("6/abc/def"))
        check.write(FastPathCheck.Result("6/abc/def", passed = true))
        assertEquals(true, check.resultFor("6/abc/def")?.passed)
        check.forget()
        assertNull(check.read())
    }

    @Test
    fun `removeScanLeftovers removes only the scan's temporary files in the guest's tmp`() {
        val root = tmp.newFolder("rootfs")
        val guestTmp = File(root, "tmp").apply { mkdirs() }
        val leftovers = listOf(".droiddeck-svc-v3-0-ab12.part-123", ".droiddeck-svc-v3-34-cd.part-9")
        leftovers.forEach { File(guestTmp, it).writeText("x") }
        val kept = listOf(".droiddeck-svc-v3-0-ab12", "notes.part-12", ".droiddeck-svc-v3-0-ab12.part-x")
        kept.forEach { File(guestTmp, it).writeText("x") }
        File(guestTmp, ".droiddeck-svc-v3-0-dir.part-1").mkdir()
        val target = File(tmp.root, "outside").apply { writeText("x") }
        Files.createSymbolicLink(File(guestTmp, ".droiddeck-svc-v3-0-link.part-2").toPath(), target.toPath())

        assertEquals(2, FastPath.removeScanLeftovers(root))
        assertEquals(
            (kept + ".droiddeck-svc-v3-0-dir.part-1" + ".droiddeck-svc-v3-0-link.part-2").sorted(),
            guestTmp.list()!!.sorted(),
        )
        assertTrue(target.exists())
        assertEquals(0, FastPath.removeScanLeftovers(tmp.newFolder("empty")))
    }
}
