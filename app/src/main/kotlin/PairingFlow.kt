package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.adb.Endpoint
import io.github.xlulx.pagurus.adb.PairingCode

/** What the pairing notification shows; a code is asked for whenever an endpoint is known. */
sealed interface PairingScreen {
    data object Waiting : PairingScreen

    /** A reply names [prompt], so that its code goes to the [endpoint] it was asked for. */
    data class AskForCode(val endpoint: Endpoint, val prompt: Int, val problem: Problem?) : PairingScreen

    data object Pairing : PairingScreen
}

sealed interface Problem {
    data object InvalidCode : Problem

    data object Expired : Problem

    data class Failed(val reason: String) : Problem
}

/** The pairing notification's logic, apart from Android. Main thread only. */
class PairingFlow(
    private val started: () -> Int,
    private val isCurrent: (attempt: Int) -> Boolean,
    private val pair: suspend (Endpoint, String, attempt: Int) -> Result<Unit>,
    private val show: (PairingScreen) -> Unit,
    private val finish: (attempt: Int, paired: Boolean) -> Unit,
) {
    private var attempt = 0
    private var endpoint: Endpoint? = null
    private var prompt = 0

    /** Only the latest prompt is answered: an older one may name an endpoint that is gone. */
    private var asked: Endpoint? = null
    private var pairing = false

    /** While [started] runs: a watcher it wakes on the way must not end the attempt it is making. */
    private var starting = false

    /** Again while pairing, it changes nothing: that pairing is the attempt. */
    fun start() {
        if (pairing) return
        starting = true
        try {
            attempt = started()
        } finally {
            starting = false
        }
        show(screen(null))
    }

    fun found(found: Endpoint) {
        if (found == endpoint || pairing) return
        endpoint = found
        show(screen(null))
    }

    /** Turned off or forgotten meanwhile. */
    fun ended() {
        if (!starting && !isCurrent(attempt)) finish(attempt, false)
    }

    suspend fun code(text: CharSequence?, prompt: Int) {
        if (pairing) return
        if (!isCurrent(attempt)) return finish(attempt, false)
        val target = asked?.takeIf { prompt == this.prompt } ?: return show(screen(Problem.Expired))
        val code = PairingCode.parse(text) ?: return show(screen(Problem.InvalidCode))
        pairing = true
        show(PairingScreen.Pairing)
        val result = pair(target, code, attempt)
        pairing = false
        if (result.isSuccess) return finish(attempt, true)
        if (!isCurrent(attempt)) return finish(attempt, false)
        show(screen(Problem.Failed(result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }.orEmpty())))
    }

    fun cancel() = finish(attempt, false)

    private fun screen(problem: Problem?): PairingScreen {
        val target = endpoint ?: return PairingScreen.Waiting
        prompt++
        asked = target
        return PairingScreen.AskForCode(target, prompt, problem)
    }
}
