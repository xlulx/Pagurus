package io.github.xlulx.pagurus.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermissions

class FileTreesTest {
    @get:Rule val tmp = TemporaryFolder()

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
