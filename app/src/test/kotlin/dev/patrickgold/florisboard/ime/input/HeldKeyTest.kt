package dev.patrickgold.florisboard.ime.input

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How a key goes on while it is held down ([repeatWhileHeld]). */
class HeldKeyTest {
    @Test
    fun `it is sent on the main thread, as a tapped one is`() = held({ true }) { sent, main ->
        repeat(3) { assertEquals(main, sent.receive()) }
    }

    @Test
    fun `it is not sent where the finger does something else`() {
        val asked = AtomicInteger()
        held({ asked.incrementAndGet() > 2 }) { sent, _ ->
            sent.receive()
            assertTrue(asked.get() > 2)
        }
    }

    /** Holds a key from a worker thread, with a thread of its own for [main], and lets it go after [check]. */
    private fun held(onRepeat: () -> Boolean, check: suspend (sent: Channel<Thread>, main: Thread) -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            runBlocking {
                val sent = Channel<Thread>(Channel.UNLIMITED)
                val key = launch(Dispatchers.Default) {
                    repeatWhileHeld(1, main, onRepeat) { sent.trySend(Thread.currentThread()) }
                }
                withTimeout(10_000) { check(sent, withContext(main) { Thread.currentThread() }) }
                key.cancelAndJoin()
            }
        }
    }
}
