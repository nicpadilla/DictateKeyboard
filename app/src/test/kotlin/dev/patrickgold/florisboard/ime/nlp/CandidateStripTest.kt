package dev.patrickgold.florisboard.ime.nlp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidateStripTest {
    private val guess = WordSuggestionCandidate("cat")
    private val corrected = WordSuggestionCandidate("the", isEligibleForAutoCommit = true)

    @Test
    fun `cancel restores a correction and its eligibility for Space`() {
        val strip = CandidateStrip()
        val choices = listOf(corrected, WordSuggestionCandidate("teh"))
        strip.offer(choices)
        strip.preview(guess)
        assertTrue(strip.previewing)
        assertEquals(listOf(guess), strip.visible.value)
        strip.preview(null)
        assertFalse(strip.previewing)
        assertEquals(choices, strip.visible.value)
        assertTrue(strip.visible.value.first().isEligibleForAutoCommit)
    }

    @Test
    fun `an answer that arrives during the swipe wins over the previous answer on cancel`() {
        val strip = CandidateStrip()
        strip.offer(listOf(WordSuggestionCandidate("tea")))
        strip.preview(guess)
        strip.offer(listOf(corrected))
        strip.preview(WordSuggestionCandidate("dog"))
        assertEquals("dog", strip.visible.value.single().text)
        strip.preview(null)
        assertEquals(listOf(corrected), strip.visible.value)
    }

    @Test
    fun `changing fields drops the preview and the words it covered`() {
        val strip = CandidateStrip()
        strip.offer(listOf(corrected))
        strip.preview(guess)
        strip.clear()
        assertTrue(strip.visible.value.isEmpty())
        strip.preview(null)
        assertTrue(strip.visible.value.isEmpty())
        strip.offer(listOf(WordSuggestionCandidate("new")))
        assertEquals("new", strip.visible.value.single().text)
    }
}
