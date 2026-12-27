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
import dev.patrickgold.florisboard.ime.nlp.UndoneCorrections
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.mayTakeAtMark
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The word before revised by one sum of evidence: [ListedSlips] on its own, over tables small enough to add up by hand,
 * then the provider's use of it on the shipped word list and tables.
 */
class ListedSlipsTest {

    // ── The sum ──────────────────────────────────────────────────────────────────────────────────────────────────

    private val keys = SlipOdds.Keys(EvalKeyboard.layout)
    private val limit = ListedSlips.limit(AutoCorrectStrength.BALANCED, "hob")

    /** A list whose words stand at the places given. */
    private fun slips(places: Map<String, Int>, pairs: String = "", totals: String = ""): ListedSlips {
        val placeOf: (String) -> Int = { places[it] ?: -1 }
        val words = object : SlipOdds.Words {
            override val letters = ('a'..'z').toSet()
            override fun mayBeMeant(word: String) = word in places
            override fun contractionOf(letters: String): String? = null
        }
        val chance = WordChance(placeOf, NgramIndex.parse(pairs), NgramIndex.EMPTY, NgramIndex.parse(totals))
        return ListedSlips(words, placeOf, chance, keys)
    }

    private val hob = mapOf("the" to 0, "not" to 20, "job" to 500, "good" to 100, "hot" to 700, "hob" to 20_000, "hop" to 9_000)

    @Test
    fun `the lead adds the slip, the words before and the next word`() {
        val slips = slips(hob, pairs = "good job\t50\njob the\t5\n", totals = "good\t1000\njob\t100\nhob\t100\n")
        val chance = { place: Int -> 0.14 / Math.pow(place + 2.7 + 1, 1.07) }
        val leads = slips.leads("hob", null, listOf("good"))
        val job = leads.single { it.word == "job" }
        // `good job` was counted 50 times in 1,000; `good hob` never, which halves what its place says.
        val expected = kotlin.math.ln(0.00395) + kotlin.math.ln(50.0 / 1000) - kotlin.math.ln(chance(20_000) / 2)
        assertEquals(expected, job.nats, 0.01)
        assertEquals(job.nats, slips.leads("hob", null, listOf("good"), over = 0.0).single().nats, "no other one leads")
        // And the next word: `job the` 5 times in 100, `hob the` half of what `the` has anywhere.
        val after = slips.afterNextWord("hob", leads, listOf("good"), "the", limit)
        assertEquals("job", after?.word)
        assertEquals(expected + kotlin.math.ln(5.0 / 100) - kotlin.math.ln(chance(0) / 2), after!!.nats, 0.01)
    }

    @Test
    fun `the reading that leads most is taken, and none under the limit`() {
        val slips = slips(hob)
        fun lead(word: String, nats: Double) = ListedSlips.Lead(word, nats)
        val leads = listOf(lead("job", 4.5), lead("hot", 5.0))
        assertEquals("hot", slips.afterNextWord("hob", leads, emptyList(), null, limit)?.word)
        assertNull(slips.afterNextWord("hob", listOf(lead("job", limit)), emptyList(), null, limit))
        assertNull(slips.afterNextWord("hob", emptyList(), emptyList(), "the", limit))
        assertEquals("hot", slips.atSpace("hob", leads, limit)?.word)
        assertNull(slips.atSpace("hob", listOf(lead("job", limit)), limit))
        assertNull(slips.atSpace("hob", emptyList(), limit))
        // A single letter becomes a longer word only once the next word is typed.
        val ofF = listOf(lead("of", 6.0), lead("d", 5.0))
        assertEquals("d", slips.atSpace("f", ofF, limit)?.word)
        assertEquals("of", slips.afterNextWord("f", ofF, emptyList(), null, limit)?.word)
    }

    @Test
    fun `the louder the words around speak, the less of it counts`() {
        val quiet = ListedSlips.Lead("job", 6.0, around = 4.0)
        val loud = ListedSlips.Lead("job", 6.0, around = 9.0)
        assertEquals(ListedSlips.Lead("job", 6.0).nats, quiet.nats)
        assertTrue(loud.nats < quiet.nats)
        assertTrue(ListedSlips.Lead("job", 6.0, around = 12.0).nats < loud.nats)
        // The next word is one of them, and what it says against the change speaks at full weight.
        assertEquals(loud.nats, ListedSlips.Lead("job", 1.0, around = 4.0).with(next = 5.0).nats, 1e-9)
        assertEquals(quiet.nats - 1.0, quiet.with(next = -1.0).nats, 1e-9)
    }

    @Test
    fun `a stricter strength asks for more`() {
        val limits = AutoCorrectStrength.entries.map { ListedSlips.limit(it, "hob") }
        assertEquals(limits.sortedDescending(), limits, "cautious, balanced, aggressive")
        assertEquals(3, limits.toSet().size)
        for (short in listOf("f", "og")) assertTrue(ListedSlips.limit(AutoCorrectStrength.BALANCED, short) > limit)
    }

    @Test
    fun `the strip shows both words among its first three and keeps its first place`() {
        fun strip(vararg words: String) = words.map { WordSuggestionCandidate(it) }
        val fix = WordSuggestionCandidate("the", isEligibleForAutoCommit = true)
        fun order(vararg words: String) = withSlipAtSpace(strip(*words), "thr", fix).map { it.text.toString() }
        assertEquals(listOf("through", "the", "thr", "three", "threw"), order("through", "three", "threw"))
        assertEquals(listOf("through", "the", "thr", "three"), order("through", "three", "the", "thr"))
        assertEquals(listOf("thr", "the", "through"), order("thr", "through", "the"))
        assertEquals(listOf("the", "thr", "through"), order("the", "through"))
        assertEquals(listOf("thr", "the"), order())
        // The word found is there once, and as the one Space takes.
        val marked = withSlipAtSpace(strip("the", "through"), "thr", fix).filter { it.isEligibleForAutoCommit }
        assertEquals(listOf("the"), marked.map { it.text.toString() })
    }

    @Test
    fun `offers come third, and change nothing where they can be seen already`() {
        fun strip(vararg words: String) = words.map { WordSuggestionCandidate(it, confidence = 1.0) }
        fun offered(offers: String, vararg strip: String) =
            withOffers(strip(*strip), "thr", strip(*offers.split(' ').toTypedArray())).map { it.text.toString() }
        assertEquals(listOf("three", "thr", "the", "throw"), offered("the", "three", "thr", "throw", "the"))
        assertEquals(listOf("three", "the"), offered("the", "three", "the"))
        assertEquals(listOf("three", "thr", "the", "throw"), offered("the", "three", "thr", "the", "throw"))
        assertEquals(listOf("the"), offered("the"))
        assertEquals(listOf("thr", "the", "her", "three"), offered("the her", "thr", "the", "three", "her"))
        // The typed word stays in sight.
        assertEquals(listOf("three", "thr", "the", "threw", "throw"), offered("the", "three", "threw", "thr", "throw"))
    }

    @Test
    fun `the last offer comes third, behind what matters more, and never first`() {
        fun strip(vararg words: String) =
            words.map { WordSuggestionCandidate(it.trimEnd('*'), isEligibleForAutoCommit = it.endsWith('*')) }
        fun offered(vararg strip: String, likelier: String? = null) =
            withLastOffer(strip(*strip), "thr", WordSuggestionCandidate("the"), likelier).map { it.text.toString() }
        assertEquals(listOf("thr", "three", "the", "threw"), offered("thr", "three", "threw"))
        assertEquals(listOf("thr", "the"), offered("thr"))
        assertEquals(listOf("thr", "the"), offered())
        // Behind the word typed, the one Space writes and the likelier one, as long as every strip shows those.
        assertEquals(listOf("three", "threw", "thr", "the", "her"), offered("three", "threw", "thr", "her"))
        assertEquals(listOf("three", "thr", "threw", "the"), offered("three", "thr", "threw*"))
        assertEquals(listOf("thr", "three", "Threw", "the"), offered("thr", "three", "Threw", likelier = "threw"))
        assertEquals(listOf("thr", "three", "the", "threw"), offered("thr", "three", "threw", likelier = "three"))
        assertEquals(listOf("a", "b", "the", "c", "d"), offered("a", "b", "c", "d", likelier = "d"))
        assertEquals(listOf("The", "three"), offered("The", "three"), "it is there already")
    }

    @Test
    fun `what stands behind the cursor is another word, or the rest of this one`() {
        assertEquals("ball", wordBehind(" ball over"))
        assertEquals("don't", wordBehind("  don't"))
        for (none in listOf("", " ", ", ball", "\nball", " \nball", " 5")) assertNull(wordBehind(none), "<$none>")
        assertTrue(goesOnBehind("ow") && goesOnBehind("'s") && goesOnBehind("5"))
        assertFalse(goesOnBehind("") || goesOnBehind(" ow") || goesOnBehind(".") || goesOnBehind("\n"))
    }

    @Test
    fun `a word written before was meant only where nothing spoke for the other one`() {
        val places = hob + ("thr" to 40_000)
        val slips = slips(places, pairs = "on the\t300\nthe job\t30\n", totals = "on\t1000\nthe\t1000\n")
        fun meant(typed: String, change: String, vararg before: List<String>) =
            slips.isMeant(typed, change, before.asSequence(), emptyMap())
        assertFalse(meant("hob", "job"), "never written before")
        assertTrue(meant("hob", "hop", listOf("on", "the")), "`hop` is no likelier there")
        assertFalse(meant("hob", "job", listOf("the")), "`job` was likelier there too: a slip left standing")
        assertTrue(meant("hob", "job", listOf("the"), listOf("on", "good")), "one place where it was meant is enough")
        assertFalse(meant("thr", "the", listOf("on")))
        // One of the commonest words says nothing about itself.
        assertFalse(meant("not", "hot", listOf("the")))
    }

    @Test
    fun `learned pairs count the same way, from the third time`() {
        val slips = slips(hob, pairs = "the job\t30\n", totals = "the\t1000\n")
        fun meant(learned: Map<String, Int>) = slips.isMeant("hob", "job", emptySequence(), learned)
        assertTrue(meant(mapOf("hot" to 2, "good" to 1)))
        assertFalse(meant(mapOf("hot" to 2)))
        assertFalse(meant(mapOf("the" to 9)), "a slip left standing is learned as well")
    }

    @Test
    fun `a word is looked for as a word of its own`() {
        assertEquals(listOf("The ", "The hob, (on a "), earlierPlaces("hob", "The hob, (on a Hob) hobby shob don't hob's ").toList())
        assertEquals(emptyList(), earlierPlaces("hob", "The hob" + " x".repeat(600)).toList(), "too far back")
        assertTrue(standsAlone("") && standsAlone("a ") && standsAlone("a (") && standsAlone("a \"") && standsAlone("a “"))
        assertFalse(standsAlone("log-") || standsAlone("and/") || standsAlone("@") || standsAlone("a)"))
    }

