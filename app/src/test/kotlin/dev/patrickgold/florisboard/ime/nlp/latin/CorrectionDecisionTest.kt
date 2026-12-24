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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What becomes of an English word the list does not hold, on small dictionaries of its own; `DevSetReplayTest` and
 * `AutocorrectEvalTest` measure what the decision is worth.
 */
class CorrectionDecisionTest {

    /** A dictionary of the words a test needs, their letters judged by the whole English list as on the keyboard. */
    private fun dictionary(vararg words: Pair<String, Int>): CorrectionDecision.Words {
        val freq = words.toMap()
        val sorted = freq.keys.sorted().toTypedArray()
        val index = TouchBeamDecoder.PrefixIndex(sorted, IntArray(sorted.size) { freq.getValue(sorted[it]) })
        return CorrectionDecision.Words(freq, ('a'..'z').toSet() + '\'', index, letters)
    }

    private val everyday = dictionary(
        "ape" to 189, "change" to 246, "changes" to 242, "dread" to 191, "dream" to 237, "dreams" to 230,
        "explain" to 236, "explains" to 225, "extensions" to 204, "launch" to 200, "lunch" to 230,
        "outing" to 184, "putting" to 234, "sum" to 209, "summer" to 239, "summit" to 215,
        "because" to 250, "become" to 240, "becomes" to 230, "cause" to 235, "beach" to 225,
    )

    /** Key distances on the measuring stand's QWERTY: beside each other 1, the keys above or below about 1.6. */
    private fun keySq(a: Char, b: Char): Float? {
        val (ax, ay) = EvalKeyboard.centres[a] ?: return null
        val (bx, by) = EvalKeyboard.centres[b] ?: return null
        return (ax - bx) * (ax - bx) + (ay - by) * (ay - by)
    }

    private fun decide(
        typed: String,
        words: CorrectionDecision.Words = everyday,
        expected: Map<String, Double>? = null,
        taps: FloatArray? = null,
        mayBecome: (Reading) -> Boolean = { true },
        isNamesSpelling: (Reading) -> Boolean = { true },
        splits: Double? = null,
        checkCancelled: () -> Unit = {},
    ): CorrectionDecision.Outcome = CorrectionDecision.decide(
        typed = UnlistedWord(
            typed, typed, taps, EvalKeyboard.layout.takeIf { taps != null }, hasContext = expected != null,
        ),
        words = words,
        sqDistance = ::keySq,
        contextScore = { expected?.get(it) ?: 0.0 },
        chance = EvalKeyboard.chanceOf(words.freq, expected.orEmpty()),
        before = listOfNotNull(EvalKeyboard.BEFORE.takeIf { expected != null }),
        rules = Rules(mayBecome, isNamesSpelling),
        splitContext = splits?.let(::everyPairAt),
        checkCancelled = checkCancelled,
    )

    /** The tables' word for every two words side by side. */
    private fun everyPairAt(score: Double): (first: String) -> (second: String) -> Double = { _ -> { _ -> score } }

    private fun lead(typed: String, expected: Map<String, Double>? = null) = decide(typed, expected = expected).decision

    private fun CorrectionDecision.Outcome.taken(strength: AutoCorrectStrength = AutoCorrectStrength.BALANCED) =
        decision?.takeIf { it.isTakenAt(strength) }?.lead

    /** Taps at the key centres of [typed], but the one at [at] moved [by] key widths to the side. */
    private fun taps(typed: String, at: Int = 0, by: Float = 0f) =
        EvalKeyboard.tapsFor(typed).apply { this[2 * at] += by }

    @Test
    fun `a dropped last letter is read as the word it ends`() {
        val decision = lead("drea")
        assertEquals("dream", decision?.lead)
        assertEquals(AutoCommitGate.Path.SPELLING, decision?.path)
        // Four letters say little by themselves; after "I had a" they are enough.
        assertEquals("dream", decide("drea", expected = mapOf("dream" to 2.0)).taken())
    }

    @Test
    fun `a key pressed twice beats a neighbour one row down`() {
        // `changes` is one slip away too (e above s), but the last tap was in the middle of the e.
        assertEquals("change", decide("changee", taps = taps("changee")).taken())
    }

