package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.dictionary.LearnedBigramEntry
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LearnedContinuationsTest {
    @Test
    fun repeatedPairsShareOneSlotAndKeepTheMostCommonSpelling() {
        val pairs = mapOf(
            "call casper" to 2, "call CASPER" to 2, "call Casper" to 3, "call O'Shea" to 1,
            "call O’Shea" to 1, "call once" to 1, "called elsewhere" to 20,
        )
        val row = LearnedContinuations(pairs, "call", "en")
        assertEquals(listOf("Casper", "O'Shea"), row.ranked.map { it.spelling })
        assertEquals(7, row["casper"]?.count)
        assertEquals("O'Shea", row.completing("o'")?.spelling)
        assertNull(row.completing("on"))
        assertNull(row.completing("casper"))
        assertTrue(row.matches(pairs, "call", "en"))
        assertFalse(row.matches(pairs + ("call Katie" to 3), "call", "en"))
        assertFalse(row.matches(pairs, "called", "en"))
        assertFalse(row.matches(pairs, "call", "de"))
    }

    @Test
    fun oneLetterKeepsOnlyAVisiblePredictionAndTwoCanFindMore() {
        val row = LearnedContinuations(
            mapOf("with him" to 6, "with you" to 5, "with her" to 4, "with Cassandra" to 3), "with", "en",
        )
        assertEquals("him", row.completing("h")?.spelling)
        assertNull(row.completing("c"))
        assertEquals("Cassandra", row.completing("ca")?.spelling)
    }

    @Test
    fun keepDistinctSpellingsOutsideEnglish() {
        val row = LearnedContinuations(mapOf("mit Morgen" to 4, "mit morgen" to 2), "mit", "de")
        assertEquals(listOf("Morgen", "morgen"), row.ranked.map { it.spelling })
    }

    @Test
    fun aHiddenSlipCannotReturnAsACapitalizedPrediction() {
        fun pair(before: String, word: String) =
            LearnedBigramEntry(prev = before, word = word, lang = "en", count = 3, lastUsed = 1)
        val rows = listOf(pair("say", "Becuase"), pair("becuase", "now"), pair("call", "Casper"))
        assertEquals(mapOf("call Casper" to 3), LearnedWordsStore.visiblePairs(rows, setOf("becuase")))
        assertEquals(3, LearnedWordsStore.visiblePairs(rows, emptySet()).size)
    }

    @Test
    fun oneLetterCannotDisplaceTheTypedWordOrTheChoiceForSpace() {
        val offer = WordSuggestionCandidate("Casper", isLearned = true)
        val first = WordSuggestionCandidate("can")
        val next = WordSuggestionCandidate("could")
        val typed = WordSuggestionCandidate("c")
        val fix = WordSuggestionCandidate("see", isEligibleForAutoCommit = true)
        for (third in listOf(typed, fix)) {
            val strip = listOf(first, next, third)
            assertSame(strip, withLearnedCompletion(strip, "c", offer))
        }
        val strip = listOf(first, next, WordSuggestionCandidate("come"), WordSuggestionCandidate("casper"))
        assertSame(strip, withLearnedCompletion(strip, "ca", offer, preferred = "come"))
        val updated = withLearnedCompletion(strip, "c", offer)
        assertEquals(listOf("can", "could", "Casper", "come"), updated.map { it.text })
        assertSame(offer, updated[2])
        assertTrue(updated.none { it.isEligibleForAutoCommit })
    }
}
