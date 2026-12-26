package dev.patrickgold.florisboard.ime.editor

import android.text.InputType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The input types are the ones the named browsers, toolkits and apps send, read in their sources. */
class FieldPolicyTest {
    private companion object {
        const val TEXT = InputType.TYPE_CLASS_TEXT
        const val AUTO_CORRECT = InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        const val AUTO_COMPLETE = InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE
        const val MULTI_LINE = InputType.TYPE_TEXT_FLAG_MULTI_LINE
        const val IME_MULTI_LINE = InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE
        const val NO_SUGGESTIONS = InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        const val CAP_SENTENCES = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        const val WEB = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        const val URI = InputType.TYPE_TEXT_VARIATION_URI
        const val EMAIL = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        const val NAME = InputType.TYPE_TEXT_VARIATION_PERSON_NAME
        const val ADDRESS = InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
    }

    private fun changes(type: Int, app: String = "org.example", hint: String? = null, before: String = "I saw "): Boolean =
        mayChangeUnasked(InputAttributes.wrap(type), app, hint, before)

    private fun assertChanges(expected: Boolean, vararg fields: Pair<String, Int>) {
        for ((name, type) in fields) assertEquals(expected, changes(type), name)
    }

    @Test
    fun `a web page decides itself`() {
        assertChanges(
            true,
            "Chrome, text box" to (TEXT or WEB or AUTO_CORRECT or CAP_SENTENCES),
            "Chrome, text area" to (TEXT or WEB or MULTI_LINE or AUTO_CORRECT or CAP_SENTENCES),
            "Firefox, text area" to (TEXT or WEB or IME_MULTI_LINE or AUTO_CORRECT or CAP_SENTENCES),
            "older Firefox, text area" to (TEXT or IME_MULTI_LINE or AUTO_CORRECT or CAP_SENTENCES),
        )
        assertChanges(
            false,
            "Chrome, text area with autocorrect=off (xterm.js, CodeMirror, VS Code)" to (TEXT or WEB or MULTI_LINE),
            "Chrome, search box" to (TEXT or WEB),
            "Firefox, text box with autocorrect=off" to (TEXT or WEB or IME_MULTI_LINE),
            "older Firefox, text box with autocorrect=off" to (TEXT or IME_MULTI_LINE),
        )
        // A page's autocomplete=off is another request, and says nothing about autocorrect.
        assertTrue(changes(TEXT or WEB or MULTI_LINE or AUTO_CORRECT or NO_SUGGESTIONS))
    }

    @Test
    fun `addresses and names stay as typed, whatever the flag says`() {
        for (flag in listOf(0, AUTO_CORRECT)) {
            assertChanges(
                false,
                "e-mail address" to (TEXT or EMAIL or flag),
                "e-mail address on a web page" to (TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS or flag),
                "recipients of a mail" to (TEXT or EMAIL or MULTI_LINE or AUTO_COMPLETE or flag),
                // Flutter sets the flag on both by default.
                "person's name" to (TEXT or NAME or flag),
                "postal address" to (TEXT or ADDRESS or MULTI_LINE or flag),
                "phonetic name" to (TEXT or InputType.TYPE_TEXT_VARIATION_PHONETIC or flag),
                "filter of a list" to (TEXT or InputType.TYPE_TEXT_VARIATION_FILTER or flag),
            )
        }
    }

    @Test
    fun `an address bar is a search from the first space on`() {
        for (flag in listOf(0, AUTO_CORRECT)) {
            assertFalse(changes(TEXT or URI or flag, before = ""))
            assertFalse(changes(TEXT or URI or flag, before = "https://"))
            assertTrue(changes(TEXT or URI or flag, before = "wether "))
            assertTrue(changes(TEXT or URI or flag, before = "wether in "))
        }
    }