    @Test
    fun `a word cut short is completed when the words before expect it`() {
        // Alone, `summ` may as well be `sum` with an m too many, and nothing is clear enough to be taken.
        val alone = decide("summ")
        assertEquals(setOf("sum", "summer"), alone.readings.take(2).map { it.text }.toSet())
        assertNull(alone.taken(), "confidence ${alone.decision?.confidence}")
        // After "this", `summer` is what the typed letters were on their way to.
        val afterThis = lead("summ", mapOf("summer" to 5.0))
        assertEquals("summer", afterThis?.lead)
        assertEquals(AutoCommitGate.Path.COMPLETION, afterThis?.path)
    }

    @Test
    fun `the base form beats its endings unless the context asks for one`() {
        assertEquals("explain", lead("explai")?.lead)
        assertEquals("explain", lead("explai", mapOf("explains" to 1.0))?.lead, "a letter less is still likelier")
        assertEquals("explains", lead("explai", mapOf("explains" to 5.0))?.lead)
    }

    @Test
    fun `a contraction's stem is left as typed`() {
        // The apostrophe typed next ends the composing word, and a fix taken there would leave "hand't".
        assertNull(decide("hadn", dictionary("hadn't" to 227, "hand" to 244)).decision)
        assertEquals("hand", decide("hadn", dictionary("hand" to 244)).decision?.lead, "an ordinary slip otherwise")
        assertEquals("hand", decide("hadn", dictionary("hadn't" to 227, "hand" to 244)).readings.first().text)
    }

    @Test
    fun `the words before decide between two slips`() {
        // An extra i beside the u, or an i for an a: frequency says lunch, "the rocket's" would say launch.
        assertEquals("lunch", lead("liunch")?.lead)
        assertEquals("launch", lead("liunch", mapOf("launch" to 5.0))?.lead)
    }

    @Test
    fun `a short word no slip explains is kept`() {
        // `ape` is `jape` without a j nowhere near the a: keeping the word as typed reads better.
        val jape = decide("jape")
        assertEquals("ape", jape.decision?.lead)
        assertNull(jape.taken(AutoCorrectStrength.AGGRESSIVE), "confidence ${jape.decision?.confidence}")
    }

    @Test
    fun `more than two slips are only believed where the taps bear them out`() {
        val words = dictionary("tomorrow" to 242, "they" to 253)
        fun rivals(typed: String, taps: FloatArray?) =
            decide(typed, words, taps = taps).readings.filter { it.isRival }.map { it.text }
        // r beside t, n beside m, i beside o.
        assertEquals(listOf("tomorrow"), rivals("ronirrow", taps("ronirrow")))
        assertEquals(emptyList(), rivals("ronirrow", taps = null), "nothing says that the keys were missed")
        assertTrue(decide("rgry", words, taps = taps("rgry")).readings.any { it.text == "they" }, "found, and offered")
        assertEquals(emptyList(), rivals("rgry", taps("rgry")), "all letters but one wrong")
    }

    @Test
    fun `three slips are believed in a long word, and only there`() {
        // n for m, a second o for the o of `mor`, q for w: no key was missed by a little, and it is still that word.
        val words = dictionary("tomorrow" to 242, "tomatoes" to 215, "throw" to 236, "there" to 252)
        assertEquals("tomorrow", decide("tommorqo", words, expected = mapOf("tomorrow" to 2.0)).decision?.lead)
        assertEquals(emptyList(), decide("threqws", words).readings.filter { it.isRival && it.slips.edits > 2 })
        // Nor where the word goes on, or something nearer explains it.
        val investigate = dictionary("investigate" to 205, "investigated" to 201)
        assertNotEquals("investigate", decide("investig", investigate).decision?.lead)
        assertTrue(decide("tomatose", words).readings.all { it.slips.edits <= 2 }, "`tomatoes` is nearer")
    }

    @Test
    fun `the next word is weighed with the rest, once it is there`() {
        val words = dictionary("talk" to 245, "take" to 252, "taken" to 243)
        val chance = mapOf("talk" to -9.0, "take" to -5.0, "taken" to -3.0)
        val alone = decide("takn", words)
        fun after(own: Double) = alone.withNextWord { word -> chance[word.last()] ?: own }
        assertEquals("taken", after(-7.0)?.lead, "\"over\" follows it far more often")
        assertTrue(after(-7.0)!!.confidence > after(-3.0)!!.confidence, "less where it follows the typed word as well")
        val same = alone.withNextWord { -4.0 }!!
        assertEquals(alone.decision!!.lead, same.lead)
        assertEquals(alone.decision!!.confidence, same.confidence, 1e-9, "a word that follows all alike says nothing")
        assertNull(decide("hadn", dictionary("hadn't" to 227, "hand" to 244)).withNextWord { -4.0 }, "nothing to weigh")
    }

