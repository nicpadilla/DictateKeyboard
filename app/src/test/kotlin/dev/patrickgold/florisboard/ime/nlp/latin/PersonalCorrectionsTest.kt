package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.dictionary.LearnedWordEntry
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PersonalCorrectionsTest {
    @Test
    fun recentSpellingsNeedWholeKnownWordsInThisParagraph() {
        fun find(before: String, typed: String = "plan") =
            RecentSpelling.find(typed, before) { it in setOf("plane", "planet", "blink") }
        assertEquals("plane", find("A plane, then a "))
        assertEquals("planet", find("Planet Earth is a "))
        assertEquals("blink", find("Cats blink slowly. Now ", "blnk"))
        for (before in listOf(
            "Plane\nNext ", "Plane\rNext ", "Plane " + "x".repeat(160) + " ",
            "Visit https://plane.example/ then ", "Contact plane@example.org or ", "Run `plane` and ",
            "Ask @plane or ", "Check #plane and ", "The plane_id is ", "Planers or ", "Plankton and ",
        )) assertNull(find(before), before)
    }

    @Test
    fun keepTheShorterCompletionAndStrongPhrases() {
        val pairs = object : NgramCounts {
            private val counts = mapOf(
                "movie theater" to 38L, "it seriously" to 19L, "is green" to 11L, "a cone" to 17L, "a consumer" to 103L,
                "their contributions" to 42L, "is driven" to 68L,
            )
            override val size = counts.size
            override fun countOf(key: String) = counts[key] ?: 0L
        }
        assertTrue(RecentSpelling.keep("miss", "mission", "missions", emptyMap(), null, pairs))
        assertTrue(RecentSpelling.keep("stati", "station", "stationery", emptyMap(), null, pairs))
        assertTrue(RecentSpelling.keep("th", "theater", "this", emptyMap(), "movie", pairs))
        assertTrue(RecentSpelling.keep("ser", "seriously", "serious", emptyMap(), "it", pairs))
        assertTrue(RecentSpelling.keep("gr", "green", "grass", emptyMap(), "is", pairs))
        assertFalse(RecentSpelling.keep("cons", "cone", "conservatory", emptyMap(), "a", pairs))
        assertFalse(RecentSpelling.keep("cons", "consumer", "conservatory", emptyMap(), "a", pairs))
        assertTrue(RecentSpelling.keep("contr", "contributions", "contributing", emptyMap(), "their", pairs))
        assertTrue(RecentSpelling.keep("driv", "driving", "driver", emptyMap(), "is", pairs))
        assertFalse(RecentSpelling.keep("driv", "driving", "driven", emptyMap(), "is", pairs))
        assertFalse(RecentSpelling.keep("chea", "cheating", "cheated", emptyMap(), "being", pairs))
    }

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
        fun load() = StripChoices(disk) { words, _, _ -> disk = words }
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

    @Test
    fun onlyTheExactWordBeforeOneSpaceCanResume() {
        val edit = ManualEdit()
        edit.spaced("florbid", 3)
        assertNull(edit.removeSpace("xx florbid ", 12))
        edit.spaced("florbid", 3)
        assertNull(edit.removeSpace("xx florida ", 11))
        edit.spaced("florbid", 3)
        assertEquals("florbid", edit.removeSpace("xx florbid ", 11))
        assertNull(edit.removeSpace("xx florbid ", 11))
        edit.spaced("florbid", 3)
        edit.reset()
        assertNull(edit.removeSpace("xx florbid ", 11))
    }

    @Test
    fun aGroupRemovalClearsBothSidesOfChoicesAndSavesOnce() {
        var writes = 0
        val choices = StripChoices(
            saved = mapOf("florbid" to "florida", "tehm" to "them", "wrok" to "work"),
            manualOnly = setOf("florbid"), automatic = setOf("tehm", "wrok"),
        ) { _, _, _ -> writes++ }
        choices.picked("stroe", "store")
        choices.forgetWords(listOf("Florida", "TEHM", "Store"))
        assertEquals(1, writes)
        assertEquals(mapOf("wrok" to "work"), choices.entries.value)
        assertEquals(setOf("wrok"), choices.automaticKeys.value)
        assertTrue(choices.suggestionOnly.value.isEmpty())
        choices.picked("stroe", "store")
        assertNull(choices.preferred("stroe"))
    }

    @Test
    fun thirdMatchingChoiceCanBeDisabledAndForgotten() {
        var words = emptyMap<String, String>()
        var trusted = emptySet<String>()
        var blocked = emptySet<String>()
        fun reload() = StripChoices(words, trusted, blocked) { w, t, b ->
            words = w
            trusted = t
            blocked = b
        }
        val choices = reload()
        repeat(2) { choices.picked("florbid", "Florida") }
        assertNull(choices.automatic("florbid"))
        reload().picked("florbid", "Florida")
        assertEquals("florida", reload().automatic("Florbid"))
        reload().setSuggestionOnly("Florbid", "Florida", true)
        repeat(3) { reload().picked("florbid", "Florida") }
        assertNull(reload().automatic("florbid"))
        assertEquals("florida", reload().preferred("florbid"))
        reload().setSuggestionOnly("florbid", "florida", false)
        reload().picked("florbid", "Florida")
        assertEquals("florida", reload().automatic("Florbid"))
        reload().picked("florbid", "florid")
        assertNull(reload().automatic("florbid"))
        reload().clear()
        assertTrue(words.isEmpty() && trusted.isEmpty() && blocked.isEmpty())
    }

    @Test
    fun keepingTheOriginalClearsOneOffPicksAndRestrictsSavedChanges() {
        val choices = StripChoices()
        choices.picked("florbid", "Florida")
        choices.picked("Florbid", "florbid")
        choices.picked("florbid", "Florida")
        assertNull(choices.preferred("florbid"))
        repeat(2) { choices.picked("florbid", "Florida") }
        assertEquals("florida", choices.automatic("florbid"))
        choices.picked("Florbid", "Florbid")
        assertTrue("florbid" in choices.suggestionOnly.value)
        assertEquals("florida", choices.preferred("florbid"))
        repeat(3) { choices.picked("florbid", "Florida") }
        assertNull(choices.automatic("florbid"))
        choices.forget("florbid")
        assertNull(choices.preferred("florbid"))
        assertTrue(choices.suggestionOnly.value.isEmpty())
    }

    @Test
    fun prefixesShortWordsAndUnrelatedChoicesNeverBecomeAutomatic() {
        val choices = StripChoices()
        for ((typed, selected) in mapOf("bri" to "bright", "read" to "reading", "form" to "calendar")) {
            repeat(4) { choices.picked(typed, selected) }
            assertNull(choices.automatic(typed), typed)
        }
    }

    @Test
    fun alternateSpellingsLeaveValidWordsAndCloseChoicesAlone() {
        val words = listOf("field", "speed", "steak", "stick", "noise", "nose", "feel", "knock", "berries", "spring")
        val index = LowerIndex.of("en", words.associateWith { 200 })
        fun suggest(typed: String, current: String? = null) =
            SpellingAlternatives.suggest(typed, current, index, null, NgramIndex.EMPTY)
        assertEquals("field", suggest("feald"))
        assertEquals("speed", suggest("spead"))
        assertEquals("feel", suggest("pheel"))
        assertEquals("knock", suggest("knok"))
        assertEquals("berries", suggest("berrys"))
        assertNull(suggest("steack", "steak"))
        assertNull(suggest("nouse", "noise"))
        assertNull(suggest("sping", "spring"))
        assertNull(suggest("field"))
        assertNull(suggest("fe4ld"))
        assertNull(suggest("a feald"))
    }

    @Test
    fun neighbouringKeysRecoverWordsWithFewSharedTriples() {
        val index = LongSpellings(listOf("announcement", "particularly"))
        assertEquals("announcement", index.suggest("annpunxwnent", emptyList(), null))
        assertEquals("particularly", index.suggest("psrricukarky", emptyList(), null))
        assertNull(index.suggest("aznpunxwnent", emptyList(), null))
    }
}
