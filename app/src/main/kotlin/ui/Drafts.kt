package io.github.xlulx.pagurus.ui

import androidx.compose.runtime.mutableStateMapOf

/** By conversation id. Messages given back keep the order they were sent in, before anything typed since. */
internal class Drafts {
    private val texts = mutableStateMapOf<String, String>()
    private val givenBack = mutableMapOf<String, String>()

    operator fun get(id: String): String = texts[id].orEmpty()

    operator fun set(id: String, text: String) {
        texts[id] = text
    }

    fun remove(id: String) {
        texts.remove(id)
        givenBack.remove(id)
    }

    fun giveBack(id: String, text: String) {
        val draft = get(id)
        val earlier = givenBack[id]?.takeIf { draft.startsWith(it) }.orEmpty()
        val newer = draft.removePrefix(earlier).removePrefix(SEPARATOR)
        val back = if (earlier.isEmpty()) text else "$earlier$SEPARATOR$text"
        givenBack[id] = back
        texts[id] = if (newer.isBlank()) back else "$back$SEPARATOR$newer"
    }

    private companion object {
        const val SEPARATOR = "\n\n"
    }
}