    @Test
    fun `a word with one more s may be its plural, unless it ends in s already`() {
        val aliens = dictionary("alien" to 200, "cops" to 229)
        assertTrue(decide("aliens", aliens).readings.single { it.text == "alien" }.losesItsS)
        assertFalse(decide("copss", aliens).readings.single { it.text == "cops" }.losesItsS)
    }

    @Test
    fun `a long word one far key from a word is still corrected`() {
        // No taps, but nobody means to type ten letters that are one key from a word this sentence may well hold.
        assertEquals("extensions", decide("extentions", expected = mapOf("extensions" to 1.0)).taken())
    }

    @Test
    fun `the taps and the letters are weighed on one scale`() {
        // A tap in the middle of the p was meant for it, and a letter of `putting` is missing. One at the edge towards
        // the o was as likely meant for that.
        assertEquals("putting", decide("puting", taps = taps("puting")).decision?.lead)
        val byTheO = decide("puting", taps = taps("puting", by = -0.48f), expected = mapOf("outing" to 3.0)).decision
        assertEquals("outing", byTheO?.lead)
        assertEquals(AutoCommitGate.Path.TOUCH, byTheO?.path)
    }

    @Test
    fun `a stricter strength takes part of what a looser one takes`() {
        val typed = listOf("drea", "changee", "summ", "explai", "liunch", "jape", "extentions", "puting", "becuaes")
        val taken = AutoCorrectStrength.entries.associateWith { level ->
            typed.filter { decide(it).taken(level) != null }.toSet()
        }
        val (cautious, balanced, aggressive) = AutoCorrectStrength.entries.map { taken.getValue(it) }
        assertTrue(balanced.containsAll(cautious) && aggressive.containsAll(balanced), "$taken")
        assertTrue(aggressive.size > cautious.size, "the strengths make no difference here: $taken")
    }

