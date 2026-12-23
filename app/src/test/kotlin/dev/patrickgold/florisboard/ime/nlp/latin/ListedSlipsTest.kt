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
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The word before revised by one sum of evidence: [ListedSlips] on its own, over tables small enough to add up by hand,
 * then the provider's use of it on the shipped word list and tables.
 */
class ListedSlipsTest {

    // ── The sum ──────────────────────────────────────────────────────────────────────────────────────────────────

    private val keys = SlipOdds.Keys(EvalKeyboard.layout)

    /** A list whose words stand at the places given. */
    private fun slips(places: Map<String, Int>, pairs: String = "", totals: String = ""): ListedSlips {
        val placeOf: (String) -> Int = { places[it] ?: -1 }
        val words = object : SlipOdds.Words {
            override val letters = ('a'..'z').toSet()
            override fun mayBeMeant(word: String) = word in places
            override fun isContraction(word: String) = false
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
        // And the next word: `job the` 5 times in 100, `hob the` half of what `the` has anywhere.
        val after = slips.afterNextWord("hob", leads, listOf("good"), "the")
        assertEquals("job", after?.word)
        assertEquals(expected + kotlin.math.ln(5.0 / 100) - kotlin.math.ln(chance(0) / 2), after!!.nats, 0.01)
    }

    @Test
    fun `the reading that leads most is taken, and none under the limit`() {
        val slips = slips(hob)
        fun lead(word: String, nats: Double) = ListedSlips.Lead(word, nats)
        assertEquals("hot", slips.afterNextWord("hob", listOf(lead("job", 4.5), lead("hot", 5.0)), emptyList(), null)?.word)
        assertNull(slips.afterNextWord("hob", listOf(lead("job", ListedSlips.AFTER_NEXT_WORD)), emptyList(), null))
        assertNull(slips.afterNextWord("hob", emptyList(), emptyList(), "the"))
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
     * What the word before the last of [text] is revised into once the last one is typed. [towards]: the keys its taps
     * landed almost on instead, by the letter's place in the word; every other tap hit its key in the middle. [taps]:
     * whether there were any taps, or a hardware keyboard.
     */
    private fun revised(
        text: String,
        vararg towards: Pair<Int, Char>,
        taps: Boolean = true,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): String? = revision(text, *towards, taps = taps, subtype = subtype, on = on)?.revised

    private fun revision(
        text: String,
        vararg towards: Pair<Int, Char>,
        taps: Boolean = true,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): WordRevision? {
        val next = text.substringAfterLast(' ')
        val typed = text.substringBeforeLast(' ').trimEnd().takeLastWhile { it.isLetter() }
        TouchTrace.forget()
        for ((i, ch) in typed.withIndex()) {
            val (x, y) = EvalKeyboard.centres.getValue(ch.lowercaseChar())
            val (mx, my) = towards.firstOrNull { it.first == i }?.let { EvalKeyboard.centres.getValue(it.second) } ?: (x to y)
            if (taps) TouchTrace.pendingTap(x + (mx - x) * NEARLY, y + (my - y) * NEARLY)
            TouchTrace.commit(ch.toString())
        }
        TouchTrace.wordEnded()
        val range = EditorRange(text.length - next.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
        return runBlocking { on.revisionBefore(subtype, content) }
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
    fun `a revision says where the word stands and what follows it`() {
        val home = assertNotNull(revision("I just got hone  from", taps = false))
        assertEquals("hone" to "home", home.typed to home.revised)
        assertEquals(11, home.start)
        assertEquals("  " to "from", home.between to home.next)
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
        assertNull(revised("Show me your id before"))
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
            "It was worse than the", "I want to go", "They live in their own",
        )) {
            assertNull(revised(text), text)
        }
        // Only the next word tells, so nothing is known of it before.
        val slips = slips(mapOf("form" to 700, "from" to 40), pairs = "letter from\t900\n", totals = "letter\t1000\n")
        assertEquals(listOf("from"), slips.mixUps("form", listOf("letter")).map { it.word })
        assertTrue(slips.mixUps("form", listOf("letter")).single().nats > slips.leads("form", null, listOf("letter")).single().nats)
        assertEquals(emptyList(), slips.mixUps("hone", listOf("letter")))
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
}
