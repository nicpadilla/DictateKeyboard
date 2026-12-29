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
import dev.patrickgold.florisboard.ime.nlp.mayTakeAtMark
import dev.patrickgold.florisboard.lib.FlorisLocale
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
 * Two words typed as one (keyboards project, phase 7): the readings [CorrectionReaders.splits] finds, the letters
 * beside the space bar, and the provider's decision on the shipped word list and tables. `DevSetReplayTest` measures
 * what they are worth.
 */
class SpaceErrorsTest {

    private companion object {
        /** The evaluation's keyboard with a space bar from under `c` to under `n`, as on Dictate's QWERTY. */
        fun withSpaceBar(left: Float = 3.0f, right: Float = 7.0f): KeyProximityInfo.Layout {
            val codes = ArrayList<Int>()
            val xs = ArrayList<Float>()
            val ys = ArrayList<Float>()
            for ((ch, centre) in EvalKeyboard.centres) {
                codes.add(ch.code)
                xs.add(centre.first)
                ys.add(centre.second)
            }
            val barY = 3 * EvalKeyboard.ROW_HEIGHT
            codes.add(' '.code)
            xs.add((left + right) / 2)
            ys.add(barY)
            val bar = floatArrayOf(left, barY - 0.5f, right, barY + 0.5f)
            return KeyProximityInfo.Layout(
                codes.toIntArray(), xs.toFloatArray(), ys.toFloatArray(), spaceBars = listOf(bar),
            )
        }
    }

    // ── The readings ────────────────────────────────────────────────────────────────────────────────────────

    private val freq = mapOf(
        "for" to 254, "the" to 255, "fort" to 213, "he" to 254, "this" to 254, "is" to 254, "a" to 254, "lot" to 240,
        "i" to 254, "think" to 252, "x" to 220, "ray" to 230, "it" to 254, "rare" to 150, "case" to 245,
        // The real compounds the review found read with a letter for the space, and their parts.
        "wide" to 230, "and" to 254, "band" to 230, "back" to 252, "end" to 248, "bend" to 209, "body" to 245,
        "on" to 254, "con" to 209, "all" to 254, "call" to 248, "air" to 240, "try" to 250, "na" to 205,
        "bis" to 133,
        // Words that end others: an agent noun's `or`, and a lone `i`.
        "pay" to 240, "or" to 254, "offer" to 240, "tip" to 230,
    )

    /** The readings as text, each with the letter typed for the space, if any, in brackets. */
    private fun splits(typed: String, besideSpace: Set<Char> = emptySet()) =
        CorrectionReaders.splits(typed, freq, besideSpace, 200).map { split ->
            split.text + (split.spaceTypedAs?.let { " ($it)" } ?: "")
        }

    @Test
    fun `a word reads as two with the space left out`() {
        assertEquals(listOf("for the", "fort he"), splits("forthe"))
        assertEquals(listOf("a lot"), splits("alot"), "`a` stands alone")
        assertEquals(listOf("i think"), splits("ithink"), "and so does `i`")
        assertEquals(emptyList(), splits("xray"), "no other letter does")
        assertEquals(emptyList(), splits("rarecase"), "both words at 200 or more")
    }

    @Test
    fun `or with the space typed as a letter beside the space bar`() {
        val cvbn = setOf('c', 'v', 'b', 'n')
        assertEquals(listOf("this is (b)"), splits("thisbis", cvbn), "`bis` is too rare to be the word typed")
        assertEquals(emptyList(), splits("thisbis"), "not without a space bar beside the `b`")
        assertEquals(emptyList(), splits("thisgis", cvbn), "`g` is no letter beside it")
    }

    @Test
    fun `a letter that begins a word with what follows is no space`() {
        val cvbn = setOf('c', 'v', 'b', 'n')
        assertEquals(listOf("wide band"), splits("wideband", cvbn), "no \"wide and\": `band` is a word")
        assertEquals(listOf("back bend"), splits("backbend", cvbn), "no \"back end\"")
        assertEquals(listOf("body con"), splits("bodycon", cvbn), "no \"body on\"")
        assertEquals(listOf("on call"), splits("oncall", cvbn), "no \"on all\"")
        assertEquals(listOf("air con"), splits("aircon", cvbn), "no \"air on\"")
        assertEquals(listOf("try na"), splits("tryna", cvbn), "no \"try a\": `na` is listed too")
    }