    @Test
    fun `native fields are corrected although many forget the flag`() {
        assertChanges(
            true,
            "EditText, one line" to TEXT,
            "EditText, several lines" to (TEXT or MULTI_LINE),
            "Compose, one line" to (TEXT or AUTO_CORRECT),
            "Compose, several lines" to (TEXT or MULTI_LINE or AUTO_CORRECT or CAP_SENTENCES),
            "Flutter, one line" to (TEXT or AUTO_CORRECT),
            "subject of a mail" to (TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT),
            "message" to (TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or MULTI_LINE),
            "long message" to (TEXT or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE),
            "composer that completes mentions" to (TEXT or MULTI_LINE or AUTO_COMPLETE),
            "completing field that asks for autocorrect" to (TEXT or AUTO_COMPLETE or AUTO_CORRECT),
        )
        // Recipients, stations, tags: completed from a list of the app's own.
        assertFalse(changes(TEXT or AUTO_COMPLETE))
    }

    @Test
    fun `a field with no text to correct is left alone`() {
        assertChanges(
            false,
            "terminal (Termux)" to InputType.TYPE_NULL,
            "terminal that asks for no suggestions only" to NO_SUGGESTIONS,
            "number" to InputType.TYPE_CLASS_NUMBER,
            "phone number" to InputType.TYPE_CLASS_PHONE,
            "password" to (TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            "Flutter without suggestions" to
                (TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or NO_SUGGESTIONS or AUTO_CORRECT),
            "password on a web page" to (TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
        )
    }

    @Test
    fun `a login box is known by its hint`() {
        for (hint in listOf(
            "Username", "User name", "Your username or e-mail", "User ID", "Email", "E-Mail-Adresse", "Host",
            "Server (optional)", "Promo code", "IBAN", "Benutzername", "website",
        )) {
            assertFalse(changes(TEXT, hint = hint, before = ""), hint)
        }
        for (hint in listOf(
            null, "", "Message", "What is on your mind?", "Title", "Ghost story", "Curly hair", "Observer",
            // A sentence, not the name of the field.
            "Tell the others why you would like to move to this server",
        )) {
            assertTrue(changes(TEXT, hint = hint, before = ""), hint)
        }
        // The hint only answers for the field that cannot be told from prose otherwise: a chat's message field is
        // one, whatever it is called.
        assertTrue(changes(TEXT or MULTI_LINE, hint = "Message this server"))
        assertTrue(changes(TEXT or AUTO_CORRECT, hint = "Add a website"))
    }

    @Test
    fun `code editors and terminals are known by their app`() {
        // Termux's text line and an editor built on sora-editor look like any other field.
        assertFalse(changes(TEXT, app = "com.termux", before = ""))
        assertFalse(changes(TEXT or MULTI_LINE, app = "com.rk.xededitor", before = ""))
        assertFalse(changes(TEXT or MULTI_LINE or AUTO_CORRECT, app = "com.foxdebug.acode", before = ""))
        assertTrue(changes(TEXT or MULTI_LINE, app = "com.termux.example", before = ""))
        assertTrue(mayChangeUnasked(InputAttributes.wrap(TEXT), packageName = null, hint = null, textBefore = ""))
    }

    @Test
    fun `text that reads as code is left alone in every field`() {
        val code = "for (int i = 0; i < n; i++) {\n    "
        for (type in listOf(TEXT, TEXT or MULTI_LINE, TEXT or WEB or MULTI_LINE or AUTO_CORRECT, TEXT or URI)) {
            assertTrue(changes(type, before = "I went home "))
            assertFalse(changes(type, before = code))
        }
    }

    @Test
    fun `a part of an address, a path or a handle is left alone`() {
        for (before in listOf(
            "github.com/", "see r/", "@", "ask @", "#", "~/src/", "C:\\", "https://example.com/my-", "/usr/lib/x-",
            "https://site.test/and/", "/etc/or/", "src/path/",
            "anna@web-", "www.my-", "WWW.my-", "color=", "yes/no,", "x_y-",
        )) {
            assertFalse(changes(TEXT or MULTI_LINE, before = before), before)
        }
        // A space ends it, and what else joins two words does not begin one.
        for (before in listOf(
            "", "github.com/ ", "@ ", "and/or ", "either this/", "yes/",
            "/\n", "well-", "(", "\"", "*", "Hi,", "3.", "awww.", "$",
        )) {
            assertTrue(changes(TEXT or MULTI_LINE, before = before), before)
        }
    }

    @Test
    fun leaveCommandOptionsAloneAndResumeAtTheNextWord() {
        for (before in listOf(
            "--", "git log --", "Use --no-", "Go with --keep-2-", "Try (\"--", "Try ‘--dry-",
        )) {
            assertFalse(changes(TEXT or MULTI_LINE or AUTO_CORRECT, before = before), before)
        }
        for (before in listOf(
            "git log --oneline ", "Use --no-ff, ", "-- ", "a--", "wait--", "---", "- ", "well-",
        )) {
            assertTrue(changes(TEXT or MULTI_LINE or AUTO_CORRECT, before = before), before)
        }
    }

    @Test
    fun keepOnlyTheFirstPackageAfterAnInstallCommand() {
        for (before in listOf(
            "Try apt install ", "npm i ", "Try pip install --user ", "pnpm add --save-dev ",
            "apt-get install -y xserver-", "pip3\tinstall\t", "brew reinstall ", "npm uninstall ",
        )) {
            assertFalse(changes(TEXT or MULTI_LINE or AUTO_CORRECT, before = before), before)
        }
        for (before in listOf(
            "Try to install ", "I will add ", "We need to remove ", "install ",
            "apt install xserver-common ", "Try npm install, ", "pip\ninstall ", "pip install\n",
            "pip install -y\n", "pip install\n --user ", "pip install pexpect and ", "my-pip install ",
        )) {
            assertTrue(changes(TEXT or MULTI_LINE or AUTO_CORRECT, before = before), before)
        }
    }

    @Test
    fun `two spaces do what the user has set, except where text is spelled exactly`() {
        fun acts(type: Int, app: String = "org.example", before: String = "I saw it ") =
            mayActOnDoubleSpace(InputAttributes.wrap(type), app, before)
        for (type in listOf(
            TEXT, TEXT or MULTI_LINE, TEXT or NAME, TEXT or ADDRESS or MULTI_LINE, TEXT or AUTO_COMPLETE, TEXT or URI,
            TEXT or WEB or MULTI_LINE or AUTO_CORRECT, TEXT or InputType.TYPE_TEXT_VARIATION_FILTER,
        )) {
            assertTrue(acts(type), "$type")
        }
        assertTrue(acts(TEXT, before = "https://x.com/a/status/1?s=46&t=AbC look at this "))
        for (type in listOf(
            InputType.TYPE_NULL, TEXT or EMAIL, TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, TEXT or WEB or MULTI_LINE,
        )) {
            assertFalse(acts(type), "$type")
        }
        assertFalse(acts(TEXT or MULTI_LINE, app = "com.termux"))
        assertFalse(acts(TEXT or MULTI_LINE, before = "for (int i = 0; i < n; i++) {\n    x "))
    }

    @Test
    fun `no space is written or taken in exact text`() {
        fun exact(type: Int, app: String = "org.example") = takesExactText(InputAttributes.wrap(type), app)
        assertTrue(exact(TEXT or WEB or MULTI_LINE))
        assertTrue(exact(TEXT or IME_MULTI_LINE))
        assertTrue(exact(TEXT or MULTI_LINE, app = "ru.iiec.pydroid3"))
        assertFalse(exact(TEXT or WEB or MULTI_LINE or AUTO_CORRECT))
        assertFalse(exact(TEXT))
        assertFalse(exact(TEXT or MULTI_LINE))
        assertFalse(exact(TEXT or NAME))
    }
}
