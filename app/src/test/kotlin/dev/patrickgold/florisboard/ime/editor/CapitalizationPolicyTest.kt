package dev.patrickgold.florisboard.ime.editor

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals

class CapitalizationPolicyTest {
    private fun flags(variation: Int = 0, extra: Int = 0, action: ImeOptions.Action = ImeOptions.Action.DONE): Int =
        capitalizationInputFlags(InputAttributes.wrap(InputType.TYPE_CLASS_TEXT or variation or extra), action)

    @Test
    fun `normal prose gets sentence capitalization when the app forgot it`() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
        )) {
            assertEquals(
                InputType.TYPE_CLASS_TEXT or variation or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
                flags(variation),
            )
        }
    }

    @Test
    fun `passwords addresses names and search fields keep their flags`() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
        )) {
            assertEquals(InputType.TYPE_CLASS_TEXT or variation, flags(variation))
        }
        assertEquals(InputType.TYPE_CLASS_TEXT, flags(action = ImeOptions.Action.SEARCH))
        for (extra in listOf(InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)) {
            assertEquals(InputType.TYPE_CLASS_TEXT or extra, flags(extra = extra))
        }
        assertEquals(
            InputType.TYPE_CLASS_NUMBER,
            capitalizationInputFlags(InputAttributes.wrap(InputType.TYPE_CLASS_NUMBER), ImeOptions.Action.DONE),
        )
    }

    @Test
    fun `explicit capitalization requested by the app is preserved`() {
        for (extra in listOf(
            InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, InputType.TYPE_TEXT_FLAG_CAP_WORDS,
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
        )) {
            assertEquals(InputType.TYPE_CLASS_TEXT or extra, flags(extra = extra))
        }
    }
}
