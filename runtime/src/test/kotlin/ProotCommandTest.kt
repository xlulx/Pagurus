package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ProotCommandTest {
    @get:Rule val tmp = TemporaryFolder()

    private val command = ProotCommand(
        proot = File("/lib/libproot.so"),
        loader = File("/lib/libproot-loader.so"),
        tmpDir = File("/cache/proot-tmp"),
        rootfs = File("/data/linux/rootfs"),
    )

    @Test
    fun `argv runs proot as fake root in the rootfs, then the command in a clean env`() {
        val argv = command.argv(listOf("/bin/bash", "-c", "true"))

        assertEquals("/lib/libproot.so", argv.first())
        assertTrue(argv.containsAll(listOf("--kill-on-exit", "--link2symlink", "-0")))
        assertEquals("/data/linux/rootfs", argv[argv.indexOf("-r") + 1])
        assertEquals("/root", argv[argv.indexOf("-w") + 1])
        val env = argv.indexOf("/usr/bin/env")
        assertEquals("-i", argv[env + 1])
        assertTrue(argv.subList(env, argv.size).contains("HOME=/root"))
        assertEquals(ProotCommand.UMASK_WRAPPER + listOf("/bin/bash", "-c", "true"), argv.takeLast(7))
    }

    @Test
    fun `as a user, the command runs through runuser in that user's home`() {
        val argv = command.copy(user = GuestUser.PAGURUS, cwd = GuestUser.PAGURUS.home, guestEnv = ProotCommand.guestEnv(GuestUser.PAGURUS))
            .argv(listOf("/bin/bash", "--login"))

        assertTrue(argv.contains("-0"))
        assertEquals("/home/pagurus", argv[argv.indexOf("-w") + 1])
        val env = argv.subList(argv.indexOf("/usr/bin/env"), argv.size)
        assertTrue(env.containsAll(listOf("HOME=/home/pagurus", "USER=pagurus", "LOGNAME=pagurus")))
        assertTrue(env.any { it.startsWith("PATH=/home/pagurus/.local/bin:") })
        assertEquals(ProotCommand.UMASK_WRAPPER + listOf(ProotCommand.RUNUSER, "-u", "pagurus", "--", "/bin/bash", "--login"), argv.takeLast(10))
    }

    @Test
    fun `a user command starts in the user's home by default`() {
        val user = ProotCommand(File("/p"), File("/l"), File("/t"), File("/r"), user = GuestUser.PAGURUS)
        assertEquals("/home/pagurus", user.cwd)
        assertEquals("/home/pagurus", user.guestEnv["HOME"])
    }

    @Test
    fun `proot starts in the working directory's host path, or the rootfs when it is missing`() {
        val rootfs = tmp.newFolder("cwd-rootfs")
        val home = File(rootfs, "home/pagurus").apply { mkdirs() }
        val user = ProotCommand(File("/p"), File("/l"), File("/t"), rootfs, user = GuestUser.PAGURUS)
        assertEquals(home, user.hostCwd)
        assertEquals(rootfs, user.copy(cwd = "/root").hostCwd)
    }

    @Test
    fun `the command runs with umask 022 and its arguments unchanged`() {
        val process = ProcessBuilder(ProotCommand.UMASK_WRAPPER + listOf("/bin/sh", "-c", "umask; printf '%s|' \"\$@\"", "x", "a b", "\$HOME", "")).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor())
        assertEquals("0022\na b|\$HOME||", output)
    }

    @Test
    fun `every bind comes after -b and before the guest command`() {
        val argv = command.argv(listOf("true"))
        val env = argv.indexOf("/usr/bin/env")
        for (bind in ProotCommand.DEFAULT_BINDS) {
            val i = argv.indexOf(bind)
            assertTrue(bind, i in 1 until env)
            assertEquals("-b", argv[i - 1])
        }
    }

    @Test
    fun `stdio binds are only in the terminal set`() {
        val stdio = listOf("/proc/self/fd/0:/dev/stdin", "/proc/self/fd/1:/dev/stdout", "/proc/self/fd/2:/dev/stderr")
        assertTrue(stdio.none { it in ProotCommand.DEFAULT_BINDS })
        assertTrue(ProotCommand.TERMINAL_BINDS.containsAll(stdio + ProotCommand.DEFAULT_BINDS))
        assertFalse(command.argv(listOf("true")).contains("/proc/self/fd/0:/dev/stdin"))
    }

    @Test
    fun `hostEnv points proot at its loader and drops preload variables`() {
        val env = command.hostEnv(mapOf("LD_PRELOAD" to "/x.so", "LD_LIBRARY_PATH" to "/x", "ANDROID_ROOT" to "/system"))
        assertEquals("/lib/libproot-loader.so", env["PROOT_LOADER"])
        assertEquals("/cache/proot-tmp", env["PROOT_TMP_DIR"])
        assertEquals("/data/linux/rootfs/.l2s", env["PROOT_L2S_DIR"])
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertFalse(env.containsKey("LD_LIBRARY_PATH"))
        assertEquals("/system", env["ANDROID_ROOT"])
    }

    @Test
    fun `resolvConf lists servers, keeps zone ids and falls back when empty`() {
        assertEquals("nameserver 10.0.0.1\nnameserver fe80::1%7\noptions timeout:2\n", GuestFiles.resolvConf(listOf("10.0.0.1", "fe80::1%7", "10.0.0.1")))
        assertEquals("nameserver 1.1.1.1\nnameserver 8.8.8.8\noptions timeout:2\n", GuestFiles.resolvConf(emptyList()))
    }

    @Test
    fun `installTool writes an executable once and replaces symlinks`() {
        val rootfs = tmp.newFolder("rootfs2")
        val outside = tmp.newFile("outside2")
        File(rootfs, "usr/local/bin").mkdirs()
        Files.createSymbolicLink(File(rootfs, "usr/local/bin/tool").toPath(), outside.toPath())

        GuestFiles.installTool(rootfs, "tool", "#!/bin/sh\n".toByteArray())

        val tool = File(rootfs, "usr/local/bin/tool")
        assertEquals("", outside.readText())
        assertTrue(tool.canExecute())
        assertEquals("#!/bin/sh\n", tool.readText())
    }

    @Test
    fun `writeResolvConf replaces a symlink instead of writing through it`() {
        val rootfs = tmp.newFolder("rootfs")
        val outside = tmp.newFile("outside")
        File(rootfs, "etc").mkdirs()
        Files.createSymbolicLink(File(rootfs, "etc/resolv.conf").toPath(), outside.toPath())

        GuestFiles.writeResolvConf(rootfs, listOf("9.9.9.9"))

        assertEquals("", outside.readText())
        assertFalse(Files.isSymbolicLink(File(rootfs, "etc/resolv.conf").toPath()))
        assertEquals("nameserver 9.9.9.9\noptions timeout:2\n", File(rootfs, "etc/resolv.conf").readText())
        assertFalse(File(rootfs, "etc/resolv.conf.pagurus").exists())
    }

    @Test
    fun `files are installed where links lead in Linux, never out of it`() {
        val rootfs = tmp.newFolder("rootfs3")
        val outside = tmp.newFolder("outside3")
        fun link(path: String, target: String) = File(rootfs, path).let {
            it.parentFile!!.mkdirs()
            Files.createSymbolicLink(it.toPath(), java.nio.file.Paths.get(target))
            it
        }
        // The name the temporary file once had.
        val kept = File(outside, "kept").apply { writeText("kept") }
        link("etc/resolv.conf.pagurus", kept.path)
        GuestFiles.writeResolvConf(rootfs, listOf("9.9.9.9"))
        assertEquals("nameserver 9.9.9.9\noptions timeout:2\n", File(rootfs, "etc/resolv.conf").readText())
        assertEquals("rw-r--r--", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(File(rootfs, "etc/resolv.conf").toPath())))

        val local = link("usr/local", outside.path)
        assertThrows(java.io.IOException::class.java) { GuestFiles.installTool(rootfs, "tool", ByteArray(1)) }
        local.delete()
        link("usr/local", "/opt/local")
        File(rootfs, "opt/local").mkdirs()
        GuestFiles.installTool(rootfs, "tool", ByteArray(1))
        assertTrue(File(rootfs, "opt/local/bin/tool").canExecute())

        File(rootfs, "etc").deleteRecursively()
        link("etc", outside.path)
        assertThrows(java.io.IOException::class.java) { GuestFiles.writePreload(rootfs, enabled = true) }
        assertThrows(java.io.IOException::class.java) { GuestFiles.writeResolvConf(rootfs, emptyList()) }
        assertEquals(listOf("kept"), outside.list()!!.toList())
        assertEquals("kept", kept.readText())
    }
}