    @Test
    fun `a letter tapped close to the space bar may be the space all the same`() {
        val cvbn = setOf('c', 'v', 'b', 'n')
        fun near(typed: String, at: Int) = CorrectionReaders.splits(typed, freq, cvbn, 200) { it == at }
            .filter { it.spaceTypedAs != null }.map { it.text }
        assertEquals(listOf("wide and"), near("wideband", 4), "though `band` is a word")
        assertEquals(emptyList(), near("wideband", 5), "the letter in question, no other")
        assertEquals(listOf("the rare"), near("thebrare", 3), "and though one of the two is rarer")
        assertEquals(emptyList(), near("thebna", 3).filter { it.endsWith("n") }, "never a part that is no word")
    }

    @Test
    fun `a very rare part needs a low tap and a common word beside it`() {
        val words = freq + mapOf("levee" to 132, "weir" to 135)
        fun read(w: String, low: Boolean = true) =
            CorrectionReaders.splits(w, words, setOf('b'), 200) { low }.filter { it.hasRareWord }.map { it.text }
        assertEquals(listOf("the levee"), read("theblevee"))
        assertEquals(listOf("levee and"), read("leveeband"))
        assertEquals(emptyList(), read("theblevee", low = false))
        assertEquals(emptyList(), read("thelevee"))
        assertEquals(emptyList(), read("weirblevee"))
        assertEquals(emptyList(), read("thebbis"), "three letters alone give too little evidence")
        assertEquals(emptyList(), read("thebunknown"))
    }

    @Test
    fun `neither or nor a lone i is the second word`() {
        assertEquals(emptyList(), splits("payor"), "no \"pay or\": `-or` ends agent nouns")
        assertEquals(emptyList(), splits("offeror"))
        assertEquals(emptyList(), splits("tipi"), "no \"tip I\"")
        assertEquals(emptyList(), splits("tipbi", setOf('b')), "nor with the space typed as a letter")
        assertEquals(listOf("i think"), splits("ithink"), "`i` still begins two")
    }

    @Test
    fun `the letters beside the space bar come from the layout`() {
        assertEquals(setOf('c', 'v', 'b', 'n'), withSpaceBar().besideSpaceBar, "those over the bar")
        assertEquals(setOf('x', 'c', 'v', 'b', 'n', 'm'), withSpaceBar(left = 2.0f, right = 8.0f).besideSpaceBar)
        assertEquals(emptySet(), EvalKeyboard.layout.besideSpaceBar, "none without a space bar")
    }

    @Test
    fun `a tap above the space bar is placed between the bar and the letter`() {
        val layout = withSpaceBar()
        val row = EvalKeyboard.ROW_HEIGHT
        assertEquals(1f, layout.heightAboveSpaceBar('b', 2 * row)!!, 1e-4f)
        assertEquals(0f, layout.heightAboveSpaceBar('b', 2.5f * row)!!, 1e-4f)
        assertEquals(1f, layout.heightAboveSpaceBar('B', 2 * row)!!, 1e-4f)
        assertNull(layout.heightAboveSpaceBar('x', 2 * row), "`x` has no space bar below it")
        assertNull(EvalKeyboard.layout.heightAboveSpaceBar('b', 2 * row))
    }

    @Test
    fun `a layout made from another keeps its space bars`() {
        val layout = withSpaceBar()
        assertEquals(setOf('c', 'v', 'b', 'n'), layout.copy().besideSpaceBar)
        assertEquals(emptySet(), layout.copy(spaceBars = emptyList()).besideSpaceBar, "unless told otherwise")
    }

    @Test
    fun `a split layout's two space bars both count`() {
        val one = withSpaceBar(left = 3.0f, right = 4.0f)
        val bars = listOf(floatArrayOf(3.0f, 2.95f, 4.0f, 3.95f), floatArrayOf(6.0f, 2.95f, 7.0f, 3.95f))
        assertEquals(setOf('c'), one.besideSpaceBar)
        assertEquals(setOf('c', 'n'), one.copy(spaceBars = bars).besideSpaceBar, "`c` over the one, `n` over the other")
    }

