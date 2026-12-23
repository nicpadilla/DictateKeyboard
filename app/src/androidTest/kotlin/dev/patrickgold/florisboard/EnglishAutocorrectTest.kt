package dev.patrickgold.florisboard

import android.text.InputType
import android.text.TextUtils
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.UserDictionaryEntry
import dev.patrickgold.florisboard.ime.editor.AbstractEditorInstance
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.ImeOptions
import dev.patrickgold.florisboard.ime.editor.InputAttributes
import dev.patrickgold.florisboard.ime.editor.capitalizationInputFlags
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.lib.FlorisLocale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the actual provider, preference store, packaged dictionary, and async suggestion manager. */
@RunWith(AndroidJUnit4::class)
class EnglishAutocorrectTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs by FlorisPreferenceStore
    private val editor by context.editorInstance()
    private val manager by context.nlpManager()
    private val subtypes by context.subtypeManager()
    private val provider = LatinLanguageProvider(context)
    private val english = Subtype.DEFAULT.copy(primaryLocale = FlorisLocale.from("en"))

    @Before
    fun prepare() {
        runBlocking {
            prefs.suggestion.enabled.set(true)
            prefs.suggestion.autoCorrect.set(true)
            prefs.suggestion.multilingualTyping.set(false)
            prefs.correction.autoCapitalization.set(true)
            prefs.dictionary.enableFlorisUserDictionary.set(true)
            provider.preload(english)
        }
    }

    @After
    fun reset() {
        manager.clearSuggestions()
        publishEditorContent(EditorContent.Unspecified)
    }

    // Feed editor snapshots without adding a test-only setter to the production input service.
    @Suppress("UNCHECKED_CAST")
    private fun publishEditorContent(content: EditorContent) {
        val field = AbstractEditorInstance::class.java.getDeclaredField("_activeContentFlow")
        field.isAccessible = true
        (field.get(editor) as MutableStateFlow<EditorContent>).value = content
    }

    private fun composing(word: String, before: String = ""): EditorContent {
        val text = before + word
        return EditorContent(
            text, 0, EditorRange(text.length, text.length),
            EditorRange(before.length, text.length), EditorRange(before.length, text.length),
        )
    }

    private fun suggestions(word: String) = runBlocking {
        provider.suggest(english, composing(word), 8, allowPossiblyOffensive = true, isPrivateSession = false)
    }

    @Test
    fun correctsCommonErrorsAndKeepsTheTypedSpellingAvailable() {
        for ((typed, expected) in mapOf(
            "teh" to "the", "Thsi" to "This", "becuase" to "because", "recieve" to "receive",
            "dont" to "don't", "youre" to "you're", "doesnt" to "doesn't", "couldnt" to "couldn't",
            "im" to "I'm", "ive" to "I've", "theyre" to "they're", "weve" to "we've",
        )) {
            val candidates = suggestions(typed)
            assertEquals(typed, expected, candidates.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString())
            assertTrue("Original spelling missing: $typed", candidates.any { it.text.toString() == typed })
            assertEquals("Only one automatic choice for $typed", 1, candidates.count { it.isEligibleForAutoCommit })
        }
    }

    /**
     * v3: a misspelling no word begins with is answered at once, the typed spelling and the fix and nothing
     * else, so the fix is there for a quick Space. `occured` is in the bundled misspelling table.
     */
    @Test
    fun aFixWithNothingToCompleteIsAnsweredAtOnce() {
        val candidates = suggestions("occured")
        assertEquals(listOf("occured", "occurred"), candidates.map { it.text.toString() })
        assertEquals("occurred", candidates.single { it.isEligibleForAutoCommit }.text.toString())
    }

    /**
     * v3: a misspelling that also begins a real word must not cost the strip its completions. `witho` is in
     * the bundled misspelling table (→ with) and is how `without` begins; `im` is a hand-picked entry and how
     * `important` begins.
     */
    @Test
    fun aFixLeadsTheStripWithoutEmptyingIt() {
        for ((typed, fix, completion) in listOf(
            Triple("witho", "with", "without"),
            Triple("im", "I'm", "important"),
        )) {
            val candidates = suggestions(typed)
            assertEquals(typed, typed, candidates[0].text.toString())
            assertEquals(typed, fix, candidates[1].text.toString())
            assertEquals("Only the fix is automatic for $typed", fix, candidates.single { it.isEligibleForAutoCommit }.text.toString())
            assertTrue("Completion missing for $typed: $candidates", candidates.any { it.text.toString() == completion })
        }
    }

    @Test
    fun leavesAmbiguousEnglishWordsAlone() {
        for (word in listOf("its", "were", "well", "ill", "hell", "shell", "shed", "wed", "cant", "wont", "lets", "form")) {
            assertNull(word, suggestions(word).firstOrNull { it.isEligibleForAutoCommit })
        }
    }

    @Test
    fun respectsTheAutocorrectAndCapitalizationSwitches() {
        runBlocking { prefs.suggestion.autoCorrect.set(false) }
        assertFalse(suggestions("dont").any { it.isEligibleForAutoCommit })
        runBlocking {
            prefs.suggestion.autoCorrect.set(true)
            prefs.correction.autoCapitalization.set(false)
        }
        assertEquals("i'm", suggestions("im").first { it.isEligibleForAutoCommit }.text.toString())
    }

    @Test
    fun preservesAnExplicitlySavedPersonalSpelling() {
        val dm = DictionaryManager.default()
        dm.loadUserDictionariesIfNecessary()
        val dao = requireNotNull(dm.florisUserDictionaryDao())
        dao.insert(UserDictionaryEntry(0, "teh", 255, "en", null))
        try {
            assertFalse(suggestions("teh").any { it.isEligibleForAutoCommit })
        } finally {
            dao.queryExact("teh", FlorisLocale.from("en")).forEach { dao.delete(it) }
        }
    }

    @Test
    fun stalePartialWordSuggestionCannotReplaceMoreRecentTyping() = runBlocking {
        val source = composing("teh")
        publishEditorContent(source)
        manager.suggest(subtypes.activeSubtype, source)
        withTimeout(10_000) {
            while (manager.getAutoCommitCandidate() == null) delay(10)
        }
        assertEquals("the", manager.getAutoCommitCandidate()?.text?.toString())
        publishEditorContent(composing("tehran"))
        assertNull(manager.getAutoCommitCandidate())
        publishEditorContent(composing("teh", "another "))
        assertNull(manager.getAutoCommitCandidate())
    }

    @Test
    fun androidCapitalizesProseButLeavesSearchAndAddressFieldsAlone() {
        fun caps(text: String, variation: Int = 0, action: ImeOptions.Action = ImeOptions.Action.DONE): Int =
            TextUtils.getCapsMode(
                text, text.length,
                capitalizationInputFlags(InputAttributes.wrap(InputType.TYPE_CLASS_TEXT or variation), action, null),
            )
        // Android reports CAP_WORDS at the start of a paragraph even when only CAP_SENTENCES
        // was requested. The keyboard treats either nonzero result as automatic shift.
        assertTrue(caps("") != 0)
        assertTrue(caps("Hello. ") != 0)
        assertEquals(0, caps("Hello "))
        assertEquals(0, caps("", action = ImeOptions.Action.SEARCH))
        assertEquals(0, caps("", variation = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertEquals(0, caps("", variation = InputType.TYPE_TEXT_VARIATION_PASSWORD))
    }
}
