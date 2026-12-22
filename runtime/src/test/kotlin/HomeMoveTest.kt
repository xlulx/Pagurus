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
import java.nio.file.Paths

class HomeMoveTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rootfs by lazy { tmp.newFolder("rootfs") }
    private val root by lazy { File(rootfs, "root") }
    private val home by lazy { File(rootfs, "home/pagurus") }

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    private fun link(file: File, target: String) {
        file.parentFile!!.mkdirs()
        Files.createSymbolicLink(file.toPath(), Paths.get(target))
    }

    private fun target(file: File) = Files.readSymbolicLink(file.toPath()).toString()

    @Test
    fun `root's home moves, but the user's own dotfiles stay`() {
        write(File(root, "project/notes"), "mine")
        write(File(root, ".claude/.credentials.json"), "signed in")
        write(File(root, ".claude.json"), "{}")
        write(File(root, ".bashrc"), "root's")
        write(File(home, ".bashrc"), "the image's")

        HomeMove.run(rootfs)

        assertEquals("mine", File(home, "project/notes").readText())
        assertEquals("signed in", File(home, ".claude/.credentials.json").readText())
        assertEquals("{}", File(home, ".claude.json").readText())
        assertEquals("the image's", File(home, ".bashrc").readText())
        assertEquals(listOf(".bashrc"), root.list()!!.toList())
        assertTrue(File(home, HomeMove.MARKER).isFile)
    }

    @Test
    fun `conversations move to the new working directory's project`() {
        write(File(root, ".claude/projects/-root/a.jsonl"), "a")
        write(File(root, ".claude/projects/-root/a/subagents/x.jsonl"), "x")
        write(File(root, ".claude/projects/-root-other/b.jsonl"), "b")
        write(File(root, ".claude/projects/-root-agents-c1/c1.jsonl"), "c")
        home.mkdirs()

        HomeMove.run(rootfs)

        val projects = File(home, ".claude/projects")
        assertEquals("a", File(projects, "-home-pagurus/a.jsonl").readText())
        assertEquals("x", File(projects, "-home-pagurus/a/subagents/x.jsonl").readText())
        assertEquals("b", File(projects, "-root-other/b.jsonl").readText())
        assertEquals("c", File(projects, "-home-pagurus-agents-c1/c1.jsonl").readText())
        assertFalse(File(projects, "-root").exists())
        assertFalse(File(projects, "-root-agents-c1").exists())
    }

    @Test
    fun `links into moved entries follow them, by guest or host path`() {
        write(File(root, ".local/share/claude/versions/2.1.333"), "claude")
        link(File(root, ".local/bin/claude"), "/root/.local/share/claude/versions/2.1.333")
        link(File(root, "project/hard"), "${root.path}/project/.l2s.file0001")
        link(File(root, "project/relative"), "../.local")
        link(File(root, "project/kept"), "/root/.bashrc")
        link(File(root, "project/elsewhere"), "/usr/bin/env")
        link(File(root, "project/rootdir"), "/root")
        write(File(root, ".bashrc"), "root's")
        write(File(home, ".bashrc"), "the image's")

        HomeMove.run(rootfs)

        assertEquals("/home/pagurus/.local/share/claude/versions/2.1.333", target(File(home, ".local/bin/claude")))
        assertEquals("${home.path}/project/.l2s.file0001", target(File(home, "project/hard")))
        assertEquals("../.local", target(File(home, "project/relative")))
        assertEquals("/root/.bashrc", target(File(home, "project/kept")))
        assertEquals("/usr/bin/env", target(File(home, "project/elsewhere")))
        assertEquals("/root", target(File(home, "project/rootdir")))
    }

    @Test
    fun `a link is replaced beside files of any name, and with a name at the length limit`() {
        write(File(root, "project/a"), "a")
        val long = "l".repeat(250)
        link(File(root, "project/$long"), "/root/project/a")
        link(File(root, "project/b"), "/root/project/a")
        write(File(root, "project/.pagurus-link-0"), "mine")
        write(File(root, "project/.b.pagurus-move"), "mine too")
        home.mkdirs()

        HomeMove.run(rootfs)

        assertEquals("/home/pagurus/project/a", target(File(home, "project/$long")))
        assertEquals("/home/pagurus/project/a", target(File(home, "project/b")))
        assertEquals("mine", File(home, "project/.pagurus-link-0").readText())
        assertEquals("mine too", File(home, "project/.b.pagurus-move").readText())
        assertEquals(5, File(home, "project").list()!!.size)
    }

    @Test
    fun `a move cut short goes on, and a finished one does not run again`() {
        write(File(home, "project/a"), "a")
        link(File(home, "project/link"), "/root/project/a")
        write(File(root, ".claude/x"), "x")

        HomeMove.run(rootfs)

        assertEquals("x", File(home, ".claude/x").readText())
        assertEquals("/home/pagurus/project/a", target(File(home, "project/link")))

        write(File(root, "later"), "made with sudo")
        HomeMove.run(rootfs)
        assertTrue(File(root, "later").exists())
        assertFalse(File(home, "later").exists())
    }

    @Test
    fun `nothing happens without the user's home`() {
        write(File(root, "notes"), "mine")
        HomeMove.run(rootfs)
        assertTrue(File(root, "notes").exists())
        assertFalse(File(rootfs, "home").exists())
    }

    @Test
    fun `nothing is moved from or to where links lead out of Linux`() {
        val outside = tmp.newFolder("outside")
        write(File(outside, "private"), "the app's")
        write(File(outside, "conversation/private"), "the app's")
        val projects = File(home, ".claude/projects")
        write(File(projects, "-root-agents-c1/c1.jsonl"), "c")
        link(File(projects, "-root"), outside.path)
        link(File(projects, "-root-agents-c2"), "${outside.path}/conversation")
        link(root, outside.path)

        HomeMove.run(rootfs)

        assertEquals(listOf("conversation", "private"), outside.list()!!.sorted())
        assertEquals("c", File(projects, "-home-pagurus-agents-c1/c1.jsonl").readText())
        assertFalse(File(projects, "-home-pagurus").exists())
        assertTrue(File(home, HomeMove.MARKER).isFile)

        assertTrue(File(home, HomeMove.MARKER).delete())
        File(home, ".local/state/pagurus").delete()
        link(File(home, ".local/state/pagurus"), outside.path)
        assertThrows(java.io.IOException::class.java) { HomeMove.run(rootfs) }
        assertEquals(listOf("conversation", "private"), outside.list()!!.sorted())
    }

    @Test
    fun `conversations move from where a link leads in Linux`() {
        write(File(rootfs, "srv/chats/a.jsonl"), "a")
        link(File(home, ".claude/projects/-root"), "/srv/chats")

        HomeMove.run(rootfs)

        assertEquals("a", File(home, ".claude/projects/-home-pagurus/a.jsonl").readText())
        assertFalse(Files.isSymbolicLink(File(home, ".claude/projects/-root").toPath()))
        assertTrue(File(rootfs, "srv/chats").isDirectory)
    }
}
