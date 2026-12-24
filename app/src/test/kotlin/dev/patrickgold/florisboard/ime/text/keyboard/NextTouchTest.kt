package dev.patrickgold.florisboard.ime.text.keyboard

import dev.patrickgold.florisboard.ime.text.key.KeyCode
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which keys a finger is done with when the next one lands before it is lifted ([isDoneAtNextTouch]). */
class NextTouchTest {
    private val ownKeys = listOf(KeyCode.SPACE, KeyCode.CJK_SPACE, KeyCode.DELETE)

    private fun isDone(code: Int, next: Int? = 'w'.code, isGliding: Boolean = false, isHeld: Boolean = false) =
        isDoneAtNextTouch(code, next, isGliding, isHeld)

    @Test
    fun `a tap on Space or Backspace counts before the letter that follows it`() {
        for (code in ownKeys) assertTrue(isDone(code), "$code")
    }

    @Test
    fun `a finger that moves the cursor, marks text or holds the key stays at work`() {
        for (code in ownKeys) {
            assertFalse(isDone(code, isGliding = true), "$code")
            assertFalse(isDone(code, isHeld = true), "$code")
        }
    }

    @Test
    fun `keys that are held while another one is pressed stay down`() {
        for (code in listOf(KeyCode.SHIFT, KeyCode.CTRL, KeyCode.VIEW_SYMBOLS, KeyCode.VIEW_CHARACTERS)) {
            assertFalse(isDone(code), "$code")
        }
    }

    @Test
    fun `two fingers on the same key are one press`() {
        for (code in ownKeys) assertFalse(isDone(code, next = code), "$code")
        assertTrue(isDone(KeyCode.DELETE, next = KeyCode.SPACE))
        assertTrue(isDone(KeyCode.SPACE, next = null), "beside every key")
    }
}