    // ── On the shipped word list and tables ──────────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(withSpaceBar())

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    private val host by lazy { ShippedHost(prefs) }
    private val provider by lazy { LatinLanguageProvider(host) }

    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    /** What the strip offers after [prefix] for [word], typed without taps. */
    private fun suggestions(
        prefix: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
        privateSession: Boolean = true,
    ): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(subtype, content, provider.maxCandidates, true, privateSession) }
    }

    /** What Space would take after [prefix] for [word]. */
    private fun taken(prefix: String, word: String, subtype: Subtype = Subtype.DEFAULT): String? =
        suggestions(prefix, word, subtype).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun punctuationAndSpacesInContractionsNeedATap() {
        for ((typed, fixed) in mapOf(
            "don;t" to "don't", "I,m" to "I'm", "we 're" to "we're", "can' t" to "can't",
            "Didn't,t" to "Didn't", "you’ ll" to "you’ll",
        )) {
            val choices = suggestions("", typed)
            assertEquals(listOf(typed, fixed), choices.take(2).map { it.text.toString() }, typed)
            assertTrue(choices.none { it.isEligibleForAutoCommit }, typed)
        }
        assertTrue(suggestions("", "don;t", german).none { it.text == "don't" })
        assertTrue(suggestions("Run `", "we;re").none { it.text == "we're" })
    }

    @Test
    fun `two words typed as one are written apart at Space`() {
        val forThe = suggestions("Thanks again ", "forthe").first { it.isEligibleForAutoCommit }
        assertEquals("for the", forThe.text.toString())
        assertEquals(AutoCommitGate.Path.SPLIT, provider.lastDecision?.path)
        assertEquals("forthe", suggestions("Thanks again ", "forthe").first().text.toString(), "the typed word first")
        assertEquals("this is", taken("Look over here, ", "thisbis"), "the space typed as a `b`")
        assertEquals("have to", taken("Tomorrow we ", "havevto"))
        // At a sentence start the capital stays with the first word, and the pronoun keeps its own.
        assertEquals("This is", taken("", "Thisis"))
        assertEquals("I think", taken("Yes ", "ithink"))
        assertEquals("On Monday", taken("", "Onmonday"), "though the second has one of its own")
        assertEquals("New York", taken("", "Newyork"))
        assertEquals("on Monday", taken("We met ", "onmonday"))
        // A word with its apostrophe is one of the two.
        assertEquals("don't know", taken("I ", "don'tknow"))
        assertEquals("I'm not", taken("Sorry, ", "i'mnot"))
    }

    /** What Space would take after [prefix] for [word] tapped in the middle of its keys, but [letter] at [height]. */
    private fun tapped(prefix: String, word: String, letter: Char, height: Float?): String? =
        tappedSuggestions(prefix, word, letter, height).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    private fun tappedSuggestions(
        prefix: String, word: String, letter: Char, height: Float?, privateSession: Boolean = true,
    ): List<SuggestionCandidate> {
        TouchTrace.reset()
        for (ch in word) {
            val (x, y) = EvalKeyboard.centres.getValue(ch)
            when {
                ch != letter -> TouchTrace.pendingTap(x, y)
                height == null -> TouchTrace.markPendingExact()
                else -> TouchTrace.pendingTap(x, y + (1 - height) / 2 * EvalKeyboard.ROW_HEIGHT)
            }
            TouchTrace.commit(ch.toString())
        }
        return suggestions(prefix, word, privateSession = privateSession).also { TouchTrace.reset() }
    }

    @Test
    fun `a lot and a greeting written as one word are put right after any word`() {
        for (before in listOf("I like it ", "she talks ", "it hurts ", "")) {
            assertEquals("a lot", taken(before, "alot")?.lowercase(), before)
            assertEquals("a bit", taken(before, "abit")?.lowercase(), before)
        }
        assertEquals("good evening", taken("He said ", "goodevening"))
        assertEquals("Good morning", taken("", "Goodmorning"))
    }

    @Test
    fun `two words that web addresses have as one are written apart`() {
        for ((typed, apart) in listOf(
            "ofcourse" to "of course", "thankyou" to "thank you", "goodluck" to "good luck", "Goodluck" to "Good luck",
            "bestfriend" to "best friend", "everytime" to "every time", "icecream" to "ice cream",
            "highschool" to "high school", "hongkong" to "Hong Kong", "letsgo" to "let's go",
        )) {
            assertEquals(apart, taken("", typed), typed)
        }
        // And brought up as two, from the letters they begin with.
        val completions = suggestions("I like ", "icecre").map { it.text.toString() }
        assertTrue("ice cream" in completions && "icecream" !in completions, "$completions")
        for (one in listOf("everyday", "nevermind", "wellbeing", "standup", "nightmare", "goodbye")) {
            assertNull(taken("It was ", one), one)
        }
    }

    @Test
    fun `the tap says whether a letter was meant for the space`() {
        assertEquals("this is", tapped("Look over here, ", "thisbis", 'b', height = 0.1f))
        assertNotEquals("this is", tapped("Look over here, ", "thisbis", 'b', height = null), "picked from the popup")
        // Two words the tables do not expect side by side: only a tap right at the space bar parts them.
        assertEquals("green pasta", tapped("She made ", "greenbpasta", 'b', height = 0.05f))
        assertNull(tapped("She made ", "greenbpasta", 'b', height = 1f))
        assertNull(taken("She made ", "greenbpasta"), "nor without a tap to say so")
    }

    @Test
    fun `a low tap can separate a rare word from a function word or a frequent partner`() {
        assertEquals("the levee", tapped("But ", "theblevee", 'b', height = 0.05f))
        assertEquals("distaste for", tapped("I have a ", "distastevfor", 'v', height = 0.2f))
        assertEquals("carpal tunnel", tapped("She has ", "carpalbtunnel", 'b', height = 0.2f))
        assertEquals("safe haven", tapped("This is a ", "safebhaven", 'b', height = 0.2f))
        assertNull(tapped("But ", "theblevee", 'b', height = 0.8f))
        assertNull(tapped("But ", "theblevee", 'b', height = null))
        assertNull(taken("But ", "theblevee"))
        assertNull(tapped("This is a ", "carpalbhaven", 'b', height = 0.1f))
        KeyProximityInfo.install(EvalKeyboard.layout)
        assertNull(tapped("She has ", "carpalbtunnel", 'b', height = 0.1f))
    }

    @Test
    fun `a rare split cannot steal a letter or displace a one letter spelling`() {
        val choices = tappedSuggestions("Earth ", "quakesbare", 'b', height = 0.03f)
        assertTrue(choices.any { it.text.toString() == "quakes are" })
        assertFalse(choices.any { it.isEligibleForAutoCommit })
        for ((typed, key) in listOf(
            "thebrooks" to 'b', "thenlevee" to 'n', "incrusted" to 'n', "noncorporeal" to 'n',
            "dramatistcan" to 'c', "abboreal" to 'b', "abbitrate" to 'b',
        )) {
            assertFalse(tapped("We saw ", typed, key, height = 0.1f)?.contains(' ') == true, typed)
        }
        assertEquals("medical", tapped("Her ", "menical", 'n', height = 0.1f))
        assertEquals("agnostic", tapped("He is ", "abgnostic", 'b', height = 0.1f))
        assertEquals("you think", tapped("What do ", "youbthunk", 'b', height = 0.17f))
        assertEquals("your mind", tapped("You must cultivate ", "yourcminn", 'c', height = 0.17f))
        assertEquals("that lovely", tapped("Look at ", "thatblovell", 'b', height = 0.17f))
    }

    @Test
    fun `a saved spelling can explain the letter or the whole word`() {
        fun atSpace(letter: Char, privateSession: Boolean = false) =
            tappedSuggestions("We saw ", "the${letter}watchtower", letter, 0.1f, privateSession)
                .firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        fun save(word: String) = runBlocking {
            host.learned.promote(word, -1L, "en-US")
            provider.onPersonalVocabularyChanged()
        }
        assertEquals("the watchtower", atSpace('v'))
        save("vWatchtower")
        assertNotEquals("the watchtower", atSpace('v'))
        // Only an exact match can protect text in a private field.
        assertEquals("the watchtower", atSpace('v', privateSession = true))
        assertEquals("the watchtower", atSpace('b'))
        save("TheWatchtower")
        assertNotEquals("the watchtower", atSpace('b'))
        assertEquals("the watchtower", atSpace('b', privateSession = true))
        save("TheBWatchtower")
        assertNotEquals("the watchtower", atSpace('b', privateSession = true))
    }

    @Test
    fun `a split waits for the word's end`() {
        val forThe = suggestions("Thanks again ", "forthe").first { it.isEligibleForAutoCommit }
        // "lifehack-" goes on as one word: at a hyphen or an apostrophe nothing is split.
        assertTrue(forThe.onlyAtWordEnd)
        assertFalse(mayTakeAtMark(forThe, "forthe", '-'))
        assertFalse(mayTakeAtMark(forThe, "forthe", '\''))
        assertTrue(mayTakeAtMark(forThe, "forthe", ','))
        assertTrue(mayTakeAtMark(forThe, "forthe", null))
    }

    @Test
    fun `a full stop takes a split like every other correction`() {
        // Should the text go on as "bestbuy.com", the keyboard puts back what the stop changed (`holdsNameTogether`).
        for ((prefix, word, meant) in listOf(
            Triple("Visit ", "bestbuy", "best buy"), Triple("Look at ", "theclouds", "the clouds"),
            Triple("Look ", "inthe", "in the"), Triple("Look at ", "teh", "the"),
        )) {
            val fix = suggestions(prefix, word).first { it.isEligibleForAutoCommit }
            assertEquals(meant, fix.text.toString())
            for (mark in listOf('.', ',', '?', null)) assertTrue(mayTakeAtMark(fix, word, mark), "$word$mark")
        }
    }

    @Test
    fun `a space left out beside a function word is put in, and compounds stay whole`() {
        for ((prefix, word, meant) in listOf(
            Triple("I was looking at ", "theclouds", "the clouds"),
            Triple("We need ", "tocover", "to cover"),
            Triple("He said that ", "wecould", "we could"),
            Triple("That makes him ", "arisky", "a risky"),
            Triple("", "Theyknow", "They know"),
        )) assertEquals(meant, taken(prefix, word), prefix + word)
        for ((prefix, word) in listOf(
            "Some " to "codepath", "I was thinking about the " to "leapsecond", "They blame the " to "overfunding",
            "It works on my " to "dumbphone", "The game shows an " to "ingame",
        )) assertFalse(taken(prefix, word).orEmpty().contains(' '), word)
    }

    @Test
    fun `a word typed onto the front of another is not lost`() {
        // Whether or not the two are put apart.
        for ((word, end) in listOf("ucan" to "can", "uwork" to "work", "soplease" to "please", "Ididnt" to "didn't")) {
            assertNotEquals(end, taken("Yes ", word)?.lowercase(), word)
        }
        assertTrue(CorrectionReaders.losesAWord("ididnt", "didn't", mapOf(), 200))
        assertTrue(CorrectionReaders.losesAWord("soplease", "please", mapOf("so" to 250), 200))
        assertFalse(CorrectionReaders.losesAWord("soplease", "please", mapOf("so" to 150), 200))
        assertFalse(CorrectionReaders.losesAWord("athe", "the", mapOf("a" to 255), 200), "a finger on the wrong key")
        assertFalse(CorrectionReaders.losesAWord("iits", "its", mapOf(), 200), "the first letter pressed twice")
        assertFalse(CorrectionReaders.losesAWord("want", "want", mapOf(), 200))
    }

    @Test
    fun `the pronoun and the next word are parted in mid-sentence too`() {
        for ((prefix, word, meant) in listOf(
            Triple("", "Ican", "I can"), Triple("Tell me when ", "Ican", "I can"),
            Triple("The sooner ", "Iget", "I get"), Triple("Last year ", "Imade", "I made"),
        )) assertEquals(meant, taken(prefix, word), prefix + word)
        // A name that begins so, and one the letters only begin.
        for ((prefix, word) in listOf("I talked to " to "Iman", "We flew to " to "Icelan", "I met " to "Isha")) {
            assertFalse(taken(prefix, word).orEmpty().contains(' '), word)
        }
    }

    @Test
    fun `next to a space that came out as a letter a word may have a slip`() {
        assertEquals("the window", tapped("Open ", "thebwindow", 'b', height = 0.1f))
        assertEquals("the window", tapped("Open ", "tjebwindow", 'b', height = 0.1f))
        assertNotEquals("the window", tapped("Open ", "tjebwindow", 'b', height = 1f))
    }

    @Test
    fun `a letter is read as the space only where it sits beside the space bar`() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        assertNotEquals("this is", taken("Look over here, ", "thisbis"), "a layout without a space bar")
    }

    @Test
    fun `a slip of one word is no split`() {
        // Only where no reading of one word would be taken: `onmy` is a near-key slip of `only` first.
        assertNotEquals("on my", taken("Hold on, I'm ", "onmy"))
        assertNotEquals(AutoCommitGate.Path.SPLIT, provider.lastDecision?.path)
        // Nor while the letters typed begin a word: `taxon` begins `taxonomy`.
        assertNull(taken("in anticipation of the future acceptance of the ", "taxon"))
    }

    @Test
    fun `a compound is not split where its letter was typed`() {
        // `band`, `bend`, `con` and `call` are words: the `b` and `c` were typed, not the space.
        assertNotEquals("wide and", taken("We need more ", "wideband"))
        assertNotEquals("back end", taken("She did a ", "backbend"))
        assertNotEquals("body on", taken("I wore a ", "bodycon"))
        assertNotEquals("on all", taken("The doctor is ", "oncall"))
        assertNotEquals("air on", taken("Turn on the ", "aircon"))
    }

    @Test
    fun `agent nouns and a final lone I are not split`() {
        // Each was split in the fix round's Leipzig scan: after the words it first stood after, `sitesi` with none.
        for ((prefix, word) in listOf(
            "The second largest " to "payor",
            "at the Contracting Officer's discretion, result in the " to "offeror",
            "Attempts were made to map the SUMO " to "acceptor",
            "A sign leading to the " to "tipi",
            "Note: " to "sitesi",
        )) {
            assertTrue(suggestions(prefix, word).none { ' ' in it.text }, "no split of `$word` is taken or offered")
            assertNotEquals(AutoCommitGate.Path.SPLIT, provider.lastDecision?.path, word)
        }
        // Where no reading of one word is taken either, the word stands as typed.
        assertNull(taken("The second largest ", "payor"))
    }

    @Test
    fun `chat spellings, code and addresses are not split`() {
        for (chat in listOf("shoulda", "coulda", "woulda", "tryna", "kinda", "sorta", "outta", "lotta")) {
            assertTrue(chat in ChatSpellings, chat)
        }
        assertNotEquals("try a", taken("I'm ", "tryna"))
        // After an odd number of backticks on the line, a word is code.
        assertNull(taken("Call `", "sizeof"))
        assertEquals("size of", taken("Check `foo` and ", "sizeof"), "a closed span is over")
        // In a field for a web or email address, no space can stand between two words.
        assertEquals("best buy", taken("Visit ", "bestbuy"))
        val inAddress = LatinLanguageProvider(ShippedHost(prefs).apply { addressField = true })
        val text = "Visit bestbuy"
        val composing = EditorRange(6, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        val strip = runBlocking { inAddress.suggest(Subtype.DEFAULT, content, inAddress.maxCandidates, true, true) }
        assertNull(strip.firstOrNull { it.isEligibleForAutoCommit })
        assertTrue(strip.none { ' ' in it.text }, "nor is one offered")
    }

    @Test
    fun `a rare word of four to six letters may still be a slip`() {
        // `anther` is a Hunspell word the list lacks: never split, but most often a slip of `another`.
        assertEquals("another", taken("I need ", "anther"))
    }

    @Test
    fun `words to leave alone are not split`() {
        // Compounds the tables seldom see apart, and a word Hunspell accepts.
        assertNull(taken("He always tries to ", "photobomb"))
        assertNull(taken("The jacket is on ", "backorder"))
        assertNull(taken("Does it make you ", "seethe"))
        // A name in mid-sentence, a token, a handle.
        assertNull(taken("Thanks again ", "Forthe"))
        assertNull(taken("Thanks again ", "ForThe"))
        assertNull(taken("Can you ping @", "forthe"))
        // A word the field holds already, as typed or put back.
        assertNull(taken("Thanks again forthe gift. Thanks again ", "forthe"))
        assertEquals("for the", taken("Thanks again for the gift. Thanks again ", "forthe"))
    }

    @Test
    fun `the strength moves the threshold for splits too`() {
        val was = prefs.correction.autoCorrectStrength.get()
        try {
            assertEquals("have a", taken("We ", "havea"))
            assertEquals(AutoCommitGate.Path.SPLIT, provider.lastDecision?.path)
            runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
            assertNull(taken("We ", "havea"))
            assertEquals("have a", suggestions("We ", "havea")[1].text.toString(), "still offered in the strip")
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(was) }
        }
    }

    /** What Space would take for [word], each tap between the key it hit and the one of [meant] in its place. */
    private fun slipped(prefix: String, word: String, meant: String, subtype: Subtype = Subtype.DEFAULT): String? {
        TouchTrace.reset()
        for ((hit, aim) in word.lowercase().zip(meant)) {
            val (x, y) = EvalKeyboard.centres.getValue(hit)
            val (aimX, aimY) = EvalKeyboard.centres.getValue(aim)
            TouchTrace.pendingTap(x + 0.4f * (aimX - x), y + 0.4f * (aimY - y))
            TouchTrace.commit(hit.toString())
        }
        return taken(prefix, word, subtype).also { TouchTrace.reset() }
    }

    @Test
    fun `a missed space can go with a slip in one of the two words`() {
        for (before in listOf("", "So ", "I think ", "I saw it. ")) {
            assertEquals("is that", slipped(before, "iathat", "isthat")?.lowercase(), before)
        }
        assertEquals("just fine", slipped("It works ", "jusyfine", "justfine"))
        assertEquals("next week", slipped("See you ", "bextweek", "nextweek"))
        assertEquals("I have", slipped("Yes ", "ihavw", "ihave"))
        assertEquals("Thank you", slipped("", "Thankuou", "thankyou"))
        assertNotEquals("ist das", slipped("Ja, ", "iatdas", "istdas", german))
    }

    @Test
    fun `or with a slip in each`() {
        assertEquals("know what", slipped("I don't ", "kmowwhst", "knowwhat"))
        assertEquals("sorry about", slipped("I am ", "dorryabiut", "sorryabout"))
    }

    @Test
    fun `slips are not read into a word that is no two`() {
        for ((before, word) in listOf(
            "We saw " to "unmuffled", "Please " to "replanning", "The " to "elizabethans", "Oh " to "pleaseee",
            "Switch to " to "codemode", "He is a " to "frequentist", "That was " to "irrespective",
            "documentation and " to "updatability", "the " to "situationism", "the " to "perfective",
            "the " to "interlanguage", "my " to "midsentence", "caught a " to "pumpkinseed", "we " to "couldnae",
        )) {
            assertFalse(taken(before, word)?.contains(' ') == true, word)
        }
        // Two words without a slip are no two others with one.
        assertNotEquals("family photos", taken("We took a ", "familyphoto"))
    }

    @Test
    fun `three words without a slip are not two with one`() {
        for ((typed, expected) in listOf(
            "ihelpyou" to "I help you", "wasaterrible" to "was a terrible", "didnotthink" to "did not think",
        )) {
            assertEquals(expected, taken("", typed), typed)
        }
        assertEquals("to her office", taken("Go ", "toheroffice"))
    }

    @Test
    fun `a swear word nobody typed is not offered as one of two`() {
        for ((before, word) in listOf("Look at " to "yourwhote", "He saw " to "thisshigt", "Look at " to "theshitt")) {
            val strip = suggestions(before, word).map { it.text.toString() }
            assertTrue(strip.none { it.split(' ').size == 2 && it.split(' ').any(AutoCommitGate::isTaboo) }, "$strip")
        }
    }

    @Test
    fun `a letter that is two in small letters breaks nothing`() {
        val x = EvalKeyboard.centres
        TouchTrace.reset()
        for (ch in "İstanbulda") {
            val (tapX, tapY) = x.getValue(if (ch == 'İ') 'i' else ch)
            TouchTrace.pendingTap(tapX, tapY)
            TouchTrace.commit(ch.toString())
        }
        assertFalse(taken("He said ", "İstanbulda")?.contains(' ') == true)
        TouchTrace.reset()
    }

    @Test
    fun `unsure of two words with a slip a single word is still put right`() {
        assertEquals("justice", taken("They want ", "justise"))
        assertEquals("suitable", taken("It is not ", "suteable"))
    }

    @Test
    fun `a new word is learned though slips would make two words of it`() {
        suggestions("He is a ", "frequentist", privateSession = false)
        assertTrue(provider.slipOddsSeen.of("frequentist")!! < CorrectionOdds.LEARNED_BELOW)
    }

    @Test
    fun `other languages split nothing`() {
        assertNotEquals("ich bin", taken("Ja, ", "ichbin", german))
    }

    @Test
    fun `several missed spaces require a single common phrase`() {
        assertEquals("this is a test", taken("", "thisbisbantest"))
        assertEquals("this is a test", tapped("", "thisbisbantest", 'b', height = 1f))
        assertNull(tapped("", "thisbisbantest", 'b', height = null))
        assertEquals("This is a test", taken("", "Thisisatest"))
        assertEquals("how are you", taken("", "howareyou"))
        assertNull(taken("", "something"))
        assertNull(taken("see https://site.test/", "thisisatest"))
        assertNull(taken("run `", "thisisatest"))
        assertNull(taken("I wrote thisisatest and ", "thisisatest"))
        assertNull(taken("", "thisisatest", german))
        assertNull(taken("", "iloveyou"), "a spelling on the list of intentional words")
        assertNull(taken("@", "thisisatest"))
        assertNull(taken("", "ThisIsATest"))
        runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
        assertNull(taken("", "thisisatest"))
        assertTrue(suggestions("", "thisisatest").take(3).any { it.text == "this is a test" })
    }

    @Test
    fun `a common word inside a longer run stays whole`() {
        for ((typed, wrong) in listOf(
            "withinthehour" to "with in the hour", "isstillasleep" to "is still a sleep",
            "thegametonight" to "the game to night", "weatherofindia" to "we at her of india",
            "nonsensebandbtheir" to "no sense and their",
        )) {
            assertNotEquals(wrong, taken("", typed)?.lowercase(), typed)
        }
    }

    @Test
    fun `a missed space and apostrophe can separate two words`() {
        runBlocking { provider.readApostropheTables().join() }
        for ((typed, expected) in listOf(
            "idont" to "I don't", "icant" to "I can't", "imok" to "I'm ok", "imfine" to "I'm fine",
            "imready" to "I'm ready", "didntknow" to "didn't know", "cantwait" to "can't wait",
            "thatsit" to "that's it", "whatsthe" to "what's the", "howsit" to "how's it",
            "itsthe" to "it's the", "itscold" to "it's cold", "werehere" to "we're here",
        )) {
            val strip = suggestions("", typed)
            assertEquals(expected, strip.single { it.isEligibleForAutoCommit }.text, typed)
            assertEquals(typed, strip.first().text)
        }
        assertEquals("were here", taken("They ", "werehere"))
        assertEquals("its tail", taken("The cat chased ", "itstail"))
        assertEquals("how she", taken("I know ", "howshe"))
        assertNull(taken("Paste https://site.test/", "imfine"))
        assertNull(taken("I typed idont and ", "idont"))
        assertNull(taken("", "imFine"))
        assertNull(taken("", "imfine", german))
        assertNull(taken("", "imsorry"), "an intentional spelling")
        runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
        assertNull(taken("", "imready"))
        assertTrue(suggestions("", "imready").take(3).any { it.text == "I'm ready" })
    }

    @Test
    fun `the n belongs to in and non unless the tap or phrase says otherwise`() {
        for (word in listOf("nonaggressive", "nonactivated", "noncompetitive", "ingroup", "inclose")) {
            assertNull(taken("", word), word)
            assertNull(tapped("", word, 'n', height = 1f), word)
        }
        assertEquals("in business", taken("", "inbusiness"))
        assertEquals("in advance", taken("", "inadvance"))
        assertEquals("in love", taken("", "inlove"))
        assertEquals("in love", tapped("", "inlove", 'n', height = 1f))
        assertEquals("I love", tapped("", "inlove", 'n', height = 0.1f))
        assertEquals("I think", taken("", "inthink"))
        assertEquals("no way", tapped("", "nonway", 'n', height = 0.1f))
        assertNull(tapped("", "nonway", 'n', height = null))
        val choices = suggestions("", "inbottles")
        assertTrue(choices.none { it.isEligibleForAutoCommit })
        assertTrue(choices.take(3).any { it.text == "in bottles" })
        assertTrue(choices.none { it.text == "I bottles" })
    }

    @Test
    fun `lost spaces can surround a contraction or a common short phrase`() {
        runBlocking { provider.readApostropheTables().join() }
        for ((typed, expected) in listOf(
            "onmyway" to "on my way", "iwantto" to "I want to", "idontknow" to "I don't know",
            "icantwait" to "I can't wait", "itstimetogo" to "it's time to go", "illbethere" to "I'll be there",
            "weregoingto" to "we're going to", "youcanswim" to "you can swim", "hecanswim" to "he can swim",
        )) {
            assertEquals(expected, taken("", typed), typed)
        }
        assertEquals("were going to", taken("They ", "weregoingto"))
        assertNull(taken("src/", "icantwait"))
        assertNull(taken("I wrote onmyway and ", "onmyway"))
        assertNull(taken("", "OnMyWay"))
        assertNull(taken("msichana ana ", "farasi"))
        assertEquals("on my way", taken("I'm already ", "onmyway"))
        val choices = suggestions("I'm ", "onmyway")
        assertEquals("on my way", choices.single { it.isEligibleForAutoCommit }.text)
        assertTrue(choices.any { it.text == "anyway" }, "the previous guess stays within reach")
        assertNull(taken("", "onmyway", german))
        runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
        assertNull(taken("", "idontknow"))
        assertTrue(suggestions("", "idontknow").take(3).any { it.text == "I don't know" })
    }

    @Test
    fun `parts of a word need more than a few common pairs`() {
        for (word in listOf("metaprogramming", "designator", "isatin", "acariasis", "amoralist", "caracara")) {
            assertNull(taken("", word), word)
        }
    }

    @Test
    fun aMissingApostropheCanGoWithSeveralMissingSpaces() {
        assertEquals("I'm going to the", taken("", "imgoingtothe"))
        assertEquals("don't want to", taken("", "dontwantto"))
        assertNull(taken("see src/", "imgoingtothe"))
        assertNull(taken("", "iloveyou"))
        assertNotEquals("them a in therapy", taken("", "themaintherapy"))
        assertNotEquals("is or without", taken("", "isbornwithout"))
        assertNull(taken("", "plantainallby"))
        assertNull(taken("", "thenighttimeby"))
    }
}
