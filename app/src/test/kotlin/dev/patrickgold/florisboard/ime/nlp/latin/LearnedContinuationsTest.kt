package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.ime.dictionary.LearnedBigramEntry
import dev.patrickgold.florisboard.ime.dictionary.LearnedPairs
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
            "casper" to 2, "CASPER" to 2, "Casper" to 3, "O'Shea" to 1, "O’Shea" to 1, "once" to 1,
        )
        val row = LearnedContinuations(pairs, "en")
        assertEquals(listOf("Casper", "O'Shea"), row.ranked.map { it.spelling })
        assertEquals(7, row["casper"]?.count)
        assertEquals("O'Shea", row.completing("o'")?.spelling)
        assertNull(row.completing("on"))
        assertNull(row.completing("casper"))
        assertTrue(row.matches(pairs, "en"))
        assertFalse(row.matches(pairs + ("Katie" to 3), "en"))
        assertFalse(row.matches(pairs, "de"))
    }

    @Test
    fun oneLetterKeepsOnlyAVisiblePredictionAndTwoCanFindMore() {
        val row = LearnedContinuations(
            mapOf("him" to 6, "you" to 5, "her" to 4, "Cassandra" to 3), "en",
        )
        assertEquals("him", row.completing("h")?.spelling)
        assertNull(row.completing("c"))
        assertEquals("Cassandra", row.completing("ca")?.spelling)
    }

    @Test
    fun keepDistinctSpellingsOutsideEnglish() {
        val row = LearnedContinuations(mapOf("Morgen" to 4, "morgen" to 2), "de")
        assertEquals(listOf("Morgen", "morgen"), row.ranked.map { it.spelling })
    }

    @Test
    fun aHiddenSlipCannotReturnAsACapitalizedPrediction() {
        fun pair(before: String, word: String) =
            LearnedBigramEntry(prev = before, word = word, lang = "en", count = 3, lastUsed = 1)
        val rows = listOf(pair("say", "Becuase"), pair("becuase", "now"), pair("call", "Casper"))
        val pairs = LearnedPairs("en", rows, setOf("becuase"))
        assertEquals(mapOf("Casper" to 3), pairs.after("call"))
        assertTrue(pairs.after("becuase").isEmpty())
        assertTrue(pairs.after("say").isEmpty())
        assertTrue(pairs.before("becuase").isEmpty())
        assertTrue(pairs.before("now").isEmpty())
        pairs.note("say", "BECUASE")
        pairs.note("becuase", "now")
        assertTrue(pairs.after("say").isEmpty())
        assertTrue(pairs.before("now").isEmpty())
    }

    @Test
    fun updatingAPairChangesOnlyItsTwoRowsAndKeepsPastResultsIntact() {
        fun pair(previous: String, word: String) =
            LearnedBigramEntry(prev = previous, word = word, lang = "en", count = 2, lastUsed = 1)
        val rows = listOf(pair("call", "O'Shea"), pair("call", "o’shea"), pair("tell", "O’Shea"), pair("ask", "May"))
        val pairs = LearnedPairs("en", rows)
        val old = pairs.after("call")
        val oldCounts = pairs.before("o'shea")
        val unaltered = pairs.after("ask")
        assertEquals(mapOf("O'Shea" to 2, "o’shea" to 2), old)
        assertEquals(mapOf("call" to 4, "tell" to 2), oldCounts)
        pairs.note("call", "O'Shea")
        pairs.note("call", "May")
        assertSame(unaltered, pairs.after("ask"))
        assertEquals(mapOf("O'Shea" to 3, "o’shea" to 2, "May" to 1), pairs.after("call"))
        assertEquals(mapOf("call" to 5, "tell" to 2), pairs.before("o'shea"))
        assertEquals(mapOf("ask" to 2, "call" to 1), pairs.before("may"))
        assertEquals(mapOf("O'Shea" to 2, "o’shea" to 2), old)
        assertEquals(4, oldCounts["call"])
        assertTrue(pairs.after("called").isEmpty())
        val call = pairs.after("call")
        pairs.note("call", "May")
        assertEquals(1, call["May"])
        assertEquals(2, pairs.after("call")["May"])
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
