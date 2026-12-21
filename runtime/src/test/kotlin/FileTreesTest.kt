package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions

class FileTreesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun `parent traversal refuses a replaced intermediate directory`() {
        val root = tmp.newFolder("root")
        File(root, "user").mkdir()
        val other = tmp.newFolder("other")
        Files.createSymbolicLink(File(root, "user/alias").toPath(), other.toPath())
        File(other, "user").mkdir()
        assertThrows(IOException::class.java) {
            FileTrees.withGuestHome(root, "/user") { it.withParent<Unit>("alias/user/document") { error("unexpected parent") } ?: Unit }
        }
    }

    @Test
    fun `neither a folder moved away before deletion nor its replacement is emptied`() {
        val folder = tmp.newFolder("work")
        File(folder, "keep").writeText("keep")
        val moved = File(tmp.root, "moved")
        assertThrows(IOException::class.java) {
            FileTrees.withDeletion(folder) { delete ->
                assertTrue(folder.renameTo(moved))
                assertTrue(folder.mkdir())
                File(folder, "new").writeText("new")
                delete()
            }
        }
        assertTrue(File(moved, "keep").isFile)
        assertTrue(File(folder, "new").isFile)
    }

    @Test
    fun `user deletion reports the restricted folder and leaves its mode alone`() {
        val tree = tmp.newFolder("tree")
        val restricted = File(tree, "restricted").apply { mkdir() }
        File(restricted, "note").writeText("keep")
        val closed = PosixFilePermissions.fromString("---------")
        Files.setPosixFilePermissions(restricted.toPath(), closed)
        try {
            assumeFalse(restricted.canRead())
            val error = assertThrows(java.nio.file.AccessDeniedException::class.java) { FileTrees.withDeletion(tree) { remove -> remove() } }
            assertTrue(error.file.endsWith("restricted"))
            assertTrue(Files.getPosixFilePermissions(restricted.toPath()) == closed)
        } finally {
            Files.setPosixFilePermissions(restricted.toPath(), PosixFilePermissions.fromString("rwx------"))
        }
        assertTrue(File(restricted, "note").isFile)
    }

    @Test
    fun `folders the guest closed to everyone are removed too, and links are not followed`() {
        val outside = File(tmp.root, "outside").apply { mkdirs(); File(this, "kept").writeText("x") }
        val tree = File(tmp.root, "tree")
        val closed = File(tree, "a/closed").apply { mkdirs() }
        File(closed, "inner").apply { mkdirs(); File(this, "file").writeText("x") }
        Files.createSymbolicLink(File(tree, "a/link").toPath(), Paths.get(outside.path))
        Files.setPosixFilePermissions(File(closed, "inner").toPath(), PosixFilePermissions.fromString("---------"))
        Files.setPosixFilePermissions(closed.toPath(), PosixFilePermissions.fromString("---------"))
        Files.setPosixFilePermissions(tree.toPath(), PosixFilePermissions.fromString("---------"))

        FileTrees.deleteRecursively(tree)

        assertFalse(tree.exists())
        assertTrue(File(outside, "kept").isFile)
    }
}
