package io.github.xlulx.pagurus

import io.github.xlulx.pagurus.adb.Endpoint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PairingFlowTest {
    private val first = Endpoint("192.168.1.20", 37000)
    private val second = Endpoint("192.168.1.20", 38000)
    private var attempt = 0
    private var current = true
    private val paired = mutableListOf<Pair<Endpoint, Int>>()
    private var result: Result<Unit> = Result.success(Unit)
    private var gate: CompletableDeferred<Unit>? = null
    private val shown = mutableListOf<PairingScreen>()
    private val finished = mutableListOf<Pair<Int, Boolean>>()
    private var publishing: () -> Unit = {}

    private val flow: PairingFlow = PairingFlow(
        started = { (++attempt).also { publishing() } },
        isCurrent = { it == attempt && current },
        pair = { endpoint, _, attempt ->
            gate?.await()
            paired += endpoint to attempt
            result
        },
        show = { shown += it },
        finish = { attempt, ok -> finished += attempt to ok },
    )

    private fun lastPrompt() = shown.last() as PairingScreen.AskForCode

    @Test
    fun `waits for the pairing dialog, then asks for its code`() {
        flow.start()
        assertEquals(PairingScreen.Waiting, shown.last())
        flow.found(first)
        assertEquals(first, lastPrompt().endpoint)
    }

    @Test
    fun `started again, it still asks for the code`() {
        flow.start()
        flow.found(first)
        flow.start()
        assertEquals(first, lastPrompt().endpoint)
    }

    @Test
    fun `a code goes to the endpoint its prompt was shown for`() = runBlocking {
        flow.start()
        flow.found(first)
        val old = lastPrompt().prompt
        flow.found(second)
        flow.code("123456", old)
        assertEquals(PairingScreen.AskForCode(second, lastPrompt().prompt, Problem.Expired), shown.last())
        assertTrue(paired.isEmpty())
        flow.code("123456", lastPrompt().prompt)
        assertEquals(listOf(second to 1), paired)
        assertEquals(listOf(attempt to true), finished)
    }

    @Test
    fun `a wrong code asks again, with the reason`() = runBlocking {
        flow.start()
        flow.found(first)
        flow.code("12", lastPrompt().prompt)
        assertEquals(Problem.InvalidCode, lastPrompt().problem)
        result = Result.failure(IOException("wrong code"))
        flow.code("123456", lastPrompt().prompt)
        assertEquals(Problem.Failed("wrong code"), lastPrompt().problem)
        assertTrue(finished.isEmpty())
    }

    @Test
    fun `turning off or forgetting ends it, and a late reply pairs nothing`() = runBlocking {
        flow.start()
        flow.found(first)
        val prompt = lastPrompt().prompt
        current = false
        flow.ended()
        assertEquals(listOf(1 to false), finished)
        flow.code("123456", prompt)
        assertTrue(paired.isEmpty())
    }

    @Test
    fun `starting again while pairing keeps that pairing's attempt`() = runBlocking {
        flow.start()
        flow.found(first)
        gate = CompletableDeferred()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { flow.code("123456", lastPrompt().prompt) }
        assertEquals(PairingScreen.Pairing, shown.last())
        flow.start()
        gate!!.complete(Unit)
        job.join()
        assertEquals(listOf(first to 1), paired)
        assertEquals(listOf(1 to true), finished)
    }

    @Test
    fun `a watcher woken while a new attempt starts leaves it running`() = runBlocking {
        flow.start()
        flow.found(first)
        result = Result.failure(IOException("wrong code"))
        flow.code("123456", lastPrompt().prompt)
        publishing = { flow.ended() }
        flow.start()
        assertTrue(finished.isEmpty())
        result = Result.success(Unit)
        flow.code("123456", lastPrompt().prompt)
        assertEquals(listOf(2 to true), finished)
    }

    @Test
    fun `cancelling or timing out ends the attempt`() {
        flow.start()
        flow.cancel()
        assertEquals(listOf(1 to false), finished)
    }
}