    // ── Two slips in one word ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `two slips are weighed like one, and cost more`() {
        // `because` with two pairs of letters the wrong way round, and with one.
        val two = decide("becuaes").decision!!
        val one = decide("becuase").decision!!
        assertEquals("because" to AutoCommitGate.Path.TWO_EDITS, two.lead to two.path)
        assertEquals("because" to AutoCommitGate.Path.SPELLING, one.lead to one.path)
        assertTrue(two.confidence < one.confidence - 1.0, "${two.confidence} against ${one.confidence}")
        val expected = decide("becuaes", expected = mapOf("because" to 2.0))
        assertEquals("because", expected.taken())
    }

    @Test
    fun `a second slip at a tap near the meant key costs little`() {
        // `because` with its u and a swapped, and the last tap on the r just beside the e.
        val atTheCentre = decide("becuasr", taps = taps("becuasr")).decision!!
        val nearTheE = decide("becuasr", taps = taps("becuasr", at = 6, by = -0.45f)).decision!!
        assertEquals("because", nearTheE.lead)
        assertTrue(nearTheE.confidence > atTheCentre.confidence, "${nearTheE.confidence}, ${atTheCentre.confidence}")
        assertTrue(nearTheE.isTakenAt(AutoCorrectStrength.BALANCED), "confidence ${nearTheE.confidence}")
    }

    @Test
    fun `the search two edits away runs only where it can help`() {
        // It asks whether it is still wanted before it starts, so counting the questions tells whether it ran.
        fun searched(typed: String, words: CorrectionDecision.Words = everyday): Boolean {
            var asked = 0
            decide(typed, words) { asked++ }
            return asked > 0
        }
        assertTrue(searched("becuaes"), "two pairs swapped")
        assertTrue(searched("becuase"), "a closer reading has to win against the wider ones")
        assertFalse(searched("chnage", dictionary("chnagelog" to 200, "change" to 246)), "the letters begin a word")
        assertFalse(searched("lnch"), "four letters, one slip from a word")
        assertTrue(searched("jmpx"), "four letters nothing else explains")
        assertTrue(searched("becuaesbecua"), "twelve letters")
        assertTrue(searched("becuaesbecuae"), "thirteen, but only for three slips from the same first letter on")
    }

    @Test
    fun `a word drawn out on purpose is not taken back to the plain one`() {
        val words = dictionary("please" to 246, "cool" to 235)
        assertNotEquals("please", decide("pleaseee", words).decision?.lead)
        assertEquals("please", decide("pleaseee", words).readings.first().text, "the strip still offers it")
        // One letter too many is as often a key pressed twice.
        assertEquals("please", decide("pleasee", words).decision?.lead)
    }

    // ── What Space must not write ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a taboo word is taken for a clear slip only, and the next best never instead`() {
        val alone = decide("shti", dictionary("shit" to 238))
        assertEquals("shit", alone.clearTypoOf?.text)
        assertTrue(alone.decision!!.isTakenAt(AutoCorrectStrength.CAUTIOUS))
        // Another word may be meant, too seldom to stop any other correction.
        val doubtful = decide("shti", dictionary("shit" to 238, "shri" to 226))
        val decision = doubtful.decision!!
        assertEquals("shit", decision.lead)
        assertTrue(decision.confidence > CorrectionOdds.bar(AutoCorrectStrength.BALANCED), "it leads clearly")
        assertNull(doubtful.clearTypoOf)
        for (strength in AutoCorrectStrength.entries) assertFalse(decision.isTakenAt(strength), "$strength")
    }

    @Test
    fun `a rare word has to be surer`() {
        fun of(freq: Int, confidence: Double) = AutoCommitGate.Decision(
            "extensoins", "extensions", AutoCommitGate.Path.SPELLING, confidence, hasContext = true,
            isRare = decide("extensoins", dictionary("extensions" to freq)).decision!!.isRare,
        )
        for (strength in AutoCorrectStrength.entries) {
            val bar = CorrectionOdds.bar(strength)
            assertTrue(of(CorrectionOdds.RARE_BELOW, bar).isTakenAt(strength))
            assertFalse(of(CorrectionOdds.RARE_BELOW - 1, bar + CorrectionOdds.RARE_BAR - 0.01).isTakenAt(strength))
            assertTrue(of(CorrectionOdds.RARE_BELOW - 1, bar + CorrectionOdds.RARE_BAR).isTakenAt(strength))
        }
    }

    @Test
    fun `what a word may not become is no rival either`() {
        val words = dictionary("wednesday" to 238, "wednesdays" to 236)
        val open = decide("wednesdya", words).decision!!
        val narrowed = decide("wednesdya", words, mayBecome = { it.text == "wednesday" }).decision!!
        assertEquals("wednesday", narrowed.lead)
        assertTrue(narrowed.confidence >= open.confidence)
        assertNull(decide("wednesdya", words, mayBecome = { false }).decision)
    }

    @Test
    fun `a word written small asks more of a name`() {
        val words = dictionary("office" to 243)
        fun confidence(isName: Boolean, isSmall: Boolean) = CorrectionDecision.decide(
            typed = UnlistedWord("Offixe", "offixe", hasContext = true, isName = isName),
            words = words,
            sqDistance = ::keySq,
            contextScore = { 0.0 },
            chance = EvalKeyboard.chanceOf(words.freq),
            rules = Rules(isNamesSpelling = { !isSmall }),
        ).decision!!.confidence
        assertTrue(confidence(isName = true, isSmall = true) < confidence(isName = true, isSmall = false) - 1)
        assertEquals(confidence(isName = false, isSmall = true), confidence(isName = false, isSmall = false), 1e-9)
    }

    @Test
    fun `a slip in a contraction without its apostrophe is one slip`() {
        val words = dictionary(
            "don't" to 252, "dent" to 201, "can't" to 247, "cant" to 166, "cab" to 214, "he's" to 244,
        )
        assertEquals("don't", decide("dknt", words, expected = emptyMap()).taken())
        assertEquals("can't", decide("cabt", words, expected = emptyMap()).taken())
        assertEquals("he's", decide("jes", words).readings.first().text)
        assertEquals(1, decide("dknt", words).readings.first().slips.mistakes)
    }

    @Test
    fun `a noun's possessive is only ever a slip of a contraction`() {
        val words = dictionary("that's" to 250, "hat's" to 180, "tat" to 170)
        fun decide(isPossessive: Boolean) = CorrectionDecision.decide(
            typed = UnlistedWord("tat's", "tat's", isPossessive = isPossessive),
            words = words,
            sqDistance = ::keySq,
            contextScore = { 0.0 },
            chance = EvalKeyboard.chanceOf(words.freq),
            rules = Rules(isContractionInS = { it.text == "that's" }),
        )
        assertEquals(setOf("that's", "hat's", "tat"), decide(isPossessive = false).rivals())
        assertEquals(setOf("that's"), decide(isPossessive = true).rivals())
        assertEquals("that's", decide(isPossessive = true).taken())
    }

    private fun CorrectionDecision.Outcome.rivals() = readings.filter { it.isRival }.map { it.text }.toSet()

    // ── Two words typed as one ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `two words are weighed where no single one is taken`() {
        val words = dictionary("for" to 252, "the" to 255, "forth" to 214, "forge" to 190)
        val apart = decide("forthe", words, splits = 5.0)
        assertEquals("for the" to AutoCommitGate.Path.SPLIT, apart.decision?.let { it.lead to it.path })
        assertTrue(apart.readings.any { it.text == "for the" }, "offered in the strip too")
        val neverSeen = decide("goodevening", dictionary("good" to 252, "evening" to 238), splits = 0.0)
        assertNotEquals(AutoCommitGate.Path.SPLIT, neverSeen.decision?.path, "a pair never seen")
        assertNotEquals(AutoCommitGate.Path.SPLIT, decide("forthe", words).decision?.path, "not to be split")
        // Letters that begin a word are most often one cut short.
        val begun = dictionary("for" to 252, "the" to 255, "forther" to 180)
        assertNotEquals(AutoCommitGate.Path.SPLIT, decide("forthe", begun, splits = 5.0).decision?.path)
    }

    @Test
    fun `beside a function word two words need not be a pair the tables know well`() {
        val words =
            dictionary("the" to 255, "clouds" to 215, "code" to 238, "path" to 236, "over" to 251, "fund" to 229)
        assertEquals("the clouds", decide("theclouds", words, splits = 1.0).decision?.lead)
        // Compounds are made of all the others, and are written as one on purpose.
        assertNull(decide("codepath", words, splits = 1.0).decision)
        assertNull(decide("overfund", words, splits = 1.0).decision)
        assertEquals("code path", decide("codepath", words, splits = 6.0).decision?.lead)
    }

    @Test
    fun `beside a letter tapped close to the space bar each of two words may have a slip`() {
        val words = dictionary("the" to 255, "window" to 233, "windows" to 236, "very" to 250, "greasy" to 190)
        val bar = floatArrayOf(3f, 3 * EvalKeyboard.ROW_HEIGHT - 0.5f, 7f, 3 * EvalKeyboard.ROW_HEIGHT + 0.5f)
        val layout = EvalKeyboard.layout.copy(spaceBars = listOf(bar))
        fun lead(typed: String, at: Int, height: Float) = CorrectionDecision.decide(
            typed = UnlistedWord(
                typed, typed,
                EvalKeyboard.tapsFor(typed).apply { this[2 * at + 1] += (1 - height) / 2 * EvalKeyboard.ROW_HEIGHT },
                layout, hasContext = false,
            ),
            words = words,
            sqDistance = ::keySq,
            contextScore = { 0.0 },
            chance = EvalKeyboard.chanceOf(words.freq),
            splitContext = everyPairAt(5.0),
        ).readings.firstOrNull { it.split != null }?.text
        // `j` for h in the first word, and nothing wrong with the second.
        assertEquals("the window", lead("tjebwindow", at = 3, height = 0.1f))
        assertEquals("the window", lead("tjebwinfow", at = 3, height = 0.1f), "one in each")
        assertNull(lead("tjebwindow", at = 3, height = 1f), "the `b` was meant")
    }

    private companion object {
        /** What the whole English list says about how letters follow each other. */
        val letters by lazy { LetterModel(EvalKeyboard.readDict("en.json").keys) }
    }
}
