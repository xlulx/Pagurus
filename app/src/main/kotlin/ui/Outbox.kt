package io.github.xlulx.pagurus.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.xlulx.pagurus.agent.Attachments

/**
 * Drafts and attachments, per conversation key. A message goes to the conversation it was written in or nowhere,
 * and what is not sent stays there. Main thread only.
 */
class Outbox(
    /** Runs off the main thread. */
    private val background: (() -> Unit) -> Unit,
    /** Runs on the main thread. */
    private val main: (() -> Unit) -> Unit,
    /** Copies into a conversation folder, returns the path there. */
    private val copy: (folder: String, PendingAttachment) -> String,
    /** Removes copies; off the main thread. */
    private val removeCopies: (List<String>) -> Unit,
    /** Any failure, a revoked grant included. */
    private val copyFailed: (PendingAttachment, Exception) -> String,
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
     * Sends the draft text [text] of [key], with its attachments copied into [folder] first. [deliver] gets the
     * message on the main thread and returns false if the conversation does not take it.
     */
    fun send(key: String, text: String, folder: String?, deliver: (String) -> Boolean) {
        if (attaching) return
        // Written in again, so it is there again: a backup may have brought it back.
        forgotten -= key
        val files = attachments(key)
        if (files.isEmpty()) {
            if (deliver(text)) drafts.remove(key) else tell(notSent)
            return
        }
        if (folder == null) return tell(notSent)
        attaching = true
        drafts.remove(key)
        background {
            val paths = mutableListOf<String>()
            var failed: String? = null
            for (file in files) {
                try {
                    paths += copy(folder, file)
                } catch (e: Exception) {
                    failed = copyFailed(file, e)
                    break
                }
            }
            // A message that is not sent leaves nothing in the guest.
            if (failed != null) removeCopies(paths)
            main {
                attaching = false
                if (failed == null && deliver(Attachments.message(text, paths))) {
                    attachments[key] = attachments(key).toMutableList().apply { files.forEach { remove(it) } }
                } else {
                    if (failed == null) background { removeCopies(paths) }
                    giveBack(key, text)
                    tell(failed ?: notSent)
                }
            }
        }
    }

    /** Before anything typed since, which is kept too. */
    private fun giveBack(key: String, text: String) {
        if (key in forgotten || text.isBlank()) return
        val newer = draft(key)
        drafts[key] = if (newer.isBlank()) text else "$text\n\n$newer"
    }
}
