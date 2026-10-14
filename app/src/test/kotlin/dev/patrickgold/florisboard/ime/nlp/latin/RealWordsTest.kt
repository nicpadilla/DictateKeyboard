/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Real-word typos (keyboards project, phase 6): the rules of [RealWords] on their own, then the provider's use of
 * them on the shipped word list and tables — the strip at Space, and the revision once the next word is finished.
 * `DevSetReplayTest` measures what they are worth.
 */
class RealWordsTest {

    private val tuning = CorrectionReaders.Tuning()

    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    // `hine` stands in for a word one vowel away; `lone` is written by the list with a capital, as a name would be.
    private val freq = mapOf(
        "hone" to 176, "home" to 249, "bone" to 230, "hine" to 210, "hones" to 220, "honed" to 220, "hose" to 230,
        "gone" to 199, "lone" to 240, "rime" to 128, "time" to 250, "ur" to 171, "our" to 254,
    )

    private fun partners(typed: String, with: CorrectionReaders.Tuning = tuning) = RealWords.partners(
        typed, freq, { it != "lone" }, freq.keys.flatMapTo(HashSet()) { it.asIterable() }, ::keySq, with,
    )

    @Test
    fun `the partners are common words one typing slip away`() {
        // `home` a near key away, `bone` a near key a row down, `hine` another vowel; not `hones` or `honed`, its
        // endings, not `hose`, a far key, not `gone`, too rare, and not `lone`, a name.
        assertEquals(listOf("bone", "hine", "home"), partners("hone"))
        assertEquals(emptyList(), partners("hone", tuning.copy(realWordMinLength = 5)), "too short a typed word")
        assertEquals(emptyList(), partners("rime"), "a typed word rare enough to be meant")
        assertEquals(listOf("time"), partners("rime", tuning.copy(realWordTypedMinFreq = 0)))
        assertEquals(emptyList(), partners("ur"), "a chat spelling, written so on purpose")
    }

    @Test
    fun `endings are no slips to correct`() {
        assertTrue(RealWords.isEnding("case", "cases"))
        assertTrue(RealWords.isEnding("cared", "care"))
        assertTrue(RealWords.isEnding("nice", "nicer"))
        assertFalse(RealWords.isEnding("cat", "cast"), "a letter inside the word")
        assertFalse(RealWords.isEnding("bus", "bush"), "not an ending")
    }

    @Test
    fun `no swear word is a partner, nor a word with a first letter added or dropped`() {
        val words = mapOf(
            "duck" to 218, "fuck" to 244, "dock" to 206, "dick" to 226, "shot" to 241, "shit" to 245, "or" to 254,
            "for" to 254, "mall" to 211, "small" to 244,
        )
        fun partnersIn(typed: String, with: CorrectionReaders.Tuning = tuning) = RealWords.partners(
            typed, words, { true }, words.keys.flatMapTo(HashSet()) { it.asIterable() }, ::keySq, with,
        )
        assertEquals(listOf("dock"), partnersIn("duck"), "not `fuck` a key away, nor `dick` a vowel away")
        assertEquals(listOf("duck"), partnersIn("dock"))
        assertEquals(emptyList(), partnersIn("shot"))
        assertEquals(emptyList(), partnersIn("or"), "`for` adds a first letter")
        assertEquals(emptyList(), partnersIn("mall"))
        assertEquals(listOf("for"), partnersIn("or", tuning.copy(realWordFirstLetter = true)))
        assertEquals(listOf("small"), partnersIn("mall", tuning.copy(realWordFirstLetter = true)))
        assertTrue(RealWords.isFirstLetter("knot", "not"))
        assertTrue(RealWords.isFirstLetter("our", "your"))
        assertFalse(RealWords.isFirstLetter("hone", "home"))
        assertFalse(RealWords.isFirstLetter("cat", "cast"))
    }

    @Test
    fun `the strip offers the partner the words before favour clearly`() {
        val before = mapOf("hone" to 0.0, "home" to 5.0, "bone" to 1.0)
        val lead = RealWords.leadAtSpace("hone", listOf("bone", "home"), { before.getValue(it) }, tuning)
        assertEquals("home", lead?.word)
        assertEquals(5.0, lead?.margin)
        val unclear = mapOf("hone" to 0.0, "home" to 2.9, "bone" to 1.0)
        assertNull(RealWords.leadAtSpace("hone", listOf("bone", "home"), { unclear.getValue(it) }, tuning))
    }

    @Test
    fun `the partner must lead the words the strip offers too`() {
        // `yo` while `you` is typed: the strip offers `you`, which the words before expect more than `to`.
        val before = mapOf("yo" to 0.0, "to" to 4.0, "you" to 5.0, "your" to 3.0, "yolk" to 0.5)
        fun lead(rivals: List<String>) =
            RealWords.leadAtSpace("yo", listOf("to"), { before.getValue(it) }, tuning, rivals)
        assertNull(lead(listOf("yo", "you", "your")))
        assertNull(lead(listOf("yo", "your")), "by 1 nat over `your`: not enough")
        assertEquals(3.5, lead(listOf("yo", "yolk"))?.margin, "over a word the words before hardly expect")
        // The partner itself and the typed word in the strip are no rivals.
        assertEquals(4.0, lead(listOf("yo", "to"))?.margin)
    }

