package io.github.xlulx.pagurus.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File

/**
 * Drafts and attachments, per conversation key. A message goes to the conversation it was written in or nowhere,
 * and what is not sent stays there. Main thread only.
 */
class Outbox(
    /** Runs off the main thread. */
    private val background: (() -> Unit) -> Unit,
    /** Runs on the main thread. */
    private val main: (() -> Unit) -> Unit,
    /** Reads a file into the app's own storage, off the main thread: nothing goes into Linux until the message does. */
    private val stage: (PendingAttachment) -> Staged,
    /** Any failure, a revoked grant included. */
    private val readFailed: (PendingAttachment, Exception) -> String,
    private val notSent: String,
    private val tell: (String) -> Unit,
) {
    private val drafts = mutableStateMapOf<String, String>()
    private val attachments = mutableStateMapOf<String, List<PendingAttachment>>()
    private val forgotten = mutableSetOf<String>()

    var attaching by mutableStateOf(false)
        private set

    fun draft(key: String): String = drafts[key].orEmpty()

    fun attachments(key: String): List<PendingAttachment> = attachments[key].orEmpty()

    fun edit(key: String, text: String) {
        forgotten -= key
        drafts[key] = text
    }

    fun attach(key: String, files: List<PendingAttachment>) {
        if (files.isEmpty()) return
        forgotten -= key
        attachments[key] = attachments(key) + files
    }

    fun removeAttachment(key: String, index: Int) {
        if (attaching) return
        attachments[key] = attachments(key).filterIndexed { i, _ -> i != index }
    }

    /** The conversation was deleted: an unsent message does not come back to it, until it is written in again. */
    fun forget(key: String) {
        drafts.remove(key)
        attachments.remove(key)
        forgotten += key
    }

    /**
     * Sends the draft text [text] of [key], with its attachments read first. [deliver] gets the text and the files on
     * the main thread and returns false if the conversation does not take them; if it takes them, the files are its.
     */
    fun send(key: String, text: String, deliver: (String, List<Staged>) -> Boolean) {
        if (attaching) return
        // Written in again, so it is there again: a backup may have brought it back.
        forgotten -= key
        val files = attachments(key)
        if (files.isEmpty()) {
            if (deliver(text, emptyList())) drafts.remove(key) else tell(notSent)
            return
        }
        attaching = true
        drafts.remove(key)
        background {
            val staged = mutableListOf<Staged>()
            var failed: String? = null
            for (file in files) {
                try {
                    staged += stage(file)
                } catch (e: Exception) {
                    failed = readFailed(file, e)
                    break
                }
            }
            if (failed != null) staged.forEach { it.close() }
            main {
                attaching = false
                if (failed == null && deliver(text, staged)) {
                    attachments[key] = attachments(key).toMutableList().apply { files.forEach { remove(it) } }
                } else {
                    if (failed == null) background { staged.forEach { it.close() } }
                    giveBack(key, text)
                    tell(failed ?: notSent)
                }
            }
        }
    }

    /** A message [key]'s conversation took, but could not send after all: its text and files come back, with [reason]. */
    fun returned(key: String, text: String, files: List<PendingAttachment>, reason: String) {
        if (key !in forgotten) {
            giveBack(key, text)
            if (files.isNotEmpty()) attachments[key] = files + attachments(key)
        }
        tell(reason)
    }

    /** Before anything typed since, which is kept too. */
    private fun giveBack(key: String, text: String) {
        if (key in forgotten || text.isBlank()) return
        val newer = draft(key)
        drafts[key] = if (newer.isBlank()) text else "$text\n\n$newer"
    }
}

/** [source] read into the app's own storage; closing it deletes [file]. */
class Staged(val source: PendingAttachment, val file: File) : AutoCloseable {
    val name: String get() = source.name

    override fun close() {
        file.delete()
    }
}
