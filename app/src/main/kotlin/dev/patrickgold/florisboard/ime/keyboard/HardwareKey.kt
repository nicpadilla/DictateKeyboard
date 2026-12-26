package dev.patrickgold.florisboard.ime.keyboard

import android.view.KeyEvent

/**
 * What a key of a hardware keyboard means here. Android shows every such key to the keyboard before the app gets it:
 * letters and shortcuts are the app's, and only a few keys do on this side what the same key on the screen does.
 */
internal enum class HardwareKey {
    /** Ends the word and types a space. */
    SPACE,

    /** Ends the word and does what Enter does in the field. */
    ENTER,

    /** Takes back what the keyboard changed at the key before, if it changed anything; otherwise the app deletes. */
    BACKSPACE,

    /** Types nothing, and tells this keyboard how the next key is meant. */
    SHIFT,

    /** The app's, and the text stays as it is: another modifier, a lock, the volume. */
    SILENT,

    /** The app's, which may type, delete or move the cursor with it. */
    APP;

    companion object {
        private const val SHORTCUT_MODIFIERS = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_ON

        /** Only a plain letter can count towards a word typed on the physical keyboard. */
        fun letter(unicode: Int, metaState: Int): Char? =
            if (metaState and SHORTCUT_MODIFIERS == 0 && unicode in 1..Char.MAX_VALUE.code) {
                unicode.toChar().takeIf { it.isLetter() }
            } else null

        /**
         * The meaning of [keyCode] with the modifiers of [metaState] held, pressed for the first time or, with a
         * [repeatCount], held down.
         *
         * With Ctrl, Alt or Meta a key is a shortcut and never text: Ctrl+Space completes or marks in an editor,
         * Ctrl+Enter sends in a mail. Shift+Space is a space typed a little fast. A Backspace takes back only when it
         * is pressed alone and anew: Ctrl+Backspace deletes a word, and one held down is meant to delete.
         */
        fun of(keyCode: Int, metaState: Int, repeatCount: Int): HardwareKey {
            val isShortcut = metaState and SHORTCUT_MODIFIERS != 0
            return when (keyCode) {
                KeyEvent.KEYCODE_SPACE -> if (isShortcut) APP else SPACE
                KeyEvent.KEYCODE_ENTER -> if (isShortcut) APP else ENTER
                KeyEvent.KEYCODE_DEL ->
                    if (isShortcut || metaState and KeyEvent.META_SHIFT_ON != 0 || repeatCount > 0) APP else BACKSPACE
                KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> SHIFT
                KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT,
                KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT,
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT,
                KeyEvent.KEYCODE_FUNCTION, KeyEvent.KEYCODE_SYM, KeyEvent.KEYCODE_NUM,
                KeyEvent.KEYCODE_CAPS_LOCK, KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_SCROLL_LOCK,
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> SILENT
                else -> APP
            }
        }
    }
}