    @Test
    fun `a revision needs the words before and the next word both`() {
        val partners = listOf("in", "on")
        fun revision(before: Map<String, Double>, after: Map<String, Double>) =
            RealWords.revision("an", partners, { before.getValue(it) }, { after.getValue(it) }, tuning)?.word
        val none = mapOf("an" to 0.0, "in" to 0.0, "on" to 0.0)
        assertEquals("in", revision(none + ("in" to 5.0), none + ("in" to 2.0)))
        assertNull(revision(none + ("in" to 5.0), none + ("in" to 0.5)), "the next word says too little")
        assertNull(revision(none + ("in" to 2.0), none + ("in" to 5.0)), "the words before say too little")
        // The partner the two sides favour most is the one weighed: `in` leads on the words before, but the next
        // word speaks as strongly against it — "hiking in Sunday".
        assertNull(revision(none + ("in" to 5.0) + ("on" to 0.5), none + ("in" to -4.7) + ("on" to 1.0)))
        // As shipped the two margins need come to nothing more together; a sweep can ask for more.
        val both = tuning.copy(realWordBefore = 1.0, realWordTotal = 6.0)
        val before = none + ("in" to 2.0)
        fun after(margin: Double): (String) -> Double = { (none + ("in" to margin)).getValue(it) }
        assertEquals("in", RealWords.revision("an", partners, { before.getValue(it) }, after(4.5), both)?.word)
        assertNull(RealWords.revision("an", partners, { before.getValue(it) }, after(3.5), both))
    }

    // ── On the shipped word list and tables ──────────────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // The neighbour rule needs a keyboard; the evaluation's own stands in for one.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private fun composing(text: String, word: String): EditorContent {
        val range = EditorRange(text.length - word.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    private fun strip(prefix: String, word: String): List<SuggestionCandidate> = runBlocking {
        provider.suggest(Subtype.DEFAULT, composing(prefix + word, word), provider.maxCandidates, true, true)
    }

    private fun revision(text: String, next: String): WordRevision? =
        runBlocking { provider.revisionBefore(Subtype.DEFAULT, composing(text, next)) }

    @Test
    fun `the word the words before expect leads the strip, and Space leaves the typed one`() {
        val strip = strip("I just got ", "hone")
        assertEquals("home", strip.first().text.toString())
        assertNull(strip.firstOrNull { it.isEligibleForAutoCommit }, "nothing is taken at Space")
        // "a long walk": the strip offers it, though no revision follows with "after" (below).
        assertEquals("walk", strip("Let's go for a long ", "wall").first().text.toString())
        // Where Space takes another word already, that choice stands: `what's` is one slip from the listed `whats`.
        val whats = strip("So ", "whats")
        assertEquals("what's", whats.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString())
        assertEquals("whats", whats.first().text.toString(), "the typed word stays first, one tap from keeping it")
    }

    @Test
    fun `two letters lead no strip, and are still revised`() {
        // "I knew it": the words before favour `it` clearly, but two letters are most often the start of a longer word.
        assertNotEquals("it", strip("I knew ", "at").first().text.toString())
        val twoLetters = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = tuning.copy(realWordStripMinLength = 2)
        }
        val atTwo = runBlocking {
            twoLetters.suggest(Subtype.DEFAULT, composing("I knew at", "at"), twoLetters.maxCandidates, true, true)
        }
        assertEquals("it", atTwo.first().text.toString(), "with two letters allowed, `it` would lead")
        // Once the next word agrees, a slip of two letters is revised all the same: `od` for `of` in noisy taps.
        assertEquals("of", revision("Thinking od you", "you")?.revised)
    }

    @Test
    fun `a word is revised once the next word agrees`() {
        val home = revision("I just got hone from", "from")
        assertEquals("hone", home?.typed)
        assertEquals("home", home?.revised)
        assertEquals(11, home?.start)
        assertEquals(" ", home?.between)
        assertEquals("from", home?.next)
        assertEquals("job", revision("Congrats on the new jog at", "at")?.revised)
    }

    @Test
    fun `no revision where the next word disagrees or says nothing, or nothing else judges the word`() {
        assertNull(revision("Let's go hiking on Sunday", "Sunday"), "the next word speaks for `on`")
        assertNull(revision("Let's go for a long wall after", "after"), "the next word says nothing")
        assertNull(revision("hone from", "from"), "no words before")
        assertNull(revision("I just got Hone from", "from"), "a capital in mid-sentence")
        assertNull(revision("I just got hone, from", "from"), "a mark between the words")
        assertNull(revision("The grass was white with rime in", "in"), "a rare word, more often meant than slipped")
        assertNull(revision("Aww thanks, I love ur new", "new"), "a chat spelling")
        assertNull(revision("Please let em know", "know"), "`em` is meant, not `me`")
    }

    @Test
    fun `no revision adds or drops a first letter`() {
        // "spending our money": both sides favour `your`, which is `our` with a letter in front.
        assertNull(revision("We are not spending our money", "money"))
        val firstLetters = LatinLanguageProvider(ShippedHost(prefs)).apply {
            tuning = tuning.copy(realWordFirstLetter = true)
        }
        val content = composing("We are not spending our money", "money")
        val allowed = runBlocking { firstLetters.revisionBefore(Subtype.DEFAULT, content) }
        assertEquals("your", allowed?.revised, "with first letters allowed, it would be revised")
    }
}
