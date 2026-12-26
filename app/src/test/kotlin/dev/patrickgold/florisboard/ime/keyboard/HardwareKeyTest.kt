package dev.patrickgold.florisboard.ime.keyboard

import android.view.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class HardwareKeyTest {
    private companion object {
        const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val SHORTCUTS = mapOf(
            "Ctrl" to (KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON),
            "Alt" to (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON),
            "AltGr" to (KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON),
            "Meta" to (KeyEvent.META_META_ON or KeyEvent.META_META_LEFT_ON),
            "Ctrl+Shift" to (KeyEvent.META_CTRL_ON or SHIFT),
        )
    }

    private fun key(keyCode: Int, metaState: Int = 0, repeatCount: Int = 0) = HardwareKey.of(keyCode, metaState, repeatCount)

    @Test
    fun `Space, Enter and Backspace alone are the keyboard's`() {
        assertEquals(HardwareKey.SPACE, key(KeyEvent.KEYCODE_SPACE))
        assertEquals(HardwareKey.ENTER, key(KeyEvent.KEYCODE_ENTER))
        assertEquals(HardwareKey.BACKSPACE, key(KeyEvent.KEYCODE_DEL))
        // A lock that is on is no modifier held.
        val locks = KeyEvent.META_CAPS_LOCK_ON or KeyEvent.META_NUM_LOCK_ON
        assertEquals(HardwareKey.SPACE, key(KeyEvent.KEYCODE_SPACE, locks))
        assertEquals(HardwareKey.BACKSPACE, key(KeyEvent.KEYCODE_DEL, locks))
    }

    @Test
    fun `with a modifier they are the app's shortcuts`() {
        for ((name, modifier) in SHORTCUTS) {
            for (code in listOf(KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DEL)) {
                assertEquals(HardwareKey.APP, key(code, modifier), "$name+$code")
            }
        }
    }

    @Test
    fun `Shift with Space or Enter still types, and with Backspace is the app's`() {
        assertEquals(HardwareKey.SPACE, key(KeyEvent.KEYCODE_SPACE, SHIFT))
        assertEquals(HardwareKey.ENTER, key(KeyEvent.KEYCODE_ENTER, SHIFT))
        assertEquals(HardwareKey.APP, key(KeyEvent.KEYCODE_DEL, SHIFT))
    }

    @Test
    fun `a key held down goes on typing, and a Backspace held down deletes`() {
        assertEquals(HardwareKey.SPACE, key(KeyEvent.KEYCODE_SPACE, repeatCount = 3))
        assertEquals(HardwareKey.ENTER, key(KeyEvent.KEYCODE_ENTER, repeatCount = 3))
        assertEquals(HardwareKey.APP, key(KeyEvent.KEYCODE_DEL, repeatCount = 1))
    }

    @Test
    fun `keys that leave the text alone are told from those that may not`() {
        for (code in listOf(
            KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_ALT_RIGHT, KeyEvent.KEYCODE_META_LEFT,
            KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_VOLUME_UP,
        )) {
            assertEquals(HardwareKey.SILENT, key(code), "$code")
        }
        for (code in listOf(
            KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_FORWARD_DEL,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_NUMPAD_ENTER,
        )) {
            assertEquals(HardwareKey.APP, key(code), "$code")
        }
        assertEquals(HardwareKey.SHIFT, key(KeyEvent.KEYCODE_SHIFT_RIGHT))
    }

    @Test
    fun `only plain hardware letters count towards the word at Enter`() {
        assertEquals('a', HardwareKey.letter('a'.code, 0))
        assertEquals('A', HardwareKey.letter('A'.code, SHIFT))
        for (modifier in SHORTCUTS.values) assertEquals(null, HardwareKey.letter('v'.code, modifier))
        for (value in listOf(0, -1, 0x10041, '.'.code, ' '.code)) assertEquals(null, HardwareKey.letter(value, 0))
    }
}
