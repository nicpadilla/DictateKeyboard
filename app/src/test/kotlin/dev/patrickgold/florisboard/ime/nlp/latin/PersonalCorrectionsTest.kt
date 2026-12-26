package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.dictionary.LearnedWordEntry
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonalCorrectionsTest {
    @Test
    fun manualReplacementMustStayAtItsOriginalPosition() {
        val edit = ManualEdit()
        fun backspace() {
            for (i in 7 downTo 4) edit.deleting("becuase".take(i), 10)
        }
        backspace()
        assertEquals("becuase", edit.finished("because", 10))
        assertNull(edit.finished("because", 10))
        backspace()
        assertNull(edit.finished("because", 11))
        backspace()
        assertNull(edit.finished("between", 10))
        backspace()
        assertNull(edit.finished("becuases", 10))
        backspace()
        edit.reset()
        assertNull(edit.finished("because", 10))
    }

    @Test
    fun saveOnlyConfirmedChoicesAndForgetEitherSide() {
        var disk = emptyMap<String, String>()
        fun load() = StripChoices(disk) { disk = it }
        val choices = load()
        choices.picked("Becuase", "Because")
        assertTrue(disk.isEmpty())
        choices.picked("becuase", "because")
        assertEquals("because", load().preferred("Becuase"))
        load().forgetWord("Because")
        assertTrue(disk.isEmpty())
        repeat(2) {
            choices.picked("a1bc", "abcd")
            choices.picked("two words", "words")
            choices.picked("x", "example")
        }
        assertTrue(disk.isEmpty())
        repeat(2) { choices.picked("bri", "bright") }
        load().forget("bri")
        assertNull(load().preferred("bri"))
        choices.clear()
        assertTrue(disk.isEmpty())
    }

    @Test
    fun savedHistoryHasAFixedLimit() {
        val choices = StripChoices()
        repeat(160) { n ->
            val word = "word" + ('a' + n / 26) + ('a' + n % 26)
            repeat(2) { choices.picked(word, "spelling") }
        }
        assertEquals(128, choices.entries.value.size)
        assertNull(choices.preferred("wordaa"))
    }

    @Test
    fun reviewSkipsNamesOtherLanguagesAndPersonalWords() {
        val table = EnglishTypingCorrections.Table(
            mapOf("becuase" to "because", "cleary" to "clearly", "icecream" to "ice cream"), setOf("cleary"),
        )
        fun review(word: String, lang: String = "en", promoted: Boolean = false) = LearnedWordsStore.likelySlip(
            LearnedWordEntry(word = word, key = word.lowercase(), lang = lang, count = 2, lastUsed = 100, promoted = promoted),
            table,
        )
        assertEquals("because", review("becuase"))
        assertNull(review("becuase", promoted = true))
        assertNull(review("becuase", lang = "fr"))
        assertNull(review("Becuase"))
        assertNull(review("cleary"))
        assertNull(review("icecream"))
        assertNull(review("keyboard"))
    }

    @Test
    fun longSearchRejectsNoiseAndCountsTranspositionsOnce() {
        val index = LongSpellings(listOf("disappointment", "accommodation"))
        assertEquals(1, spellingDistance("becuase", "because"))
        assertEquals("accommodation", index.suggest("accommadashun", emptyList()))
        assertEquals("disappointment", index.suggest("dissapiontmeant", emptyList()))
        assertNull(index.suggest("aaaaabbbbbb", emptyList()))
        assertNull(index.suggest("dissapiontmeant1", emptyList()))
    }
}