    // ── On the shipped word list and tables ──────────────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    @BeforeTest
    fun layOutKeys() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        TouchTrace.forget()
    }

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.forget()
    }

    private val host by lazy { ShippedHost(prefs) }
    private val provider by lazy { LatinLanguageProvider(host).also { runBlocking { it.readApostropheTables().join() } } }

    /**
     * What Space changes before the last word of [text]. [towards]: the keys its taps
     * landed almost on instead, by the letter's place in the word; every other tap hit its key in the middle. [taps]:
     * whether there were any taps, or a hardware keyboard.
     */
    private fun revised(
        text: String,
        vararg towards: Pair<Int, Char>,
        taps: Boolean = true,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): String? = revision(text, *towards, taps = taps, subtype = subtype, on = on)
        ?.takeIf { it.allowsEnding(null) }?.revised

    private fun revision(
        text: String,
        vararg towards: Pair<Int, Char>,
        taps: Boolean = true,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
        nextWritten: String? = null,
    ): WordRevision? {
        val next = text.substringAfterLast(' ')
        type(text.substringBeforeLast(' ').trimEnd().takeLastWhile { it.isLetter() }, *towards, taps = taps)
        TouchTrace.wordEnded()
        next.forEach { TouchTrace.commit(it.toString()) }
        return runBlocking { on.revisionBefore(subtype, composing(text, next), nextWritten) }
    }

    /** How far a tap goes towards the key it is said to go to. */
    private var missedBy = NEARLY

    private fun type(word: String, vararg towards: Pair<Int, Char>, taps: Boolean = true) {
        TouchTrace.forget()
        for ((i, ch) in word.withIndex()) {
            val (x, y) = EvalKeyboard.centres.getValue(ch.lowercaseChar())
            val (mx, my) = towards.firstOrNull { it.first == i }?.let { EvalKeyboard.centres.getValue(it.second) } ?: (x to y)
            if (taps) TouchTrace.pendingTap(x + (mx - x) * missedBy, y + (my - y) * missedBy)
            TouchTrace.commit(ch.toString())
        }
    }

    private fun composing(text: String, word: String, behind: String = ""): EditorContent {
        val range = EditorRange(text.length - word.length, text.length)
        return EditorContent(text + behind, 0, EditorRange.cursor(text.length), range, range)
    }

    /** The strip for the last word of [text] once it is typed, before [behind], what stands behind the cursor. */
    private fun strip(
        text: String,
        vararg towards: Pair<Int, Char>,
        taps: Boolean = true,
        behind: String = "",
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): List<SuggestionCandidate> {
        val word = text.takeLastWhile { it.isLetter() }
        type(word, *towards, taps = taps)
        return runBlocking { on.suggest(subtype, composing(text, word, behind), on.maxCandidates, true, true) }
    }

    /** What Space, or [mark], writes in place of the last word of [text], or null where the word stays. */
    private fun atSpace(
        text: String,
        vararg towards: Pair<Int, Char>,
        mark: Char? = null,
        taps: Boolean = true,
        behind: String = "",
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): String? = strip(text, *towards, taps = taps, behind = behind, subtype = subtype, on = on)
        .firstOrNull { it.isEligibleForAutoCommit }
        ?.takeIf { mayTakeAtMark(it, text.takeLastWhile { c -> c.isLetter() }, mark) }?.text?.toString()

    @Test
    fun `Space puts right a slip that spells another word`() {
        for ((text, meant) in listOf(
            "I saw tge" to "the", "thank tou" to "you", "salt amd" to "and", "I want ti" to "to",
            "It was good amd" to "and",
        )) {
            assertEquals(meant, atSpace(text, taps = false), text)
        }
        // At the start of a sentence, and with two letters missed, where the taps say so.
        assertEquals("The", atSpace("Thr", 2 to 'e'))
        assertEquals("The", atSpace("I came. Thr", 2 to 'e'))
        assertEquals("you", atSpace("I hope toy", 0 to 'y', 2 to 'u'))
        assertNull(atSpace("I hope toy"), "the same keys, both hit squarely")
        // Clear only once the next word is typed.
        assertNull(atSpace("Congrats on the new jog"))
    }

    @Test
    fun `the first word is read as one people begin with`() {
        assertEquals("Hi", atSpace("Gi", 0 to 'h'))
        assertEquals("Hi", atSpace("See you there. Ji", 0 to 'h'))
        assertEquals("let", atSpace("Haha, ket", 0 to 'l'))
        assertEquals("I", atSpace("sorry... j", 0 to 'i'))
        // Elsewhere the same letters may be anything.
        assertNull(atSpace("Judo gi", 0 to 'h'))
        for (text in listOf("Of", "Van", "Kit", "Dan", "Ann", "Aye", "Yo", "Gone", "Haha, no", "Mine", "Ate")) {
            assertNull(atSpace(text), text)
        }
    }

    @Test
    fun `a slip in a spelling of chat is put right, where it is no short one`() {
        assertEquals("Lol", atSpace("Lok", 2 to 'l'))
        assertEquals("Omg", atSpace("Img", 0 to 'o'))
        assertNull(atSpace("Lol", 2 to 'k'))
        assertNull(atSpace("I hope yr", 0 to 'u', 1 to 't'))
        assertNull(atSpace("We went to the dam", 2 to 'n'))
    }

    @Test
    fun `Space leaves right words, near misses among them`() {
        for (text in listOf(
            "Let's go hiking on", "I put it in", "We are not", "He had", "turn the hob",
            "The grass was white with rime", "I put a tin", "We will organise", "They were bot", "He is an ad",
        )) {
            assertNull(atSpace(text), text)
        }
        assertNull(atSpace("Let's go hiking on", 0 to 'i'), "`in` a hair's breadth away")
        assertNull(atSpace("Wait a sec", 2 to 'x'))
        assertNull(atSpace("Oh shit", 2 to 'u'))
        assertEquals("Tim", atSpace("I saw tim", 1 to 'o'), "a name keeps its letters")
        assertNull(atSpace("I love ur", 1 to 'e'), "a spelling of chat")
        // Words mixed up with one another wait for the next word.
        assertNull(atSpace("Yesterday I got a letter form"))
    }

    @Test
    fun `a word whose keys were hit well inside stays, however well another one goes with the words around it`() {
        missedBy = 0.15f
        for ((text, towards) in listOf(
            "have you dug into" to (1 to 'i'), "stands before the might of" to (0 to 'n'), "with a tin of" to (1 to 'o'),
        )) {
            assertNull(atSpace(text.substringBeforeLast(' '), towards), text)
            assertNull(revised(text, towards), text)
        }
        // A slip that lands as well is one still, where the word typed goes with nothing.
        assertEquals("the", revised("this is thr best", 2 to 'e'))
        assertEquals("just", atSpace("I hust", 0 to 'j'))
    }

    @Test
    fun `no form of a word is put in place of another, unless only that one can stand there`() {
        assertNull(atSpace("my biggest pet peeve"))
        assertNull(atSpace("the FDA approves"))
        assertNull(revised("Everyone agreed that"))
        assertEquals("excited", atSpace("The kids are very excites", 6 to 'd'))
        assertEquals("eyes", atSpace("Try to keep your eyed", 3 to 's'))
        assertNull(atSpace("the detention centre"))
        assertTrue(strip("the detention centre").any { it.text.toString() == "center" }, "it is still offered")
    }

    @Test
    fun `Space reads a contraction that lost more than its apostrophe`() {
        for ((text, meant) in listOf(
            "I dknt" to "don't", "we sont" to "don't", "I didn" to "didn't", "she doesnr" to "doesn't",
        )) {
            assertEquals(meant, atSpace(text, 1 to 'o', 0 to 'd'), text)
        }
        // Where the corrector puts in the letters alone.
        assertEquals("can't", atSpace("I cabt", 2 to 'n'))
        // A word of its own by accident, as any other slip.
        assertEquals("don't", atSpace("you font", 0 to 'd'))
        assertNull(atSpace("I like the font"))
    }

    @Test
    fun `dint is offered as don't and never becomes it unasked`() {
        // Many write `didn't` so, and the sentence would say the opposite.
        for (text in listOf("I dint", "But i dint", "she dint")) assertNull(atSpace(text, 1 to 'o'), text)
        assertNull(revised("I dint know", 1 to 'o'))
        assertTrue(strip("I dint", 1 to 'o').take(3).any { it.text.toString() == "don't" })
    }

    @Test
    fun `a single letter that stands for itself stays`() {
        for (text in listOf(
            "size f", "group f", "section f", "type f", "part f", "the symbol f", "vitamin f", "vitamin w", "option b", "step e",
        )) {
            assertNull(atSpace(text), text)
            assertNull(atSpace(text, taps = false), text)
        }
        for (text in listOf("and w are", "let t be", "where t is", "where h is", "let e be")) {
            assertNull(revised(text), text)
            assertNull(revised(text, taps = false), text)
        }
        // A tap beside the key, or a sentence that has no other place for it.
        assertEquals("a", atSpace("it was s", 0 to 'a'))
        assertEquals("to", revised("I was going t be"))
    }

    @Test
    fun `o is not read as I before the next word shows it`() {
        for (text in listOf("O", "o", "Yes. o", "but o")) assertNull(atSpace(text, 0 to 'i'), text)
        for (text in listOf("o well", "o no", "o my", "o I", "o hello")) assertNull(revised(text), text)
        assertEquals("I", revised("O think", 0 to 'i'))
        assertEquals("I", revised("and o have", 0 to 'i'))
        assertEquals("I", revised("o don't", 0 to 'i'))
    }

    @Test
    fun `words people say and hardly write stay`() {
        for (text in listOf(
            "who ate", "I love to sew", "the perfect gif", "you nerd", "such a goof", "I think he's a bot", "Bot",
            "a few tears", "raise your fist", "under oath", "a vase", "a good mmo", "we ate",
        )) {
            assertNull(atSpace(text), text)
        }
        for (text in listOf(
            "who ate my", "can you sew this", "that gif is", "you nerd is", "please pet me", "nut allergy", "a vase of",
            "rebase on", "walked onto the", "a bot is", "they were sued for",
        )) {
            assertNull(revised(text), text)
        }
        assertEquals("GPT", atSpace("ask chat gpt"))
        // They are slips still where the words around say so.
        assertEquals("first", revised("the fist time", 1 to 'i'))
        assertEquals("not", revised("I am bot sure", 0 to 'n'))
        assertEquals("good", revised("have a goof day", 3 to 'd'))
        assertEquals("are", revised("how ate you", 1 to 'r'))
        assertEquals("are", revised("we ate going", 1 to 'r'))
    }

    @Test
    fun `a rare word is not taken for the commoner one with two of its letters swapped`() {
        for (text in listOf("a hay bale", "put a lien", "she was a prefect", "Acme", "a coed", "on hwy")) {
            assertNull(atSpace(text), text)
        }
        assertEquals("the", atSpace("in teh"))
        assertEquals("able", atSpace("I will be bale"))
    }

    @Test
    fun `js stays behind what programmers write it with`() {
        for (text in listOf("the react js", "a Node js", "html css js", "written in js")) {
            assertNull(atSpace(text), text)
        }
        assertNull(revised("a node js server"))
        assertEquals("is", atSpace("this js", 0 to 'i'))
        assertEquals("is", atSpace("what js", 0 to 'i'))
    }

    @Test
    fun `thu stays behind another day and what is said of days`() {
        for (text in listOf("wed or thu", "tue, thu", "Mon and thu", "see you thu", "this thu", "are you free thu")) {
            assertNull(atSpace(text), text)
        }
        assertEquals("the", atSpace("in thu"))
        assertEquals("the", atSpace("this and thu"))
    }

    @Test
    fun `what has an owner gets the apostrophe of its possessive`() {
        for ((text, meant) in listOf(
            "this years team" to "year's", "last nights game" to "night's", "watched last weeks episode" to "week's",
            "next weeks meeting" to "week's", "my moms car" to "mom's", "at my dads house" to "dad's",
        )) {
            assertNull(atSpace(text.substringBeforeLast(' ')), text)
            assertEquals(meant, revised(text), text)
        }
        for (text in listOf(
            "the last weeks were", "the last years model", "in his last years with", "over the next months the",
            "last years of", "ten years later", "my moms and", "my moms took", "their moms made", "all moms do",
        )) {
            assertNull(revised(text), text)
        }
    }

    @Test
    fun `every word for a time or a parent gets that apostrophe, however common its plural is`() {
        for (times in MixUps.TIMES) for (before in listOf("this", "last", "next", "in last", "compared to last")) {
            for (next in listOf("news", "headlines", "episode", "rent")) {
                assertEquals(times.dropLast(1) + "'s", revised("$before $times $next"), "$before $times $next")
            }
        }
        for (parents in MixUps.PARENTS) for (before in listOf("my", "your", "at his", "I like her")) {
            for (next in listOf("car", "house", "old", "birthday")) {
                assertEquals(parents.dropLast(1) + "'s", revised("$before $parents $next"), "$before $parents $next")
            }
            assertEquals(parents.dropLast(1) + "'s", revised("$before $parents a"), "$before $parents a nurse")
        }
    }

    @Test
    fun `none of them does where the plural is meant`() {
        for (times in MixUps.TIMES) for (text in listOf(
            "I wrote this $times ago", "I said this $times before", "over the last $times we", "the next $times will",
            "it can last $times without", "it may last $times longer", "these last $times it", "his last $times with",
            "last $times I", "this $times old", "in last $times the", "it is meant to last $times in",
            "it only has to last $times rather",
        )) {
            assertNull(revised(text), text)
        }
        for (parents in MixUps.PARENTS) for (text in listOf(
            "my $parents are", "my $parents and", "their $parents car", "the $parents group", "your $parents were",
        )) {
            assertNull(revised(text), text)
        }
    }

    @Test
    fun `an age, a graphics card and a unit stay as they are after their number`() {
        assertEquals("to", atSpace("I want ti", 1 to 'o'))
        for (text in listOf("a 1050 ti", "my 3080 ti")) assertNull(atSpace(text, 1 to 'o'), text)
        for (text in listOf("he is 55 yo", "a 30 yo")) assertNull(atSpace(text, 0 to 't'), text)
        assertNull(revised("a 1050 ti with", 1 to 'o'))
        assertEquals("he", atSpace("I think hr", 1 to 'e'))
        for (text in listOf("in 2 hr", "back in 15 hr")) assertNull(atSpace(text, 1 to 'e'), text)
        assertNull(atSpace("streaming on at 8 pm", 0 to 'o', 1 to 'n'))
        assertNull(revised("streaming on at 8 pm EST", 0 to 'o', 1 to 'n'))
        assertNull(atSpace("add 50 ml", 0 to 'm', 1 to 'k'))
        assertEquals("yes", atSpace("She said yrs", 1 to 'e'))
        for (text in listOf("almost 7 yrs", "It was 2 yrs")) assertNull(atSpace(text, 1 to 'e'), text)
        assertEquals("on", atSpace("the last 73 ob", 1 to 'n') ?: revised("the last 73 ob the", 1 to 'n'), "other words do not")
    }

    @Test
    fun `a word becomes no third one once a change of it was taken back`() {
        val undone = UndoneCorrections()
        val own = object : LatinLanguageProvider.Host by ShippedHost(prefs) {
            override suspend fun tookBack(lang: String, typed: String) = undone.tookBack(lang, typed, withStored = true)
        }
        val on = LatinLanguageProvider(own)
        fun toM() = atSpace("it sone", 2 to 'm', on = on)
        fun toD() = atSpace("it sone", 0 to 'd', on = on)
        assertEquals("some" to "done", toM() to toD())
        undone.note("en", "sone", "some", learningAllowed = true)
        assertEquals(null to null, toM() to toD(), "wherever its taps land the next time")
        assertNull(revised("it sone of", 0 to 'd', on = on))
        undone.forget("en", "sone", "some")
        assertEquals("done", toD(), "picked from the strip after all")
    }

    @Test
    fun `a word the list lacks is only ever read as a contraction, and not where it may be meant`() {
        // The corrector's own words stay the corrector's.
        assertEquals("sent", atSpace("the letter was semt", 2 to 'n'))
        assertEquals("it'd", atSpace("I think itd"), "another contraction")
        assertEquals("Don't", atSpace("I met Dknt", 1 to 'o'), "and it knows no name that looks like that")
        assertNull(atSpace("I met Cabt", 2 to 'n', taps = false), "but this may be one")
        assertNull(atSpace("I DKNT", 1 to 'o'))
        assertNull(atSpace("run `dknt", 1 to 'o'))
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        assertEquals("don't", atSpace("I dknt", 1 to 'o', on = on))
        own.learned.promote("dknt", -1L, "en-US")
        runBlocking { on.onPersonalVocabularyChanged() }
        assertNull(atSpace("I dknt", 1 to 'o', on = on))
    }

    @Test
    fun `the strip marks a contraction at once where no longer word begins like that`() {
        val fix = strip("I dknt", 1 to 'o').single { it.isEligibleForAutoCommit }
        assertFalse(fix.mayStillGrow)
        assertTrue(fix.onlyAtWordEnd, "an apostrophe may still follow")
        assertTrue(strip("you font", 0 to 'd').single { it.isEligibleForAutoCommit }.mayStillGrow)
    }

    @Test
    fun `a name typed small is a slip like any word, and gets its capital where it is none`() {
        assertEquals("it", atSpace("I can do jr", 0 to 'i', 1 to 't'))
        assertEquals("Dan", atSpace("I went there with dan"))
        assertEquals("Dan", atSpace("I went there with dan", 0 to 'c'), "whatever the tap says")
        assertNull(atSpace("I can do Jr", 0 to 'i', 1 to 't'), "the capital was typed on purpose")
        // For "how", nearly every time.
        assertEquals("how", atSpace("I know hoe", 2 to 'w'))
    }

    @Test
    fun `Space asks what the next word asks`() {
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        fun thr(text: String, subtype: Subtype = Subtype.DEFAULT) = atSpace(text, 2 to 'e', subtype = subtype, on = on)
        assertEquals("the", thr("I just thr"))
        for (text in listOf(
            "I just Thr", "I just THR", "I just @thr", "I just and/thr", "I just co-thr", "I run `just thr",
        )) {
            assertNull(thr(text), text)
        }
        assertNull(atSpace("wir gehen morgen amd", taps = false, on = on), "after words that are no English")
        assertNull(atSpace("Our gas hob is new. It is a good hob", 0 to 'j'), "meant earlier in the field")
        assertEquals("job", atSpace("It is a good hob", 0 to 'j'))
        assertNull(thr("I just thr", Subtype.DEFAULT.copy(primaryLocale = FlorisLocale.from("de", "DE"))))
        own.addressField = true
        assertNull(thr("I just thr"))
        own.addressField = false
        own.learned.promote("thr", -1L, "en-US")
        runBlocking { on.onPersonalVocabularyChanged() }
        assertNull(thr("I just thr"))
    }

    @Test
    fun `only a word typed just now is looked at`() {
        assertEquals("you", atSpace("thank tou"))
        TouchTrace.forget()
        fun marked() = runBlocking {
            provider.suggest(Subtype.DEFAULT, composing("thank tou", "tou"), provider.maxCandidates, true, true)
        }.any { it.isEligibleForAutoCommit }
        assertFalse(marked(), "pasted, dictated or written earlier")
        type("tou")
        assertTrue(marked())
    }

    @Test
    fun `a word behind the cursor counts as the next one, and letters right behind it as the word's own`() {
        assertNull(atSpace("I just thr", 2 to 'e', behind = "ow it"), "the cursor inside `throw`")
        assertEquals("the", atSpace("I just thr", 2 to 'e', behind = " ball"))
        // Not clear by the words before alone, nor to be taken where the word behind speaks for the typed one.
        assertNull(atSpace("I got a letter form"))
        assertEquals("from", atSpace("I got a letter form", behind = " my mother"))
        assertNull(atSpace("I got a letter form", behind = "\nmy mother"), "another line")
    }

    @Test
    fun `where the word may go on or a mark belongs to it, it stays`() {
        assertEquals("you", atSpace("thank tou", mark = '.'), "no next word comes after a full stop")
        assertEquals("you", atSpace("thank tou", mark = ','))
        assertNull(atSpace("thank tou", mark = '\''))
        assertNull(atSpace("thank tou", mark = '-'))
        // Initials and abbreviations keep their full stop.
        assertEquals("a", atSpace("it was s", 0 to 'a'))
        assertNull(atSpace("it was s", 0 to 'a', mark = '.'))
        assertTrue(ListedSlips.staysAtFullStop("mt") && ListedSlips.staysAtFullStop("s"))
        assertTrue(ListedSlips.staysAtFullStop("mr"), "and no Me. Smith")
        assertFalse(ListedSlips.staysAtFullStop("tou"))
    }

    @Test
    fun `the strip waits with its mark, and shows the typed word too`() {
        val strip = strip("I just thr", 2 to 'e')
        val fix = strip.single { it.isEligibleForAutoCommit }
        assertEquals("the", fix.text.toString())
        assertTrue(fix.mayStillGrow && fix.onlyAtWordEnd)
        assertTrue(strip.take(3).any { it.text.toString() == "thr" } && fix in strip.take(3), "$strip")
        // The first place is what it is without the taps that make a slip of the word.
        TouchTrace.forget()
        val untouched = runBlocking {
            provider.suggest(Subtype.DEFAULT, composing("I just thr", "thr"), provider.maxCandidates, true, true)
        }
        assertEquals(untouched.first().text.toString(), strip.first().text.toString())
    }

    @Test
    fun `a word that is likelier by too little for Space is offered`() {
        fun offered(text: String, meant: String, vararg towards: Pair<Int, Char>): Boolean {
            val strip = strip(text, *towards)
            assertTrue(strip.none { it.isEligibleForAutoCommit }, text)
            return meant in strip.take(3).map { it.text.toString() }
        }
        assertTrue(offered("the last jog", "job", 2 to 'b'))
        assertFalse(offered("the last jog", "job"), "the key hit squarely")
        // Half of `house` more likely than a missed `hi`.
        assertFalse(offered("It is within walking distance of my ho", "hi", 1 to 'i'))
    }

    /** The first three of the strip for the last word of [text], tapped in the middle of its keys. */
    private fun shown(text: String, behind: String = "", on: LatinLanguageProvider = provider): List<String> {
        val strip = strip(text, behind = behind, on = on)
        assertTrue(strip.none { it.isEligibleForAutoCommit }, text)
        return strip.take(3).map { it.text.toString() }
    }

    @Test
    fun `what else a finished word may have been is one tap away, whatever the taps say`() {
        for ((text, meant) in listOf(
            "so nappy" to "happy", "she leaner" to "cleaner", "I sill" to "still", "it must bee" to "be",
            "she wishes" to "wished", "a pan" to "plan",
        )) {
            assertTrue(meant in shown(text), "$text: ${shown(text)}")
        }
    }

    @Test
    fun `words mixed up with one another are always offered for one another`() {
        for ((text, other) in listOf(
            "over their" to "there", "I like there" to "their", "bigger then" to "than", "I ate to" to "too",
            "Loose" to "Lose", "I have payed" to "paid", "too quite" to "quiet",
        )) {
            assertTrue(other in shown(text), "$text: ${shown(text)}")
        }
    }

    @Test
    fun `the owner is offered for a plural after my, your or last`() {
        for ((text, owner) in listOf(
            "my mums" to "mum's", "my sisters" to "sister's", "last weeks" to "week's", "his brothers" to "brother's",
        )) {
            assertTrue(owner in shown(text), "$text: ${shown(text)}")
        }
        assertFalse("sister's" in shown("two sisters"))
        assertFalse("clas's" in shown("my class"))
    }

    @Test
    fun `a word that stood there already is asked about as well`() {
        fun older(text: String, behind: String): List<String> {
            TouchTrace.forget()
            val content = composing(text, text.substringAfterLast(' '), behind)
            val strip = runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
            assertTrue(strip.none { it.isEligibleForAutoCommit }, text)
            return strip.take(3).map { it.text.toString() }
        }
        assertTrue("find" in older("come fund", " us"), "${older("come fund", " us")}")
        assertTrue("there" in older("we went their", " yesterday"))
    }

    @Test
    fun `no other word is offered where none may be put in`() {
        assertFalse("find" in shown("run `fund"), "code")
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        assertTrue("happy" in shown("so nappy", on = on))
        own.learned.promote("nappy", -1L, "en-US")
        runBlocking { on.onPersonalVocabularyChanged() }
        assertFalse("happy" in shown("so nappy", on = on), "the user's own word")
        // Nor one that is never brought up.
        for (text in listOf("a duck", "a shot", "oh shot", "a hick")) {
            assertTrue(shown(text).none { SlipOdds.isNeverPutIn(it) || OffensiveWords.neverOffered(it) }, text)
        }
    }

    @Test
    fun `alone on its line a word needs to lead by more for Enter`() {
        fun waits(text: String, vararg towards: Pair<Int, Char>) =
            strip(text, *towards).single { it.isEligibleForAutoCommit }.notAtLineBreak
        assertTrue(waits("Hob", 0 to 'j'), "`Job` by a little")
        assertFalse(waits("Wjat", 1 to 'h'), "`What` by far")
        assertFalse(waits("a jog", 2 to 'b'), "and with a word before it as anywhere")
    }

    @Test
    fun offerLikelyFixesBehindCompletionsWhenAutocorrectIsOff() {
        val was = prefs.suggestion.autoCorrect.get()
        try {
            runBlocking { prefs.suggestion.autoCorrect.set(false) }
            for ((text, expected) in mapOf(
                "We wrote transferd" to "transferred", "I hope you had a gret" to "great",
                "I am sure you could not sp" to "speak", "The speaker was restrai" to "restrained",
            )) {
                val choices = strip(text)
                assertTrue(choices.none { it.isEligibleForAutoCommit }, text)
                assertTrue(choices.take(3).any { it.text.toString() == expected }, "$text $choices")
            }
            val choices = strip("We wrote gret").map { it.text.toString() }
            assertEquals(listOf("Gretchen", "Greta", "great"), choices.take(3))
            assertEquals(1, choices.count { it == "great" })
        } finally {
            runBlocking { prefs.suggestion.autoCorrect.set(was) }
        }
    }

    @Test
    fun `without auto-correction the other word is only offered`() {
        val was = prefs.suggestion.autoCorrect.get()
        runBlocking { prefs.suggestion.autoCorrect.set(false) }
        try {
            val strip = strip("I just thr", 2 to 'e')
            assertTrue(strip.none { it.isEligibleForAutoCommit })
            assertTrue(strip.take(3).any { it.text.toString() == "the" }, "$strip")
        } finally {
            runBlocking { prefs.suggestion.autoCorrect.set(was) }
        }
    }

    @Test
    fun `the strength decides how much Space asks`() {
        val was = prefs.correction.autoCorrectStrength.get()
        // At Cautious, Balanced and Aggressive.
        fun atEach(text: String, vararg towards: Pair<Int, Char>, taps: Boolean = true) =
            AutoCorrectStrength.entries.map { strength ->
                runBlocking { prefs.correction.autoCorrectStrength.set(strength) }
                atSpace(text, *towards, taps = taps)
            }
        try {
            assertEquals(listOf("you", "you", "you"), atEach("thank tou", 0 to 'y'))
            assertEquals(listOf(null, "job", "job"), atEach("a jog", 2 to 'b'))
            assertEquals(listOf(null, null, "the"), atEach("I just thr", taps = false))
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(was) }
        }
    }

    @Test
    fun `a slip that spells another word is put right once the next word is typed`() {
        for ((text, meant) in listOf(
            "I just thr ball" to "the", "I just got hone from" to "home",
            "Thinking od you" to "of", "thank tou so" to "you", "salt amd pepper" to "and", "I want ti go" to "to",
        )) {
            assertEquals(meant, revised(text, taps = false), text)
        }
        // A near miss is read as one, and a key hit squarely takes more to doubt.
        assertEquals("job", revised("Congrats on the new jog at", 2 to 'b'))
        assertEquals("you", revised("I hope toy are", 0 to 'y', 2 to 'u'), "two near misses in one word")
        assertNull(revised("I hope toy are"), "the same keys, both hit squarely")
    }

    @Test
    fun aQuestionCanResolveAnEarlierGuess() {
        for ((text, source, result) in listOf(
            Triple("Wherever you been", "Whereve", "Where've"),
            Triple("So wherever they gone", "whereve", "where've"),
            Triple("Whenever I seen", "Whenve", "When've"),
        )) {
            val edit = assertNotNull(revision(text), text)
            assertEquals(result, edit.revised)
            assertEquals(source, edit.correctedFrom)
            assertFalse(edit.restoresTyped)
        }
        for (text in listOf(
            "Wherever you go", "Wherever I live", "Wherever you put", "Wherever we met",
            "Whenever we have", "Whenever you said", "Wherever they left", "Wherever she goes",
        )) assertNull(revised(text), text)
    }

    @Test
    fun aShortFormNeedsTheOriginalTapsToBecomeWhatever() {
        for ((text, source, result) in listOf(
            Triple("What've you like", "Whatve", "Whatever"),
            Triple("Take what've you need", "whatve", "whatever"),
            Triple("What've I do", "Whatve", "Whatever"),
            Triple("Who've did", "Whove", "Whoever"),
            Triple("Who've wants", "Whove", "Whoever"),
            Triple("Do it how've you want", "howve", "however"),
            Triple("How've hard you", "Howve", "However"),
        )) {
            val edit = assertNotNull(revision(text), text)
            assertEquals(source, edit.correctedFrom)
            assertEquals(result, edit.revised)
            assertFalse(edit.restoresTyped)
        }
        for (text in listOf(
            "What've you done", "What've you put", "What've you read", "Who've you seen", "How've things been",
            "How've you felt", "Those who've worked", "All the people who've made", "What've I got",
            "How've shows", "What've changes", "What've systems", "How've looks", "What've prices",
            "Try `what've you like", "See #who've did", "What've  you like",
        )) assertNull(revised(text), text)
    }

    @Test
    fun aPronounCanResolveWhysUnlessThePhraseMeansThePlural() {
        assertEquals("why's", revised("Tell me whys he"))
        assertEquals("why's", revised("I wonder whys that"))
        assertNull(revised("Tell me the whys he"))
        assertNull(revised("The hows and whys that"))
        assertNull(revised("We ask 5 whys that"))
    }

    @Test
    fun `a revision says where the word stands and what follows it`() {
        val home = assertNotNull(revision("I just got hone  from", taps = false))
        assertEquals("hone" to "home", home.typed to home.revised)
        assertEquals(11, home.start)
        assertEquals("  " to "from", home.between to home.next)
    }

    @Test
    fun `a slip in the next word does not hide the one before it`() {
        // `frpm` says nothing about `hone`, and "from" that Space writes for it does.
        val home = assertNotNull(revision("I just got hone frpm", taps = false, nextWritten = "from"))
        assertEquals("home" to "from", home.revised to home.next)
        assertNull(revision("I just got hone frpm", taps = false), "nor is anything known by the slip alone")
        // Two words that Space makes of one: the first follows.
        assertEquals("home", revision("I just got hone fromthe", taps = false, nextWritten = "from the")?.revised)
        // A word put there by a tap on the strip is not one that Space corrects.
        type("hone", taps = false)
        TouchTrace.wordEnded()
        TouchTrace.reset()
        val picked = composing("I just got hone frpm", "frpm")
        assertNull(runBlocking { provider.revisionBefore(Subtype.DEFAULT, picked, nextWritten = "from") })
    }

    @Test
    fun `a capital that Space or the sentence gave a word does not make it meant`() {
        // `Hus` is a name: written so in mid-sentence it is meant, and at a start the capital is the sentence's.
        assertEquals("His", revised("Hus brother", 1 to 'i'))
        assertNull(revised("I met Hus brother", 1 to 'i'))
        // Typed small, it is the list that gave it the capital, at Space.
        type("hus", 1 to 'i')
        TouchTrace.wordEnded()
        "brother".forEach { TouchTrace.commit(it.toString()) }
        val text = composing("I met Hus brother", "brother")
        assertEquals("his", runBlocking { provider.revisionBefore(Subtype.DEFAULT, text) }?.revised)
    }

    /** What the word before [next] becomes, a word the list lacks that Space left as it was after [before]. */
    private fun onceMore(
        before: String,
        word: String,
        next: String,
        standing: String = word,
        on: LatinLanguageProvider = provider,
    ): String? {
        assertNull(atSpace("$before$word", on = on), "$word is changed at Space already")
        TouchTrace.wordEnded()
        next.forEach { TouchTrace.commit(it.toString()) }
        return runBlocking { on.revisionBefore(Subtype.DEFAULT, composing("$before$standing $next", next)) }?.revised
    }

    @Test
    fun `a slip in the first word of a name becomes the word as the name has it`() {
        fun first(text: String, nextWritten: String? = null) = revision(text, nextWritten = nextWritten)?.revised
        assertEquals("New", first("to nee york", nextWritten = "York"))
        assertEquals("New", first("in mew zealand", nextWritten = "Zealand"))
        assertEquals("Black", first("on back friday", nextWritten = "Friday"))
        val name = assertNotNull(revision("from nee jersey"))
        assertEquals("New", name.revised)
        assertEquals("Jersey", name.capitalizedNext)
        assertNull(revision("my nee jersey")?.capitalizedNext, "a shirt")
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        assertEquals("new", first("to nee york", nextWritten = "York"))
        assertEquals("new", first("from nee jersey"))
        assertNull(revision("from nee jersey")?.capitalizedNext)
    }

    @Test
    fun `a word the list lacks is weighed once more with the next word`() {
        assertEquals("talk", onceMore("Did you ", "talt", "to"))
        assertEquals("there", onceMore("Because ", "ther", "is"))
        assertNull(onceMore("Did you ", "talt", "xylophone"), "nothing is known of that word")
        assertNull(onceMore("Did you ", "talt", "to", standing = "tolt"), "another word stands there now")
        val undone = UndoneCorrections()
        val on = LatinLanguageProvider(
            object : LatinLanguageProvider.Host by ShippedHost(prefs) {
                override suspend fun tookBack(lang: String, typed: String) = undone.tookBack(lang, typed, withStored = true)
            },
        )
        undone.note("en", "talt", "tale", learningAllowed = true)
        assertNull(onceMore("Did you ", "talt", "to", on = on), "a change of it was taken back")
    }

    @Test
    fun `im is in where the words before and the tap say so`() {
        assertEquals("in", atSpace("I am very interested im", 1 to 'n'))
        assertEquals("I'm", atSpace("Yes, im"))
        assertEquals("I'm", atSpace("I think im"))
        // With its capital, or where the tap was in the middle of the m, it is the contraction as before.
        assertEquals("I'm", atSpace("Im", 1 to 'n'))
    }

    @Test
    fun `also at the start of a sentence and after a comma`() {
        assertEquals("The", revised("Thr other", 2 to 'e'), "with the keyboard's capital")
        assertEquals("The", revised("I came. Thr other", 2 to 'e'))
        assertEquals("the", revised("thr other", 2 to 'e'))
        assertEquals("the", revised("If so, thr other", 2 to 'e'))
        assertEquals("the", revised("(thr other", 2 to 'e'))
    }

    @Test
    fun `the apostrophe of I'd comes back`() {
        assertEquals("I'd", revised("I think id be"))
        assertEquals("I'd", revised("Id rather"))
        // Its capital is the pronoun's in mid-sentence too, where any other one is a name's.
        assertEquals("I'd", revised("If it weren't for him, Id be"))
        assertEquals("I'll", revised("If you don't come down, Ill be"))
        for (text in listOf("id have", "id go", "id prefer", "if id known", "and id love", "yeah id say")) {
            assertEquals("I'd", revised(text), text)
        }
        assertNull(revised("Show me your id before"))
        assertNull(revised("will my id be"))
        assertNull(revised("the user id is"))
        assertNull(revised("account id required"))
        assertNull(revised("my id already"))
        assertNull(revised("member id required"))
        assertEquals("is", revised("This id a"))
        assertEquals("is", revised("Doing this id wrong", 1 to 's'))
        assertEquals("I'd", revised("I thought that id be"))
        assertEquals("I'd", revised("Id better"))
        assertNull(revised("I need your id card"))
    }

    @Test
    fun `words mixed up with one another are told apart by both neighbours`() {
        for ((text, meant) in listOf(
            "Yesterday I got a letter form my" to "from", "It is bigger then the" to "than", "You could of been" to "have",
            "I love there new" to "their", "I don't know weather it" to "whether",
        )) {
            assertEquals(meant, revised(text), text)
        }
        for (text in listOf(
            "Please fill in this form and", "First we eat and then we", "A cup of tea", "We went there for", "The weather is",
            "It was worse than the", "I want to go", "They live in their own", "a new version of you", "still of the belief",
        )) {
            assertNull(revised(text), text)
        }
        // "to much" is hardly ever meant, while "to many" and "to late" may be.
        for (text in listOf("way to much", "this is to much", "you eat to much")) {
            assertEquals("too", revised(text), text)
        }
        assertEquals("Too", revised("To much"))
        for (text in listOf("it led to much", "due to much", "it never amounts to much")) {
            assertNull(revised(text), text)
        }
        assertNull(revised("I talk to many"))
        assertNull(revised("due to late"))
        // Only the next word tells, so nothing is known of it before.
        val slips = slips(mapOf("form" to 700, "from" to 40), pairs = "letter from\t900\n", totals = "letter\t1000\n")
        val mixUp = slips.mixUps("form", listOf("letter"), "my").single()
        assertEquals("from", mixUp.word)
        assertTrue(mixUp.nats > slips.leads("form", null, listOf("letter")).single().nats)
        assertEquals(emptyList(), slips.mixUps("hone", listOf("letter"), "my"))
    }

    @Test
    fun `somebody passed two years ago, and walked past two houses`() {
        for (text in listOf("my mom passed two", "he passed 3", "she passed ten", "we passed one", "passed five")) {
            assertNull(revised(text), text)
        }
        for (text in listOf(
            "walked passed the", "he ran passed me", "he walked passed two", "half passed 3", "half passed six",
            "it is ten passed eight", "in the passed two",
        )) {
            assertEquals("past", revised(text), text)
        }
    }

    @Test
    fun `of is have only after could, must and their like`() {
        for (before in listOf("i could", "should", "he couldn't", "must not", "would never", "i'd")) {
            assertEquals(listOf("have"), MixUps.meantBy("of", before.split(' ')), before)
        }
        for (before in listOf("version", "or not", "not", "can", "the might", "full might", "a must", "in may", "")) {
            assertEquals(emptyList(), MixUps.meantBy("of", before.split(' ').filter { it.isNotEmpty() }), before)
        }
        assertEquals(listOf("from"), MixUps.meantBy("form", emptyList()))
    }

    @Test
    fun anAuxiliaryAndAParticipleCanSettleOf() {
        for (text in listOf(
            "We wouldn't of thought", "They can’t of known", "You needn't of waited", "It might already of gone",
            "She shouldn't of guessed", "We'd of agreed", "I'd never of met", "They could easily of missed",
            "We should not of asked", "You won't of to",
        )) assertEquals("have", revised(text), text)
        for (text in listOf(
            "We would of course", "I may of course", "The might of a", "The full might of the",
            "A must of a", "In May of last", "We would #of guessed", "Try `you would of guessed",
            "We would OF guessed", "Our version of known", "A list of registered",
        )) assertNull(revised(text), text)
    }

    @Test
    fun aMissingApostropheAndOfCanShareOneEdit() {
        for ((text, want) in listOf(
            "If only id of known" to "I'd have", "If only Id of listened" to "I'd have",
            "If only shed of seen" to "she'd have", "I wish id of told" to "I'd have",
        )) {
            val change = assertNotNull(revision(text), text)
            assertEquals(want, change.revised, text)
            assertEquals(" ", change.between)
            assertEquals(text.substring(change.start), change.typed + " " + change.next)
        }
        for (text in listOf(
            "Id of known", "User id of registered", "If only ID of known", "My shed of used",
            "I wish id of course", "Try `if only id of known", "If only #id of known", "If only id  of known",
        )) assertNull(revised(text), text)
    }

    @Test
    fun `a last letter hit twice that makes a rare word is taken back once the next word is there`() {
        for ((text, meant) in listOf(
            "shouting it from thee rooftops" to "the", "he left thee house" to "the", "It should bee up" to "be",
            "I'm not going to bee there" to "be", "there may be truth inn the" to "in", "every day wee hit" to "we",
            "didn't you see them att dinner" to "at", "I want to doo that" to "do",
        )) {
            assertEquals(meant, revised(text), text)
        }
        for (text in listOf(
            "I love thee with", "not for thee but", "I shall not leave thee alone", "a bee stung", "the queen bee and",
            "busy as a bee today", "we stayed at an inn near", "the inn was", "a wee bit", "the wee man", "a wee dram",
            "black goo on", "a hiss of", "it is soo good", "we have too many", "he took off the",
        )) {
            assertNull(revised(text), text)
        }
        // Not at Space, where nothing tells yet what follows.
        for (text in listOf("I love thee", "to thee", "a bee", "the inn", "just wee")) assertNull(atSpace(text), text)
    }

    @Test
    fun `right words stay, near misses among them`() {
        for (text in listOf(
            "Let's go hiking on Sunday", "I put it in the", "We are not spending our money", "He had a good time",
            "The grass was white with rime in", "turn the hob off", "a bit of a wad of", "I sat on it",
        )) {
            assertNull(revised(text), text)
        }
        assertNull(revised("Let's go hiking on Sunday", 0 to 'i'), "`in` a hair's breadth away")
        assertNull(revised("We will organise the"), "British")
        assertNull(revised("I realise that"))
    }

    @Test
    fun `only a word on its own, written small, is asked about`() {
        assertEquals("the", revised("I just thr ball", 2 to 'e'))
        for (text in listOf(
            "I just Thr ball", "I just THR ball", "I just @thr ball", "I just and/thr ball", "I just co-thr ball",
            "I just thr, ball", "I run `just thr ball",
        )) {
            assertNull(revised(text, 2 to 'e'), text)
        }
        // A name the list writes with a capital, a spelling of chat, a swear word.
        assertNull(revised("I saw tim to"))
        assertNull(revised("Aww thanks, I love ur new"))
        assertNull(revised("Please let em know"))
        assertNull(revised("Oh shit the", 2 to 'u'))
        assertNull(revised("Wait a sec please", 2 to 'x'))
    }

    @Test
    fun `nothing is changed in a field for addresses, nor a word this user or their other language holds`() {
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        assertEquals("the", revised("I just thr ball", 2 to 'e', on = on))
        own.addressField = true
        assertNull(revised("I just thr ball", 2 to 'e', on = on))
        own.addressField = false
        own.learned.promote("thr", -1L, "en-US")
        runBlocking { on.onPersonalVocabularyChanged() }
        assertNull(revised("I just thr ball", 2 to 'e', on = on))
        assertNull(revised("I just thr ball", 2 to 'e', subtype = Subtype.DEFAULT.copy(primaryLocale = FlorisLocale.from("de", "DE"))))
    }

    @Test
    fun `words before that are no English ask for more`() {
        assertEquals("the", revised("we saw the man thr ball", taps = false))
        assertNull(revised("wir gehen morgen thr ball", taps = false))
    }

    @Test
    fun `a word meant earlier in the field is meant again, and a slip left standing is not`() {
        assertEquals("job", revised("It is a good hob for", 0 to 'j'))
        assertNull(revised("Our gas hob is new. It is a good hob for", 0 to 'j'))
        assertEquals("you", revised("I love tou. See tou at", 0 to 'y'))
    }

    @Test
    fun `the taps of the word before are its own`() {
        // The same two words with the next word typed: only where the `g` of `jog` landed differs.
        assertEquals("job", revised("Congrats on the new jog and", 2 to 'b'))
        assertNull(revised("Congrats on the new jog and"))
    }

    private companion object {
        /** How far a missed tap went towards the key that was meant: just short of the border. */
        const val NEARLY = 0.45f
    }

    @Test
    fun `ordinary nouns and verbs survive taps near the edge of the key`() {
        for ((text, i, key) in listOf(
            Triple("the tram got", 1, 'e'), Triple("something nut free", 0, 'b'),
            Triple("the hob is", 0, 'j'), Triple("I nearly threw my", 4, 'e'), Triple("Thus it", 2, 'i'),
        )) {
            assertNull(atSpace(text.substringBeforeLast(' '), i to key), text)
            assertNull(revised(text, i to key), text)
        }
        assertNull(revised("Kids ate already"))
        assertEquals("are", revised("we ate going", 1 to 'r'))
        assertEquals("job", atSpace("good hob", 0 to 'j'))
    }

    @Test
    fun `a singular article outweighs a frequent plural pair for a one letter slip`() {
        for (word in listOf("infectoon", "infedtion")) {
            assertEquals("infection", atSpace("I have an ear $word"), word)
        }
        assertNull(atSpace("frequent ear infections"))
        assertEquals("infections", atSpace("I have ear infectoon"))
    }

    @Test
    fun `a noun resolves an ambiguous preposition and a doubled e`() {
        assertNull(revised("He is kn the"))
        assertEquals("on", revised("He is kn the bus"))
        assertEquals("in", revised("He is kn the house"))
        assertEquals("The", revised("Thee mums"))
        assertNull(revised("I love thee always"))
    }

    @Test
    fun `short forms stay in the right context`() {
        for (text in listOf("Hw", "my hw", "Hr", "the og", "working ot", "on ig", "ofc", "I noe")) {
            assertNull(atSpace(text), text)
        }
        assertEquals("he", atSpace("I think hr", 1 to 'e'))
    }

    @Test
    fun `use the next word to distinguish degree from direction`() {
        assertEquals("too", revised("It's to hot"))
        assertEquals("too", revised("I'm to tired"))
        assertNull(revised("go to work"))
        assertNull(revised("I went to Hot"))
        assertNull(revised("the key is to work"))
    }

    @Test
    fun bothNeighboursHelpDistinguishToFromToo() {
        for (text in listOf(
            "it is to cold", "we are to late", "it is a bit to hot", "I have to many", "they talk to fast",
            "She is to shy", "It is to close to", "that's to young",
        )) {
            assertEquals("too", revised(text), text)
        }
        for (text in listOf(
            "I want too go", "I'm going too the", "we need too leave", "I want you too help",
            "she asked me too help", "I have too do", "I need too close the",
        )) {
            assertEquals("to", revised(text), text)
        }
        for (text in listOf(
            "he has been to many", "I talk to many", "this seems to many", "the plan was to slow",
            "the idea is to quiet", "I go to fast", "you too have", "we went too far", "one too many",
            "go to Long", "the goal is to clear", "it's too close to", "try not to fast",
            "they went to long", "too big and too brown", "don't get too close", "they look too red",
            "he said too mean", "keep too still", "a too modern", "use `want too go", "see src/too go",
        )) {
            assertNull(revised(text), text)
        }
        assertTrue(UndoneCorrections.turnsOnSentence("en", "Too", "to"))
    }

    @Test
    fun whenSlowIsAVerbOnlyTakeBackAnAutomaticEdit() {
        val edit = assertNotNull(revision("time seemed too slow down"))
        assertTrue(edit.restoresTyped)
        assertEquals("to", edit.revised)
        assertNull(revised("time seemed too slow for"))
        assertNull(revised("time seemed too slow to"))
    }

    @Test
    fun keepFroOnlyInThePhrase() {
        assertNull(atSpace("he walked to and fro"))
        assertNull(atSpace("he walked too and fro"))
        assertEquals("to", revised("he walked too and fro"))
        assertEquals("from", atSpace("a letter fro") ?: revised("a letter fro you"))
    }

    @Test
    fun onlyAnAutomaticCorrectionCanBeReversedAtALanguageChange() {
        fun after(next: String, written: String = "voice"): WordRevision? {
            type("voce")
            TouchTrace.wordEnded(written)
            next.forEach { TouchTrace.commit(it.toString()) }
            val content = composing("She said voice $next", next)
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content, null) }
        }
        val reversal = assertNotNull(after("esta"))
        assertEquals("voice", reversal.typed)
        assertEquals("voce", reversal.revised)
        assertTrue(reversal.restoresTyped)
        assertNull(after("control"))
        assertNull(after("esta", written = "vote"))
        assertNull(revision("She said voice esta"))
        assertEquals("I'm", revised("Das ist gut. im happy"))
        assertEquals("don't", revised("Je veux bien. dont worry"))
        assertNull(revised("Das ist gut. im Sommer"))
        assertNull(revised("Das ist gut. als Kind"))
    }

    private fun followingCorrection(
        original: String, next: String, before: String = "", endedAs: String? = null,
        behind: String = "", keyed: Boolean = true, pickedNext: Boolean = false,
    ): WordRevision? {
        val first = assertNotNull(atSpace(before + original))
        val written = endedAs ?: first
        TouchTrace.wordEnded(written)
        if (keyed) next.forEach { TouchTrace.commit(it.toString()) }
        val content = composing("$before$written $next", next, behind)
        return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content, next.takeIf { pickedNext }) }
    }

    @Test
    fun theNextWordDoesNotRewriteANameInAGreeting() {
        for (taps in listOf(true, false)) {
            assertNull(atSpace("Thanks timo", taps = taps))
            assertNull(revised("Thanks timo for", taps = taps))
            assertNull(atSpace("Happy birthday zaid", taps = taps))
            assertNull(revised("Happy birthday zaid and", taps = taps))
            assertEquals("this", atSpace("Hello, thia", taps = taps))
            assertNull(atSpace("My name is thia", taps = taps))
            assertEquals("time", atSpace("Thanks for the timo", taps = taps))
        }
        assertEquals("said", atSpace("Happy birthday zaid", 0 to 's'))
    }

    @Test
    fun `the next typed word can distinguish two corrections of the same typo`() {
        val edit = assertNotNull(followingCorrection("wnat", "are"))
        assertEquals("wnat", edit.correctedFrom)
        assertEquals("want", edit.typed)
        assertEquals("what", edit.revised)
        assertFalse(edit.restoresTyped)
        assertEquals("What", followingCorrection("Wnat", "do")?.revised)
        assertEquals("who", followingCorrection("hwo", "teaches")?.revised)
        assertEquals("every", followingCorrection("veery", "morning")?.revised)
    }

    @Test
    fun `the next word must rule out the earlier correction`() {
        assertNull(followingCorrection("wnat", "to"))
        assertNull(followingCorrection("hwo", "are"))
        assertNull(followingCorrection("hwo", "was"))
        assertNull(followingCorrection("ths", "beach", "we have played at "))
        assertNull(followingCorrection("veery", "good"))
        assertNull(followingCorrection("veery", "patient", "she's being "))
        assertNull(followingCorrection("forgivn", "me", "tom and mary have "))
        assertNull(followingCorrection("wre", "hesitant", "i thought you said you "))
        assertNull(followingCorrection("wnot", "allow", "they "))
    }

    @Test
    fun `a second choice needs the same taps and both words in place`() {
        assertNull(followingCorrection("wnat", "are", endedAs = "wait"))
        assertNull(followingCorrection("wnat", "are", behind = "as nearby"))
        assertNull(followingCorrection("wnat", "are", keyed = false))
        assertNull(followingCorrection("wnat", "are", pickedNext = true))
        assertNull(revised("want are"))
        assertNull(revised("how teaches"))
    }

    @Test
    fun `evry and veery can go either way`() {
        val edit = assertNotNull(followingCorrection("evry", "tired", "I am "))
        assertEquals("evry", edit.correctedFrom)
        assertEquals("every", edit.typed)
        assertEquals("very", edit.revised)
        assertEquals("very", followingCorrection("evry", "much", "thank you ")?.revised)
        assertEquals("very", followingCorrection("evry", "well", "he did ")?.revised)
        assertEquals("very", followingCorrection("evry", "good", "they are ")?.revised)
        assertEquals("very", followingCorrection("evry", "quickly", "she ran ")?.revised)
        assertEquals("Every", followingCorrection("Veery", "man")?.revised)
        assertEquals("every", followingCorrection("veery", "dog")?.revised)
    }

    @Test
    fun `keep every good deed and words the user chose`() {
        assertNull(followingCorrection("evry", "good"))
        assertNull(followingCorrection("evry", "light", "he turned on "))
        assertNull(followingCorrection("evry", "early", "they harvest "))
        assertNull(followingCorrection("evry", "reason", "she has "))
        assertNull(followingCorrection("veery", "first", "the "))
        assertNull(followingCorrection("evry", "tired", "I am ", pickedNext = true))
        assertNull(revised("I am every tired"))
        assertNull(revised("very dog"))
    }

    @Test
    fun `a strong next word can overturn the tap reading that actually won`() {
        fun after(next: String): WordRevision? {
            type("tight", 0 to 'r')
            TouchTrace.wordEnded("right")
            next.forEach { TouchTrace.commit(it.toString()) }
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, composing("any right $next", next), null) }
        }
        assertNull(revised("any tight corner", 0 to 'r'))
        missedBy = 0.49f
        assertEquals("right", atSpace("any tight", 0 to 'r'))
        val back = after("corner")
        assertEquals("tight", back?.revised)
        assertTrue(back!!.restoresTyped)
        assertNull(after("answer"))
        assertNull(revision("any right corner"))
        // Only restore when Space actually changed the previous word.
        missedBy = NEARLY
        assertEquals("but", atSpace("it is nut", 0 to 'b'))
        type("nut", 0 to 'b')
        TouchTrace.wordEnded("but")
        "butter".forEach { TouchTrace.commit(it.toString()) }
        val restored = runBlocking {
            provider.revisionBefore(Subtype.DEFAULT, composing("it is but butter", "butter"), null)
        }
        assertEquals("nut", restored?.revised)
        assertTrue(restored!!.restoresTyped)
    }

    @Test
    fun incognitoIgnoresLearnedPairsWhenCheckingForRealWordMistakes() {
        fun correction(private: Boolean): String? {
            type("hob", 0 to 'j')
            return runBlocking {
                provider.suggest(Subtype.DEFAULT, composing("It is a good hob", "hob"), 8, true, private)
            }.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        }
        assertEquals("job", correction(false))
        repeat(3) { host.learned.notePair("gas", "hob", "en") }
        assertNull(correction(false))
        assertEquals("job", correction(true))
        assertNull(correction(false))
    }

    @Test
    fun familiarNamesStayAvailableAsYouTypeOnlyWhenLearningIsAllowed() {
        fun choices(letters: String, before: String = "Call ", private: Boolean = false): List<SuggestionCandidate> {
            type(letters)
            return runBlocking {
                provider.suggest(Subtype.DEFAULT, composing(before + letters, letters), 8, true, private)
            }
        }
        val target = "Caspiana"
        fun absent(letters: String, before: String = "Call ", private: Boolean = false) =
            assertTrue(choices(letters, before, private).none { it.text.toString().equals(target, true) })
        val ordinary = choices("c")
        host.learned.notePair("call", target, "en")
        absent("")
        absent("ca")
        host.learned.notePair("call", target, "en")
        host.learned.notePair("call", target.lowercase(), "en")
        for (letters in listOf("", "c", "ca", "cas")) {
            val offered = choices(letters)
            val name = offered.single { it.text.toString().equals(target, true) }
            assertTrue(name in offered.take(3), letters)
            assertTrue(name.isLearned)
            assertEquals(target, name.text)
            assertFalse(name.isEligibleForAutoCommit)
            absent(letters, private = true)
            absent(letters, "Call\n  ")
            absent(letters, "Run `call ")
        }
        assertEquals(ordinary.take(2).map { it.text }, choices("c").take(2).map { it.text })
        assertEquals(target, choices("ca").first().text)
        host.addressField = true
        absent("")
        absent("ca")
        host.addressField = false
        runBlocking { prefs.suggestion.nextWordPrediction.set(false) }
        absent("")
        absent("c")
        absent("ca")
        runBlocking {
            prefs.suggestion.nextWordPrediction.set(true)
            prefs.suggestion.learnTypedWords.set(false)
        }
        absent("")
        absent("ca")
        runBlocking { prefs.suggestion.learnTypedWords.set(true) }
        assertEquals(target, choices("ca").first().text)
        repeat(2) { provider.stripChoices.picked("ca", "call") }
        val both = choices("ca")
        assertEquals("call", both.first().text)
        assertTrue(both.take(3).any { it.text == target && it.isLearned })
        assertTrue(both.none { it.isEligibleForAutoCommit })
        absent("ca", private = true)
        repeat(2) { provider.stripChoices.picked("ca", target) }
        val same = choices("ca")
        assertEquals(target, same.first().text)
        assertEquals(1, same.count { it.text.toString().equals(target, true) })
        assertTrue(same.none { it.isEligibleForAutoCommit })
        provider.stripChoices.forget("ca")
        host.learned.clear()
        absent("")
        absent("ca")
    }

    @Test
    fun `explicit choices and learned pairs rank alternatives only when learning is on`() {
        fun offered(text: String, private: Boolean = false): List<String> {
            val word = text.substringAfterLast(' ')
            return runBlocking {
                provider.suggest(Subtype.DEFAULT, composing(text, word), 8, true, private)
            }.map { it.text.toString() }
        }
        val original = offered("bri")
        val selected = original.last()
        assertTrue(original.size > 3)
        provider.stripChoices.picked("bri", selected)
        assertEquals(original, offered("bri"))
        provider.stripChoices.picked("bri", selected)
        assertEquals(selected, offered("bri").first())
        assertEquals(original, offered("bri", true))
        provider.stripChoices.clear()
        assertEquals(original, offered("bri"))
        val plain = offered("the bri")
        val familiar = plain.last()
        repeat(3) { host.learned.notePair("the", familiar, "en") }
        assertEquals(familiar, offered("the bri").first())
        assertEquals(plain, offered("the bri", true))
        runBlocking { prefs.suggestion.learnTypedWords.set(false) }
        assertEquals(plain, offered("the bri"))
    }

    @Test
    fun `ranking keeps the typed word and the automatic choice in place`() {
        val words = listOf("go", "good", "goods", "goose", "gold").map {
            WordSuggestionCandidate(it, isEligibleForAutoCommit = it == "good")
        }
        val ranked = rankAlternatives(words, "go", null, { 0 }, { if (it == "gold") 500L else 1L })
        assertEquals(listOf("go", "good", "gold", "goods", "goose"), ranked.map { it.text })
        assertSame(words[1], ranked.single { it.isEligibleForAutoCommit })
        assertEquals(words, rankAlternatives(words, "go", null, { 0 }, { 5L }))
    }

    @Test
    fun straySpaceNeedsTwoFreshFragmentsAndOneCommonWord() {
        assertEquals("Because", revised("Bec ause"))
        assertEquals("tomorrow", revised("see you tom orrow"))
        assertTrue(revision("remem ber")?.joinsNext == true)
        for (text in listOf("every day", "some thing", "a part", "ice cream", "see Tom orrow",
            "bec  ause", "run src/bec ause", "run `bec ause", "bec Ause", "TOM orrow")) {
            assertTrue(revision(text)?.joinsNext != true, text)
        }
        assertTrue(revision("bec ause", nextWritten = "cause")?.joinsNext != true)
    }

    @Test
    fun reviseTheFirstPartOnlyWhenTheRestConfirmsIt() {
        fun first(before: String, next: String, behind: String = "", picked: String? = null): WordRevision? {
            type(next)
            val content = composing(before + next, next, behind)
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content, nextWritten = picked) }
        }
        val rom = assertNotNull(first("A rmo-", "com"))
        assertEquals("rmo" to "rom", rom.typed to rom.revised)
        assertEquals(2, rom.start)
        assertEquals("-", rom.between)
        assertEquals("com", rom.next)
        assertEquals("Rom", first("Rmo-", "com")?.revised)
        assertNull(first("A rom-", "com"))
        assertNull(first("A no-", "profit"))
        assertNull(first("A rmo-", "com", behind = "pany"))
        assertNull(first("A rmo-", "com", picked = "company"))
        assertNull(first("A rmo-", "cOm"))
        assertNull(first("A Rmo-", "com"))
        assertNull(first("A twi-", "night"))
        assertNull(first("A nat-", "man"))
        assertNull(first("A hae-", "chul"))
        for (token in listOf("@", "--", "src/", "#", "`")) assertNull(first("Use ${token}rmo-", "com"))
        val strength = prefs.correction.autoCorrectStrength.get()
        try {
            runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
            assertNull(first("A rmo-", "com"))
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(strength) }
        }
    }

    @Test
    fun aHyphenCanDeferOrReconsiderTheCorrectionOfTheFirstPart() {
        fun next(before: String, word: String): WordRevision? {
            type(word)
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, composing(before + word, word)) }
        }
        assertEquals("no", atSpace("This is nno", mark = '-'))
        val revised = assertNotNull(next("This is no-", "profit"))
        assertEquals("no" to "non", revised.typed to revised.revised)
        assertEquals("nno", revised.correctedFrom)
        assertNull(atSpace("Tom was reading a bric", mark = '-'))
        assertEquals("brick", next("Tom was reading a bric-", "thick")?.revised)
        assertNull(next("Tom was reading a bric-", "a"))
    }

    @Test
    fun keepTheSpellingAndCaseOfHyphenatedNames() {
        for (name in listOf("Min-gyu", "Jin-im", "Seo-jun", "Seo-Jun", "Tomo-san", "Jun-taek")) {
            assertNull(atSpace("I met $name"), name)
        }
        assertNull(atSpace("I met Seo", mark = '-'))
        assertNull(atSpace("I met hsi", mark = '-'))
        type("speed")
        val text = composing("I met hsi-speed", "speed")
        assertEquals("his", runBlocking { provider.revisionBefore(Subtype.DEFAULT, text) }?.revised)
        assertEquals("his", atSpace("I saw hsi"))
        assertEquals("guy", atSpace("I met a gyu"))
        assertEquals("work", atSpace("We met pre-wrok"))
        assertTrue(strip("I met Min-gyu").any { it.text == "guy" })
    }

    @Test
    fun theRestOfANameCanShowThatTheFirstChangeWasWrong() {
        assertEquals("take", atSpace("I met taek", mark = '-'))
        assertNull(atSpace("I met take-jun"))
        val content = composing("I met take-jun", "jun")
        val revision = assertNotNull(runBlocking { provider.revisionBefore(Subtype.DEFAULT, content) })
        assertEquals("take" to "taek", revision.typed to revision.revised)
        assertTrue(revision.restoresTyped)
        assertNull(runBlocking { provider.revisionBefore(Subtype.DEFAULT, content, nextWritten = "June") })
    }

    @Test
    fun aCompoundCanResolveASlipInItsLastPart() {
        for ((text, ending) in mapOf(
            "A long-trem" to "term", "A short-trm" to "term", "A third-pary" to "party",
            "The day-to-dya" to "day", "This is brand-bew" to "new",
        )) {
            assertEquals(ending, atSpace(text), text)
            assertEquals(ending, atSpace(text, mark = '.'), text)
            assertNull(atSpace(text, mark = '-'), text)
        }
        assertNull(atSpace("A long-trem", behind = "ble"))
        assertNull(atSpace("A long-trem", mark = '\''))
        assertNull(atSpace("This is long-Trem"))
        for (word in listOf("one-armer", "two-legger", "look-alikes", "no-brainers", "uh-buh", "tae-wung")) {
            assertNull(atSpace("This is $word"), word)
        }
        for (prefix in listOf("--", "@", "a/", "#", "`")) {
            assertNull(atSpace("Use ${prefix}long-trem"), prefix)
        }
    }

    @Test
    fun aPersonalCompoundStaysIntactUntilItsOwnerChoosesTheFixAgain() {
        val undone = UndoneCorrections()
        val words = ShippedHost(prefs)
        val on = LatinLanguageProvider(object : LatinLanguageProvider.Host by words {
            override suspend fun pickedAfterUndo(lang: String, typed: String) = undone.pickedAfterUndo(lang, typed)
        })
        fun change(compound: String, private: Boolean = false): String? {
            val ending = compound.substringAfterLast('-')
            type(ending)
            return runBlocking {
                on.suggest(Subtype.DEFAULT, composing("A $compound", ending), 8, true, private)
                    .firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
            }
        }
        for ((typed, corrected) in listOf("long-trem" to "long-term", "well-knwon" to "well-known")) {
            val ending = corrected.substringAfterLast('-')
            assertEquals(ending, change(typed), typed)
            words.learned.noteWord(typed, typed, "en", 3)
            assertNull(change(typed), typed)
            assertEquals(ending, change(typed, private = true), typed)
            undone.note("en", typed, corrected, learningAllowed = true)
            undone.forget("en", typed, corrected)
            assertEquals(ending, change(typed), typed)
            assertEquals(listOf(corrected), runBlocking { on.spellingFixesFor(typed, Subtype.DEFAULT, emptyList(), 1) })
            assertEquals(emptyList(), runBlocking { on.spellingFixesFor(typed, Subtype.DEFAULT, emptyList(), 0) })
            undone.note("en", typed, corrected, learningAllowed = true)
            assertNull(change(typed), typed)
        }
    }

    @Test
    fun aCompoundNeedsTypedLettersAndPermissionToChangeThem() {
        val text = "A long-trem"
        val auto = prefs.suggestion.autoCorrect.get()
        val strength = prefs.correction.autoCorrectStrength.get()
        fun checkOffer(suggestions: List<SuggestionCandidate>) {
            assertTrue(suggestions.take(3).any { it.text == "term" })
            assertTrue(suggestions.none { it.isEligibleForAutoCommit })
        }
        try {
            TouchTrace.forget()
            checkOffer(runBlocking { provider.suggest(Subtype.DEFAULT, composing(text, "trem"), 8, true, true) })
            runBlocking { prefs.suggestion.autoCorrect.set(false) }
            checkOffer(strip(text))
            runBlocking {
                prefs.suggestion.autoCorrect.set(true)
                prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS)
            }
            checkOffer(strip(text))
        } finally {
            runBlocking {
                prefs.suggestion.autoCorrect.set(auto)
                prefs.correction.autoCorrectStrength.set(strength)
            }
        }
    }

    @Test
    fun suggestOnlyAlsoAppliesToTheBundledCorrections() {
        for ((typed, fixed) in mapOf("Becuase" to "Because", "recieve" to "receive", "definately" to "definitely")) {
            fun offers(private: Boolean) = runBlocking {
                type(typed)
                provider.suggest(Subtype.DEFAULT, composing(typed, typed), 8, true, private)
            }
            val choices = provider.stripChoices
            repeat(3) { choices.picked(typed, fixed) }
            choices.setSuggestionOnly(typed, fixed, true)
            val shown = offers(false)
            assertTrue(shown.take(3).any { it.text == fixed }, typed)
            assertTrue(shown.none { it.isEligibleForAutoCommit }, typed)
            assertTrue(offers(true).any { it.text == fixed && it.isEligibleForAutoCommit }, typed)
            choices.setSuggestionOnly(typed, fixed, false)
            choices.picked(typed, fixed)
            assertTrue(offers(false).any { it.text == fixed && it.isEligibleForAutoCommit }, typed)
        }
    }

    @Test
    fun aSimilarSoundCanAddATapChoiceWithoutTakingOverSpace() {
        for ((text, expected) in listOf(
            "We plowed the feald" to "field", "I was stunned by the spead" to "speed",
            "He turned out to be a theaf" to "thief", "I pheel" to "feel",
            "Think morallie" to "morally", "Many berrys" to "berries",
        )) {
            val shown = strip(text)
            assertTrue(shown.take(3).any { it.text == expected && !it.isEligibleForAutoCommit }, text)
            assertEquals(1, shown.count { it.text == expected }, text)
        }
    }

    @Test
    fun aRepeatedWordCanBeTappedWithoutMovingTheFirstTwoChoices() {
        fun options(text: String, private: Boolean) = runBlocking {
            val word = text.substringAfterLast(' ')
            type(word)
            provider.suggest(Subtype.DEFAULT, composing(text, word), 8, true, private)
        }
        for ((text, expected) in listOf(
            "I watched the plane land and made my plan" to "plane",
            "The conservatory has a cons" to "conservatory",
            "When cats slowly blink at you, it means they trust you. Slowly blnk" to "blink",
        )) {
            val ordinary = options(text, false)
            val private = options(text, true)
            assertTrue(ordinary.take(3).any { it.text == expected && !it.isEligibleForAutoCommit }, text)
            assertTrue(private.take(3).none { it.text == expected }, text)
            assertEquals(private.take(2).map { it.text }, ordinary.take(2).map { it.text }, text)
            assertEquals(private.filter { it.isEligibleForAutoCommit }.map { it.text },
                ordinary.filter { it.isEligibleForAutoCommit }.map { it.text }, text)
            assertEquals(1, ordinary.count { it.text == expected }, text)
        }
        // The public pair table alone now offers "plane" after "a plan". Earlier mentions
        // must have no effect on these suggestions in private mode.
        assertEquals(
            options("I watched the boats land and made a plan", true).map { it.text },
            options("I watched the plane land and made a plan", true).map { it.text },
        )
        assertTrue(options("That bag is mine. Meet me in ten minu", false).take(3).any { it.text == "minutes" })
        assertTrue(options("Your father went through all th", false).take(3).any { it.text == "that" })
    }

    @Test
    fun aLaterWordCannotOverrideSuggestOnly() {
        for ((typed, fixed, text) in listOf(
            Triple("there", "their", "I like there dog"),
            Triple("their", "there", "I think their are"),
            Triple("to", "too", "I am to tired"),
            Triple("too", "to", "he walked too and fro"),
        )) {
            val choices = provider.stripChoices
            repeat(3) { choices.picked(typed, fixed) }
            assertEquals(fixed, revised(text), text)
            choices.setSuggestionOnly(typed, fixed, true)
            assertNull(revised(text), text)
            if (typed == "their") assertEquals("they're", revised("I think their too small"))
            choices.setSuggestionOnly(typed, fixed, false)
            assertEquals(fixed, revised(text), text)
        }
    }

    @Test
    fun anUndoneSavedCorrectionStaysWithinReachEvenIfTheUsualSuggestionsMissIt() {
        val undone = UndoneCorrections()
        val on = LatinLanguageProvider(object : LatinLanguageProvider.Host by ShippedHost(prefs) {
            override suspend fun tookBack(lang: String, typed: String) = undone.tookBack(lang, typed, withStored = true)
        })
        fun offers(private: Boolean) = runBlocking {
            on.suggest(Subtype.DEFAULT, composing("calndrr", "calndrr"), 8, true, private)
        }
        val baseline = offers(true).map { it.text }
        repeat(3) { on.stripChoices.picked("calndrr", "calendars") }
        on.stripChoices.setSuggestionOnly("calndrr", "calendars", true)
        undone.note("en", "calndrr", "calendars", learningAllowed = true)
        val shown = offers(false)
        assertTrue(shown.take(3).any { it.text == "calendars" })
        assertTrue(shown.none { it.isEligibleForAutoCommit })
        assertEquals(baseline, offers(true).map { it.text })
    }

    @Test
    fun confirmedSpellingAddsATapOnlyChoiceOutsideTheUsualMatches() {
        fun offers(private: Boolean) = runBlocking {
            provider.suggest(Subtype.DEFAULT, composing("calndrr", "calndrr"), 8, true, private)
        }
        val original = offers(false)
        val target = "calendars"
        val privateBefore = offers(true).map { it.text }
        repeat(2) { provider.stripChoices.picked("calndrr", target) }
        val after = offers(false)
        assertTrue(after.take(3).any { it.text == target && !it.isEligibleForAutoCommit })
        assertEquals(original.filter { it.isEligibleForAutoCommit }.map { it.text },
            after.filter { it.isEligibleForAutoCommit }.map { it.text })
        assertEquals(privateBefore, offers(true).map { it.text })
        provider.stripChoices.forget("calndrr")
        assertEquals(original.map { it.text }, offers(false).map { it.text })
    }

    @Test
    fun widerSpellingSearchOnlyOffersAlternatives() {
        for ((typed, wanted) in mapOf("accommadashun" to "accommodation", "dissapiontmeant" to "disappointment")) {
            val offers = strip(typed)
            assertTrue(offers.take(3).any { it.text == wanted }, offers.toString())
            assertTrue(offers.none { it.isEligibleForAutoCommit })
        }
    }

    @Test
    fun typedLettersFindLikelyCompletionsEvenAfterCommonWords() {
        for ((text, target) in listOf(
            "I am pla" to "planning", "Sweden is in nor" to "northern", "Do not ca" to "call",
            "De" to "Dear", "Th" to "This", "The" to "There", "Whe" to "When",
        )) {
            val choices = strip(text)
            assertTrue(choices.take(3).any { it.text == target && !it.isEligibleForAutoCommit }, "$text $choices")
        }
        assertEquals("planning", strip("I am pla").first().text)
        assertNull(atSpace("I am pla"))
        assertNull(atSpace("Sweden is in nor"))
    }

    @Test
    fun alternativesAfterTwoWordsStayAvailableForATap() {
        for ((text, expected) in listOf(
            "Can I a" to "ask", "at the o" to "office", "we can s" to "start", "Thanks for re" to "reminding",
        )) {
            val choices = strip(text)
            assertTrue(choices.take(3).any { it.text == expected && !it.isEligibleForAutoCommit }, "$text $choices")
            assertNull(atSpace(text), text)
        }
    }

    @Test
    fun aSingleContinuationLeavesRoomForCommonWords() {
        val choices = strip("hurry ")
        assertEquals("up", choices.first().text)
        assertTrue(choices.size >= 3)
        assertEquals(choices.size, choices.map { it.text.toString().lowercase() }.distinct().size)
        assertTrue(choices.none { it.isEligibleForAutoCommit })
    }

    @Test
    fun aNewLineDropsBothWordsOfContext() {
        fun choices(text: String) = strip(text).map { it.text }
        assertEquals(choices("pla"), choices("I am\n  pla"))
        assertEquals(choices("am pla"), choices("I\r\nam pla"))
        assertEquals(choices("the "), choices("in\nthe "))
        assertTrue(choices("thank\r\n\t ").isEmpty())
    }

    @Test
    fun contextualCompletionsKeepSavedCaseOutsidePrivateTyping() {
        val own = ShippedHost(prefs)
        own.learned.promote("IPhone", -1L, "en-US")
        val on = LatinLanguageProvider(own)
        fun offer(private: Boolean) = runBlocking {
            on.suggest(Subtype.DEFAULT, composing("I use iph", "iph"), 8, true, private)
                .single { it.text.toString().equals("iphone", ignoreCase = true) }
        }
        assertEquals("IPhone", offer(false).text)
        assertFalse(offer(false).isEligibleForAutoCommit)
        assertEquals("iPhone", offer(true).text)
    }

    @Test
    fun longerHistoryHelpsPredictWithoutCrossingLineBreaks() {
        val offers = strip("my dream is to ")
        assertEquals("study", offers.first().text)
        assertFalse(offers.first().isEligibleForAutoCommit)
        assertEquals(strip("is to ").map { it.text }, strip("my dream\nis to ").map { it.text })
        assertTrue(strip("my dream is to st").take(3).any { it.text == "study" })
    }

    @Test
    fun outAndOurWaitForTheObjectOrAction() {
        for ((text, expected) in listOf(
            "Out numbers are" to "Our", "Out team is" to "Our", "He was out best player" to "our",
            "This is out first visit" to "our", "Without out consent" to "our", "One of out friends" to "our",
            "At out house" to "our", "We love out country" to "our", "Join out team" to "our",
            "Find our what" to "out", "We found our that" to "out", "Figure our how" to "out",
            "Check our the" to "out", "Watch our for" to "out", "We got our of" to "out",
            "Come our and play" to "out", "We should hang our with" to "out", "Our of" to "Out",
        )) assertEquals(expected, revised(text), text)
        for (text in listOf(
            "Out there are", "Out here we", "The store is out of", "It's out front", "I was out late",
            "It worked out best", "He was out first", "We went out for", "I ran out of", "I go out with",
            "I went out back", "With out parents", "Leave out names", "I laid out my", "They are out cold",
            "Tell our friends", "We found our way", "Find our house", "Check our work", "She took our son",
            "We need our own", "What about our last", "Fill our bags", "When we work out our", "Our team is",
        )) assertNull(revised(text), text)
    }

    @Test
    fun thenAndThemDependOnWhoActs() {
        for ((text, expected) in listOf(
            "We told then to" to "them", "I asked then to" to "them", "Let then know" to "them",
            "He put then in" to "them", "Could you give then the" to "them", "I left then alone" to "them",
            "Can you take then home" to "them", "Tell then what" to "them", "I want then to" to "them",
            "We could them go" to "then", "Back them we had" to "then", "Until them I had" to "then",
            "I did it and them I left" to "then", "Read it and them write it" to "then",
            "Since them we have" to "then", "Them I went" to "Then", "And them I saw" to "then",
        )) assertEquals(expected, revised(text), text)
        for (text in listOf(
            "I was told then to", "She was asked then to", "I knew then that", "I saw then that",
            "I was alone then and", "Since then she has", "We met them in", "Back them up", "And them too",
            "I told them to", "Let them talk", "Give them the", "It was us and them we saw", "I watched them go",
            "You and them do it", "He kept it and them apart", "I liked it and them too", "I need then to",
            "Then we went", "Until then I had", "I love them and", "Between me and them I could",
        )) assertNull(revised(text), text)
    }

    @Test
    fun goodAndFoodNeedMoreThanACommonPair() {
        for ((text, expected) in listOf(
            "Have a food day" to "good", "Hope you had a food weekend" to "good", "I had a food time" to "good",
            "He did a food job" to "good", "Take food care of" to "good", "Sure was food talking to" to "good",
            "It was food seeing you" to "good", "She is food at" to "good", "I feel food about" to "good",
            "I got good poisoning" to "food", "We need good and water" to "food", "A fast good restaurant" to "food",
        )) assertEquals(expected, revised(text), text)
        for (text in listOf(
            "I had a food allergy", "We need good food", "A good restaurant", "The food is good", "A food truck",
            "We need food and", "Food for thought", "A good day", "We had a food fight", "It was a food drive",
            "We had a food trip", "Good and bad", "Good and ready", "It was a good friend", "We have food at",
            "It was food at", "That looks good in", "Is the food good", "Good care of",
        )) assertNull(revised(text), text)
    }

    @Test
    fun thesePhrasesStillRespectTheFieldAndTheWritersSpelling() {
        val host = ShippedHost(prefs)
        val on = LatinLanguageProvider(host)
        for ((text, word) in listOf(
            "Find our what" to "our", "Let then know" to "then", "Have a food day" to "food",
        )) {
            assertNotNull(revised(text, on = on), text)
            host.addressField = true
            assertNull(revised(text, on = on), text)
            host.addressField = false
            val was = prefs.correction.autoCorrectStrength.get()
            try {
                runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
                assertNull(revised(text, on = on), text)
            } finally {
                runBlocking { prefs.correction.autoCorrectStrength.set(was) }
            }
            host.learned.promote(word, -1L, "en-US")
            runBlocking { on.onPersonalVocabularyChanged() }
            assertNull(revised(text, on = on), text)
        }
        for (text in listOf(
            "Find @our what", "Find our  what", "We need out/our what", "Out Team is", "Let Then know",
            "I was Food talking to", "Tell #then to", "Have a food Day", "We told then\nto", "Have a food\nday",
        )) assertNull(revised(text), text)
    }

    @Test
    fun ifAndOfWaitForAClauseOrAnObject() {
        for ((text, want) in listOf(
            "Of you're" to "If", "Of I'm" to "If", "If course it's" to "Of", "If course I'll" to "Of",
            "Of you don't" to "If", "Of he doesn't" to "If", "Of you can't" to "If",
            "Of I were" to "If", "Of it rains" to "If", "Of you want" to "If", "Of she says" to "If",
            "Tell me of you need" to "if", "Let me know of it works" to "if", "I wonder of she likes" to "if",
            "Call me of possible" to "if", "Even of I had" to "if", "Would you mind of I opened" to "if",
            "If course I" to "Of", "If course not" to "Of", "One if the most" to "of", "Most if them" to "of",
            "The end if the" to "of", "This is one if the best" to "of", "It is none if our" to "of",
            "The price if the" to "of", "It's part if the" to "of", "I could of known" to "have",
        )) assertEquals(want, revised(text), text)
        val edit = assertNotNull(revision("Call me of you need"))
        assertEquals("of", edit.typed)
        assertEquals(" you ", edit.between)
        assertEquals("need", edit.next)
        assertEquals("Call me ".length, edit.start)
    }

    @Test
    fun leaveIfAndOfWhenTheSentenceIsStillOpen() {
        for (text in listOf(
            "I will buy one if the", "I'll pay the price if the", "I will take none if our", "I want none if the",
            "The answer is one if the first", "If course fees", "If course selection", "If course",
            "I would be proud if you", "Both if you", "Two if you", "Some if you", "One if you",
            "Some of you need", "All I ask of you is", "The value of i is", "What I know of that has",
            "What of it", "Of you", "Of you two", "A number of possible", "We would of course",
            "See @of you need", "Use src/of you need", "Try `of you need", "Tell me Of you need",
            "Tell me of You need", "Call me of  you need", "Call me of you  need", "Call me of you\nneed",
        )) assertNull(revised(text), text)
    }

    @Test
    fun onlyRestoreIfWhenItWasTheOriginalWord() {
        val edit = assertNotNull(revision("Bring a glass of water is"))
        assertEquals("if", edit.revised)
        assertEquals("if", edit.correctedFrom)
        assertTrue(edit.restoresTyped)
        assertNull(revised("A glass of water is"))
    }

    @Test
    fun ifAndOfRespectTheFieldStrengthAndSavedWords() {
        val host = ShippedHost(prefs)
        val on = LatinLanguageProvider(host)
        for ((text, word) in listOf("Call me of you need" to "of", "Most if them" to "if")) {
            assertNotNull(revised(text, on = on), text)
            host.addressField = true
            assertNull(revised(text, on = on), text)
            host.addressField = false
            val was = prefs.correction.autoCorrectStrength.get()
            try {
                runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
                assertNull(revised(text, on = on), text)
            } finally {
                runBlocking { prefs.correction.autoCorrectStrength.set(was) }
            }
            host.learned.promote(word, -1L, "en-US")
            runBlocking { on.onPersonalVocabularyChanged() }
            assertNull(revised(text, on = on), text)
        }
    }

    @Test
    fun inAndOnWaitForTheWordsThatDecideThePhrase() {
        for ((text, want) in listOf(
            "I plan in going" to "on", "I did it in purpose" to "on", "What in earth" to "on",
            "She depends in you" to "on", "I am in the verge" to "on", "In account of" to "On",
            "It gets in my nerves" to "on", "She went in a diet" to "on",
            "Please keep on mind" to "in", "Thanks on advance" to "in", "I fell on love" to "in",
            "We're interested on learning" to "in", "We stood on front of" to "in", "On case of" to "In",
            "She is on charge of" to "in", "I left on a hurry" to "in", "I left on order to" to "in",
            "I think on terms of" to "in", "Three days on a row" to "in", "He was on favour of" to "in",
        )) assertEquals(want, revised(text), text)
        val edit = assertNotNull(revision("We stood on front of"))
        assertEquals("on", edit.typed)
        assertEquals(" front ", edit.between)
        assertEquals("of", edit.next)
        assertEquals("We stood ".length, edit.start)
    }

    @Test
    fun leaveInAndOnWhereEitherWorks() {
        for (text in listOf(
            "We stood on front", "It's in the", "I am in time", "I am on time", "I'm in my way", "I'm on my way",
            "Take pride in your work", "They were united in purpose", "It depends in part", "I plan in advance",
            "Please put our plan in writing", "We have it on order to", "We agreed on terms of",
            "Click on a row", "I spoke on behalf of", "The book is on love with", "Printed on front of",
            "The course on addition to", "They work on control of", "She went on exchange for",
            "See @on front of", "Use src/on front of", "Use `on front of", "We stood On front of",
            "We stood on Front of", "We stood on front Of", "We stood on  front of", "We stood on front  of",
        )) assertNull(revised(text), text)
    }

    @Test
    fun aSavedPrepositionAndAnAddressFieldBothKeepTheTypedWord() {
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        for ((text, word) in listOf("I plan in going" to "in", "We stood on front of" to "on")) {
            assertNotNull(revised(text, on = on), text)
            own.addressField = true
            assertNull(revised(text, on = on), text)
            own.addressField = false
            own.learned.promote(word, -1L, "en-US")
            runBlocking { on.onPersonalVocabularyChanged() }
            assertNull(revised(text, on = on), text)
        }
    }

    @Test
    fun theirThereAndTheyAreWaitForClearContext() {
        assertEquals("They're", revised("Their going to"))
        assertEquals("they're", revised("I think there going to"))
        assertEquals("their", revised("I like there dog"))
        assertEquals("Their", revised("There house is"))
        assertEquals("there", revised("I think their are"))
        for (text in listOf("Their going away", "we got there early", "they were there", "their parents are",
            "their house is", "is there any", "I remember their going to", "see src/there house is")) {
            assertNull(revised(text), text)
        }
        assertTrue(UndoneCorrections.turnsOnSentence("en", "Their", "They're"))
    }

    @Test
    fun waitForPunctuationBeforeRevisingAnUnfinishedDescription() {
        for (text in listOf(
            "Their ready", "I think their busy", "It seems like their hungry", "They told me their sick",
            "I know there exhausted", "Their very tired",
        )) {
            val edit = assertNotNull(revision(text), text)
            assertTrue(edit.revised.equals("they're", ignoreCase = true), text)
            assertTrue(edit.allowsEnding('.'), text)
            assertFalse(edit.allowsEnding(','), text)
            assertFalse(edit.allowsEnding(null), text)
        }
        for (text in listOf(
            "It is their right", "I remember their thinking", "I know their planning",
            "I stayed there late", "I know their home", "Their happy ending", "Their very best",
            "See @their busy", "Copy `their happy",
        )) assertNull(revision(text), text)
    }

    @Test
    fun distinguishActionsFromPossessivesInLongerClauses() {
        for (text in listOf(
            "I think their coming home", "I hope there going back", "I believe their feeling better",
            "I know their in trouble", "Do you know what their doing", "I wonder how there feeling",
            "I wonder where their going", "He thinks their reading the", "I know there asked to",
        )) assertEquals("they're", revised(text), text)
        for (text in listOf(
            "I remember their coming home", "Do you mind their coming", "I object to their taking it",
            "Their going away", "Their coming out", "Their coming of", "Their taking of",
            "I like their running shoes", "I know their running back", "Their reading habits",
            "I like their working hours", "Their busy schedule", "I like their new home",
        )) assertNull(revised(text), text)
    }

    @Test
    fun distinguishPeoplePlacesAndPossessions() {
        for ((text, word) in listOf(
            "Their not" to "They're", "I think their too small" to "they're",
            "She said that there planning to" to "they're", "I know there waiting for" to "they're",
            "Their both ready" to "They're", "I think their in a" to "they're",
            "Their might be" to "There", "They're will be" to "There", "Their has been" to "There",
            "Is they're anything" to "there", "Are their any" to "there",
            "We went their with" to "there", "We went their last night" to "there",
            "They're car is" to "Their", "There voices are" to "Their",
            "We lost there keys" to "their", "I went to they're house" to "their",
        )) {
            assertEquals(word, revised(text), text)
        }
        for (text in listOf(
            "Their will", "Their will to", "Their will and", "against their will", "their very first",
            "their very old", "their happy ending", "their busy lives", "That is their late",
            "what they're used to", "they're friends now", "I know they're working", "looks like they're friends",
            "there it was", "there in the", "there on the", "I went by there last", "we got there in a",
            "I remember their working on", "see src/there voices are", "use `their planning to",
        )) {
            assertNull(revised(text), text)
        }
    }

    @Test
    fun aThirdWordStillRespectsTheFieldAndTheUsersSpelling() {
        val own = ShippedHost(prefs)
        val on = LatinLanguageProvider(own)
        val text = "I know their planning to"
        assertEquals("they're", revised(text, on = on))
        own.addressField = true
        assertNull(revised(text, on = on))
        own.addressField = false
        val was = prefs.correction.autoCorrectStrength.get()
        try {
            runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
            assertNull(revised(text, on = on))
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(was) }
        }
        own.learned.promote("their", -1L, "en-US")
        runBlocking { on.onPersonalVocabularyChanged() }
        assertNull(revised(text, on = on))
    }

    @Test
    fun privateSuggestionsExcludeLearnedAndPromotedWordsEvenWithAWarmCache() {
        val target = "zorbaxxon"
        val entry = host.learned.noteWord(target, target, "en", 2)
        fun shows(private: Boolean) = runBlocking {
            provider.suggest(Subtype.DEFAULT, composing("zorbax", "zorbax"), 8, true, private)
                .any { it.text.toString() == target }
        }
        assertTrue(shows(false))
        assertFalse(shows(true))
        host.learned.promote(target, entry.id, "en")
        runBlocking { provider.onPersonalVocabularyChanged() }
        assertTrue(shows(false))
        assertFalse(shows(true))
        assertTrue(shows(false))
        assertEquals(listOf("keyboard"), runBlocking {
            provider.publicGlideWords(Subtype.DEFAULT, listOf(target, "KeYBoArD", "keyboard"))
        })
    }

    @Test
    fun personalCorrectionsRequireThreeChoicesAndRespectFieldProtections() {
        fun auto(typed: String, private: Boolean = false, behind: String = ""): String? {
            val word = typed.takeLastWhile { it.isLetter() }
            type(word)
            return runBlocking {
                provider.suggest(Subtype.DEFAULT, composing(typed, word, behind), 8, true, private)
            }.singleOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        }
        repeat(2) { provider.stripChoices.picked("florbid", "florida") }
        assertNull(auto("Florbid"))
        provider.stripChoices.picked("florbid", "florida")
        assertEquals("Florida", auto("Florbid"))
        assertNull(auto("Florbid", private = true))
        assertNull(auto("Florbid", behind = "x"))
        assertNull(auto("visit https://example.org/florbid"))
        assertNull(auto("code `florbid"))
        provider.stripChoices.setSuggestionOnly("florbid", "Florida", true)
        assertNull(auto("Florbid"))
        repeat(3) { provider.stripChoices.picked("form", "from") }
        assertNull(auto("form"))
    }
}
