package dev.patrickgold.florisboard.ime.input

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LongPressTest {
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @AfterTest
    fun close() = main.close()

    /** The time of the long press is up while the main thread is held up, and the lift comes in only after that. */
    private fun isLongPress(isLifted: Boolean): Boolean = runBlocking {
        withTimeout(10_000) {
            val heldUp = CountDownLatch(1)
            var isLongPress = false
            launch(main) { heldUp.await(5, TimeUnit.SECONDS) }
            val press = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                awaitPunctual(main)
                withContext(main) { isLongPress = true }
            }
            if (isLifted) launch(main) { press.cancel() }
            Thread.sleep(60)
            heldUp.countDown()
            press.join()
            isLongPress
        }
    }

    /** "still" was typed as "#till" when the keyboard was held up while the finger was on the s. */
    @Test
    fun `a lift that waits behind a held up main thread ends the press`() {
        assertFalse(isLongPress(isLifted = true))
    }

    @Test
    fun `a finger still down is a long press all the same`() {
        assertTrue(isLongPress(isLifted = false))
    }
}
