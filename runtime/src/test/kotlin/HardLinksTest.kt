package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class HardLinksTest {
    @get:Rule val tmp = TemporaryFolder()

    private val rootfs by lazy { tmp.newFolder("rootfs") }
    private val links by lazy { HardLinks.folder(rootfs).apply { mkdirs() } }
    private val home by lazy { File(rootfs, "home/user").apply { mkdirs() } }

    /** A file with [names] in [home], as proot's --link2symlink leaves it. */
    private fun linked(id: String, vararg names: String) {
        val hidden = File(links, ".l2s.$id.a0001")
        File(links, "${hidden.name}.0002").writeText(id)
        Files.createSymbolicLink(hidden.toPath(), File(links, "./${hidden.name}.0002").toPath())
        for (name in names) {
            File(home, name).parentFile!!.mkdirs()
            Files.createSymbolicLink(File(home, name).toPath(), hidden.toPath())
        }
    }

    @Test
    fun `prepare makes the folder proot is given`() {
        val fresh = tmp.newFolder("fresh")
        HardLinks.prepare(fresh)
        assertEquals(listOf(".l2s"), fresh.list()!!.toList())
    }

    @Test
    fun `files a home link leads to stay, others go`() {
        linked("kept", "a", "deep/b")
        linked("gone")
        File(links, "not-ours").writeText("x")

        assertEquals(2, HardLinks.removeUnreferenced(rootfs, listOf(File(rootfs, "home"))))

        assertEquals(listOf(".l2s.kept.a0001", ".l2s.kept.a0001.0002", "not-ours"), links.list()!!.sorted())
        assertEquals("kept", File(home, "deep/b").readText())
    }

    @Test
    fun `a missing folder or home removes nothing`() {
        assertEquals(0, HardLinks.removeUnreferenced(tmp.newFolder("empty"), listOf(home)))
        linked("kept", "a")
        assertEquals(0, HardLinks.removeUnreferenced(rootfs, listOf(File(rootfs, "home"), File(rootfs, "nope"))))
        assertEquals(2, links.list()!!.size)
    }
}
