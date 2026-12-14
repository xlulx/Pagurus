package io.github.xlulx.pagurus

import android.net.Uri
import io.github.xlulx.pagurus.ui.Outbox
import io.github.xlulx.pagurus.ui.PendingAttachment
import io.github.xlulx.pagurus.ui.Staged
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
class OutboxTest {
    private val copying = ArrayDeque<() -> Unit>()
    private val told = mutableListOf<String>()
    private val delivered = mutableListOf<String>()
    private var takes = true
    private var unreadable: String? = null
    private val deliveredFiles = mutableListOf<String>()
    private val dir: File = Files.createTempDirectory("staged").toFile()
    private var reads = 0
    private var deliveredStaged = emptyList<Staged>()

    private val outbox = Outbox(
        background = { copying += it },
        main = { it() },
        stage = { file ->
            if (file.name == unreadable) throw IOException("gone")
            reads++
            Staged(file, File(dir, file.name).apply { writeText(file.name) })
        },
        readFailed = { file, e -> "${file.name}: ${e.message}" },
        notSent = "not sent",
        tell = { told += it },
    )

    private fun file(name: String) = PendingAttachment(Uri.parse("content://files/$name"), name)

    private fun send(key: String = "a") =
        outbox.send(key, outbox.draft(key)) { message, files ->
            takes.also {
                if (it) {
                    delivered += message
                    deliveredFiles += files.map { file -> file.name }
                    deliveredStaged = files
                }
            }
        }

    private fun staged() = dir.list()!!.sorted()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun copied() = copying.removeFirst()()

    @Test
    fun `a message goes out and its draft is cleared`() {
        outbox.edit("a", "hello")
        send()
        assertEquals(listOf("hello"), delivered)
        assertEquals("", outbox.draft("a"))
    }

    @Test
    fun `a message its conversation does not take stays as it was`() {
        outbox.edit("a", "hello")
        takes = false
        send()
        assertEquals("hello", outbox.draft("a"))
        assertEquals(listOf("not sent"), told)
    }

    @Test
    fun `attachments are read first and leave with the message, theirs to keep`() {
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        send()
        assertTrue(outbox.attaching)
        assertEquals("", outbox.draft("a"))
        assertTrue(delivered.isEmpty())

        copied()
        assertFalse(outbox.attaching)
        assertEquals(listOf("look"), delivered)
        assertEquals(listOf("notes.txt"), deliveredFiles)
        assertEquals(listOf("notes.txt"), staged())
        assertTrue(outbox.attachments("a").isEmpty())
    }

    @Test
    fun `when the conversation no longer takes it, its text and attachments stay with it`() {
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        send()
        takes = false
        copied()
        assertEquals("look", outbox.draft("a"))
        assertEquals(listOf(file("notes.txt")), outbox.attachments("a"))
        assertEquals(listOf("not sent"), told)
        copied()
        assertTrue(staged().isEmpty())
    }

    @Test
    fun `a file that cannot be read drops the ones read before it`() {
        outbox.attach("a", listOf(file("notes.txt"), file("photo.png"), file("song.ogg")))
        unreadable = "photo.png"
        send()
        copied()
        assertTrue(staged().isEmpty())
        assertEquals(3, outbox.attachments("a").size)
    }

    @Test
    fun `an unsent message does not overwrite what was typed since`() {
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        unreadable = "notes.txt"
        send()
        outbox.edit("a", "and this")
        copied()
        assertEquals("look\n\nand this", outbox.draft("a"))
        assertEquals(listOf(file("notes.txt")), outbox.attachments("a"))
        assertEquals(listOf("notes.txt: gone"), told)
        assertTrue(delivered.isEmpty())
    }

    @Test
    fun `other conversations keep their own drafts and attachments`() {
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        send()
        outbox.edit("b", "elsewhere")
        outbox.attach("b", listOf(file("photo.png")))
        copied()
        assertEquals("elsewhere", outbox.draft("b"))
        assertEquals(listOf(file("photo.png")), outbox.attachments("b"))
    }

    @Test
    fun `attachments do not change while they are copied`() {
        outbox.attach("a", listOf(file("notes.txt"), file("photo.png")))
        send()
        outbox.removeAttachment("a", 0)
        send()
        copied()
        assertTrue(copying.isEmpty())
        assertEquals(1, delivered.size)
        assertEquals(listOf("notes.txt", "photo.png"), deliveredFiles)
        assertTrue(outbox.attachments("a").isEmpty())
    }

    @Test
    fun `a message that could not be sent after all comes back with its files, before what was typed since`() {
        outbox.edit("a", "and this")
        outbox.attach("a", listOf(file("photo.png")))
        outbox.returned("a", "look", listOf(file("notes.txt")), "could not copy")
        assertEquals("look\n\nand this", outbox.draft("a"))
        assertEquals(listOf(file("notes.txt"), file("photo.png")), outbox.attachments("a"))
        assertEquals(listOf("could not copy"), told)
    }

    private fun kept(name: String) = file(name).copy(staged = File(dir, "kept-$name").apply { writeText(name) })

    @Test
    fun `a file that came back is sent again with the bytes read the first time`() {
        outbox.returned("a", "look", listOf(kept("notes.txt")), "could not copy")
        send()
        copied()
        assertEquals(0, reads)
        assertEquals(listOf(File(dir, "kept-notes.txt")), deliveredStaged.map { it.file })
        assertTrue(outbox.attachments("a").isEmpty())
    }

    @Test
    fun `a file that came back stays read while its conversation does not take it`() {
        outbox.returned("a", "look", listOf(kept("notes.txt")), "could not copy")
        outbox.attach("a", listOf(file("photo.png")))
        takes = false
        send()
        copied()
        while (copying.isNotEmpty()) copied()
        assertEquals(listOf("kept-notes.txt"), staged())
        assertEquals(listOf("notes.txt", "photo.png"), outbox.attachments("a").map { it.name })
    }

    @Test
    fun `a file that came back is deleted once removed, or with its conversation`() {
        outbox.returned("a", "look", listOf(kept("notes.txt"), kept("photo.png")), "could not copy")
        outbox.removeAttachment("a", 0)
        copied()
        assertEquals(listOf("kept-photo.png"), staged())
        outbox.forget("a")
        copied()
        assertEquals(emptyList<String>(), staged())
        outbox.returned("a", "look", listOf(kept("late.txt")), "could not copy")
        copied()
        assertEquals(emptyList<String>(), staged())
    }

    @Test
    fun `a file that came back to a conversation deleted while it is sent again is deleted after`() {
        outbox.returned("a", "look", listOf(kept("notes.txt")), "could not copy")
        send()
        outbox.forget("a")
        assertEquals(listOf("kept-notes.txt"), staged())
        takes = false
        copied()
        while (copying.isNotEmpty()) copied()
        assertEquals(emptyList<String>(), staged())
    }

    @Test
    fun `a deleted conversation gets nothing back`() {
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        send()
        outbox.forget("a")
        takes = false
        copied()
        assertEquals("", outbox.draft("a"))
        assertTrue(outbox.attachments("a").isEmpty())
    }

    @Test
    fun `a deleted conversation that is written in again, as after a restore, gets its message back`() {
        outbox.forget("a")
        outbox.edit("a", "look")
        outbox.attach("a", listOf(file("notes.txt")))
        takes = false
        send()
        copied()
        assertEquals("look", outbox.draft("a"))
        assertEquals(listOf("notes.txt"), outbox.attachments("a").map { it.name })
    }
}
