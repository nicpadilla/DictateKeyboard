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
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The user's own words in the English decision: which they are, and what Space makes of a slip in one. */
class OwnWordsTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    // ── The list ─────────────────────────────────────────────────────────────────────────────────────────

    private fun ownWords(added: List<String> = emptyList(), learned: Map<String, Double> = emptyMap()) =
        OwnWords.of(added.map { it.lowercase() to it }, learned.toList()) { it.lowercase() }

    @Test
    fun `only words are taken in`() {
        val own = ownWords(
            added = listOf("Kowalczyk", "O'Shea-Smith", "Anna Maria", "me@example.org", "node.js", "top10", "Li"),
        )
        assertEquals("Kowalczyk", own["kowalczyk"]?.spelled)
        assertEquals("O'Shea-Smith", own["o'shea-smith"]?.spelled)
        for (key in listOf("anna maria", "me@example.org", "node.js", "top10", "li")) assertNull(own[key], key)
    }

    @Test
    fun `how often a word was written is its frequency`() {
        val own = ownWords(
            added = listOf("Added", "Both"), learned = mapOf("twice" to 2.0, "often" to 40.0, "Both" to 40.0),
        )
        assertEquals(OwnWords.ADDED_FREQ, own["added"]?.freq)
        assertTrue(own["twice"]!!.freq < own["often"]!!.freq)
        assertEquals(own["often"]?.freq, own["both"]?.freq)
        assertFalse(own["twice"]!!.isProven, "written twice, it may be the same slip made twice")
        assertTrue(own["often"]!!.isProven && own["both"]!!.isProven && own["added"]!!.isProven)
    }

    @Test
    fun `every word two slips away is near, and most others are not`() {
        val random = Random(20261222)
        val names = List(5_000) { String(CharArray(random.nextInt(4, 10)) { 'a' + random.nextInt(26) }) }.distinct()
        val own = ownWords(added = names)
        fun slip(word: String): String {
            val at = random.nextInt(word.length)
            return when (random.nextInt(4)) {
                0 -> word.removeRange(at, at + 1)
                1 -> word.substring(0, at) + ('a' + random.nextInt(26)) + word.substring(at)
                2 -> word.replaceRange(at, at + 1, ('a' + random.nextInt(26)).toString())
                else -> if (at == 0) word else word.replaceRange(at - 1, at + 1, "${word[at]}${word[at - 1]}")
            }
        }
        var near = 0
        for (name in names.take(500)) {
            val found = own.near(slip(slip(name)))
            assertTrue(found.any { it.key == name }, name)
            near += found.size
        }
        assertTrue(near < 500 * names.size / 20, "$near words left to weigh")
    }

    @Test
    fun `capitals inside say which word was meant`() {
        assertTrue(OwnWords.hasCapitalsOf("iPhone", "iPhoen"))
        assertTrue(OwnWords.hasCapitalsOf("OpenAI", "OoenAI"))
        assertTrue(OwnWords.hasCapitalsOf("OpenAI", "OpebAO"), "one of the capitals slipped too")
        assertFalse(OwnWords.hasCapitalsOf("GitHub", "OpenAI"))
        assertFalse(OwnWords.hasCapitalsOf("Iphone", "iPhoen"), "nobody writes that one with a capital inside")
        for (typed in listOf("iPh0en", "MRAM", "iOs", "phoen")) {
            assertFalse(OwnWords.hasCapitalsOf("iPhone", typed), typed)
        }
        assertTrue(OwnWords.hasCapitalsOf("LLMs", "LLMa"), "an abbreviation whose small s slipped")
        for (typed in listOf("KLMs", "LLM", "LLMA", "llma")) assertFalse(OwnWords.hasCapitalsOf("LLMs", typed), typed)
    }

    @Test
    fun `Shift hit in place of the letter beside it leaves that letter out`() {
        KeyProximityInfo.install(EvalKeyboard.layout)
        assertEquals(setOf('a', 'z'), KeyProximityInfo.snapshot()?.besideShift)
        for ((typed, word) in listOf("thT" to "that", "PleSe" to "Please", "gonA" to "gonza", "wNt" to "want")) {
            assertTrue(LatinLanguageProvider.isShiftHitFor(word, typed), typed)
        }
        for ((typed, word) in listOf("thT" to "thet", "tHT" to "that", "aT" to "aat", "that" to "that")) {
            assertFalse(LatinLanguageProvider.isShiftHitFor(word, typed), typed)
        }
        val keyboard = keyboardWith()
        assertEquals("that", keyboard.taken("I think ", "thT"))
        assertEquals("Please", keyboard.taken("", "PleSe"))
        assertNull(keyboard.taken("Call `", "thT"), "not in code")
        assertNull(keyboard.taken("I use ", "GrMa"), "two capitals are no key hit by mistake")
        KeyProximityInfo.reset()
    }

    @Test
    fun `the forms of a word are known by its ending`() {
        for ((a, b) in listOf("dockerize" to "dockerized", "dockerized" to "dockerizes", "webhook" to "webhooks")) {
            assertTrue(b in OwnWords.formsOf(a) && a in OwnWords.formsOf(b), "$a and $b")
        }
        assertFalse("pods" in OwnWords.formsOf("podss"), "a second s is a slip")
        assertFalse("kowalczyk" in OwnWords.formsOf("kowalczykd"), "and so is a d but after an e")
        assertTrue("inboxes" in OwnWords.formsOf("inbox"))
        assertFalse("coroutines" in OwnWords.formsOf("coroutin"), "its e is no part of the ending")
    }

    @Test
    fun `capitals inside part a word`() {
        assertEquals(listOf("get", "Value"), OwnWords.partsOf("getValue"))
        assertEquals(listOf("JSON", "File"), OwnWords.partsOf("JSONFile"))
        assertEquals(listOf("Open", "AI"), OwnWords.partsOf("OpenAI"))
        assertTrue(OwnWords.areOtherNames("MacAllister", "McAllister") && OwnWords.areOtherNames("McKay", "MacKay"))
        assertFalse(OwnWords.areOtherNames("McAlister", "McAllister"))
        assertFalse(OwnWords.areOtherNames("Macallister", "McAllister"), "nobody's name: the capital is missing")
    }

    // ── What Space makes of a slip ───────────────────────────────────────────────────────────────────────

    /** The keyboard of somebody with [names] in their contacts, who has written each of [learned] three times. */
    private fun keyboardWith(vararg names: String, learned: List<String> = emptyList()): LatinLanguageProvider {
        val host = ShippedHost(prefs)
        names.forEach { host.learned.promote(it, entryId = 0, locale = "en") }
        learned.forEach { host.learned.noteWord(it, it.lowercase(), "en", 3) }
        return LatinLanguageProvider(host)
    }

    private fun LatinLanguageProvider.strip(before: String, typed: String): List<SuggestionCandidate> {
        TouchTrace.reset()
        val text = before + typed
        val composing = EditorRange(before.length, text.length)
        return runBlocking {
            suggest(
                Subtype.DEFAULT, EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing),
                maxCandidates, true, isPrivateSession = false,
            )
        }
    }

    private fun LatinLanguageProvider.taken(before: String, typed: String): String? =
        strip(before, typed).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun `a slip in a contact's name is put right`() {
        val names = keyboardWith("Kowalczyk", "Mckenzie", "Kovář")
        assertNull(keyboardWith().taken("I met ", "Roelanst"), "a stranger's name the list lacks is left alone")
        assertEquals("Kowalczyk", names.taken("I met ", "Kowalcyzk"))
        assertEquals("Kowalczyk", names.taken("I met ", "kowalcyzk"), "with its capital")
        assertEquals("Kowalczyk", names.taken("", "Kowalcyzk"))
        assertEquals("Mckenzie", names.taken("and then ", "Mckebzie"))
        assertEquals("Kovář", names.taken("I met ", "Kovar"), "the accents are on no key")
        val name = keyboardWith("Roelants").strip("I met ", "Roelanst").first { it.isEligibleForAutoCommit }
        assertEquals("Roelants", name.text)
        assertTrue(name.isLearned, "marked as theirs, as the list has nobody of that name")
    }

    @Test
    fun `a name of their own does not stand in the way of other words`() {
        val names = keyboardWith("Kowalczyk", "Mckenzie", "Hello", "Watts")
        assertEquals("tomorrow", names.taken("See you ", "tomrrow"))
        // `Hello` is a word of the list, whoever is called so.
        assertEquals("hello", names.taken("I said ", "helko"))
        assertEquals("what", names.taken("And ", "whatt"))
    }

    @Test
    fun `a contact called like the commonest slips does not keep them from being corrected`() {
        val names = keyboardWith("Teh", "Im", "Ive", "Cleary", "Carmel")
        for ((typed, meant) in listOf("teh" to "the", "im" to "I'm", "ive" to "I've")) {
            assertEquals(meant, names.taken("I know ", typed), typed)
            // With their capital it is their name, at the start of a sentence, too.
            val name = typed.replaceFirstChar { it.uppercaseChar() }
            assertNull(names.taken("I know ", name), name)
            assertNull(names.taken("", name), name)
        }
        // Slips as well where nobody is called so, but no such common ones, and two words written as one: there it is
        // the name, which only lacks its capital.
        for (name in listOf("Cleary", "Carmel", "Goodluck")) {
            val taken = keyboardWith().taken("I know ", name.lowercase())
            assertNotEquals(name, assertNotNull(taken), "nobody is called so")
            assertEquals(name, keyboardWith(name).taken("I know ", name.lowercase()))
        }
        // Who stores the slip itself, in small letters, means it.
        for (typed in listOf("teh", "Teh")) assertNull(keyboardWith("teh").taken("I know ", typed), typed)
    }

    @Test
    fun `names in mid-sentence become what they became before, and strangers stay`() {
        val names = keyboardWith("Kowalczyk", "Darlene", "Kamar")
        assertEquals("London", names.taken("We went to ", "Lomdon"))
        assertEquals("Wednesday", names.taken("See you ", "Wednesdya"))
        assertNull(names.taken("I met ", "Kowalski"))
        assertNull(names.taken("I met ", "Kamara"))
        assertNull(names.taken("I met ", "Kowalczyk's"), "the possessive of their own name")
        assertNull(names.taken("I met ", "Kowalczyks"), "nor its plural")
    }

    @Test
    fun `what others write is no slip of their own, but where little speaks for it`() {
        for (word in listOf("Zoya", "Kovar", "tryna")) assertNull(keyboardWith().taken("I met ", word), word)
        val names = keyboardWith("Zoyla", "Kovář", "Trina")
        assertNull(names.taken("I met ", "Zoya"))
        assertNull(names.taken("She was ", "tryna"))
        assertEquals("Kovář", names.taken("I met ", "Kovar"))
    }

    @Test
    fun `another form of a word of their own is right as typed`() {
        val plurals = keyboardWith("Kowalczyks", "AirPods", learned = listOf("configmaps", "userIds", "dockerized"))
        val singles = keyboardWith("Kowalczyk", "AirPod", "Marie", learned = listOf("configmap", "userId", "dockerize"))
        for (word in listOf("configmap", "userId", "Kowalczyk", "AirPod", "dockerize")) {
            assertNull(plurals.taken("this is one ", word), word)
        }
        for (word in listOf("configmaps", "userIds", "Kowalczyks", "Kowalczyk's", "AirPods", "dockerizes")) {
            assertNull(singles.taken("this is one ", word), word)
        }
        // A letter more or less anywhere else is a slip as before, and a name is no verb.
        assertEquals("configmaps", plurals.taken("these are the ", "confgmaps"))
        assertEquals("userId", singles.taken("this is one ", "usrId"))
        assertEquals("married", singles.taken("they got ", "maried"))
        assertEquals("Lambrechts", keyboardWith("Lambrechts").taken("I met ", "lambrecht"), "a name lacks its capital")
    }

    @Test
    fun `a slip in a word with capitals inside is put right to a word of that spelling`() {
        val words = keyboardWith("DokuWiki", "iPhone", "OpenAI", "Kowalczyk", "GPUs")
        assertEquals("DokuWiki", words.taken("I wrote it in ", "DkouWiki"))
        assertEquals("DokuWiki", words.taken("", "DkouWiki"))
        assertEquals("OpenAI", words.taken("I work at ", "OoenAI"))
        assertEquals("GPUs", words.taken("They bought more ", "GPUa"))
        assertNull(words.taken("They bought more ", "TPUs"), "another abbreviation, and no slip")
        assertNull(keyboardWith().taken("I wrote it in ", "DkouWiki"))
        assertEquals("iPhone", keyboardWith().taken("I lost my ", "iPhoen"), "the list has this one, for everybody")
        // What else is written so on purpose stays: a handle, a tag, code, digits, other capitals.
        assertNull(words.taken("I lost my @", "iPhoen"))
        assertNull(words.taken("I lost my #", "iPhoen"))
        assertNull(words.taken("call `", "iPhoen"))
        assertNull(words.taken("I lost my ", "iPh0en"))
        assertNull(words.taken("I know ", "KowalCyzk"))
    }

    @Test
    fun `another name and another word of code are no slips of their own`() {
        val names = keyboardWith("McAllister", "MacGregor")
        val code = keyboardWith(learned = listOf("getValue", "useStats", "isInvalid", "endData", "toJson"))
        for (before in listOf("", "I met ")) {
            for (name in listOf("MacAllister", "McGregor")) assertNull(names.taken(before, name), name)
            for (word in listOf("setValue", "useState", "isValid", "endDate")) {
                assertNull(code.taken(before, word), word)
            }
        }
        assertEquals("McAllister", names.taken("I met ", "McAlkister"))
        assertEquals("getValue", code.taken("we call ", "getVslue"))
        assertEquals("getValue", code.taken("we call ", "getVValue"), "a letter by itself is no word")
        assertEquals("toJson", code.taken("we call ", "toJsom"))
    }

    @Test
    fun `a word written without a capital takes the typed one`() {
        val words = keyboardWith("ginormous", "schadenfroh")
        assertEquals("Schadenfroh", words.taken("", "Schadenfrih"))
        assertEquals("schadenfroh", words.taken("I feel ", "schadenfrih"))
    }

    @Test
    fun `what only the user has is written, whatever it is`() {
        assertTrue(AutoCommitGate.isTaboo("dyke"))
        assertEquals("dyke", keyboardWith("dyke").taken("Water behind the ", "dyek"))
        assertEquals("Wanker", keyboardWith("Wanker").taken("What a ", "wankre"), "though the list has it, too")
        assertNull(keyboardWith().taken("What a ", "wankre"), "nobody else gets it")
    }

    @Test
    fun confirmMixedCaseOnlyWithTheSameSpellingInACompound() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        fun note(word: String, count: Int) = host.learned.noteWord(word, word.lowercase(), "en", count)
        fun correction() = provider.taken("There's surely an ", "OoAmp")

        note("OpAmp", 1)
        note("power-OpAmp", 3)
        assertNull(correction(), "the standalone word must already qualify as a suggestion")
        host.learned.forgetWord("power-OpAmp", "en")
        note("OpAmp", 1)
        note("mini-opamp", 3)
        note("OpAmps", 3)
        assertNull(correction(), "different capitals or a plural don't confirm the spelling")
        note("power-OpAmp", 1)
        assertEquals("OpAmp", correction())
        assertEquals(2, host.learned.wordsOf("en").single { it.word == "OpAmp" }.count)
        host.learned.forgetWord("power-OpAmp", "en")
        assertNull(correction(), "forgetting the compound removes its support")
    }

    @Test
    fun `a word written twice is offered, one written three times is taken`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        host.learned.noteWord("schadenfroh", "schadenfroh", "en", 2)
        assertNull(provider.taken("I feel ", "schadenfrih"))
        assertTrue(provider.strip("I feel ", "schadenfrih").any { it.text.toString() == "schadenfroh" })
        host.learned.noteWord("schadenfroh", "schadenfroh", "en", 1)
        assertEquals("schadenfroh", provider.taken("I feel ", "schadenfrih"))
    }

    @Test
    fun `where a word written twice is the likeliest, nothing else is written either`() {
        val host = ShippedHost(prefs)
        val provider = LatinLanguageProvider(host)
        assertEquals("extract", provider.taken("We can ", "yextract"))
        host.learned.noteWord("textract", "textract", "en", 2)
        assertNull(provider.taken("We can ", "yextract"))
    }

    @Test
    fun `a dictionary that could not be read is read again, and the words read before stay`() {
        val real = ShippedHost(prefs)
        val dictionary = object : LatinLanguageProvider.UserWords by real.learned {
            var isLocked = true
            override fun allFor(locale: FlorisLocale) =
                if (isLocked) error("the database is locked") else real.learned.allFor(locale)
        }
        val names = LatinLanguageProvider(object : LatinLanguageProvider.Host by real {
            override fun userDictionary() = dictionary
        })
        real.learned.promote("Roelants", entryId = 0, locale = "en")
        assertNull(names.taken("I met ", "Roelanst"))
        dictionary.isLocked = false
        assertEquals("Roelants", names.taken("I met ", "Roelanst"), "nothing was written since")
        real.learned.promote("Oyelaran", entryId = 0, locale = "en")
        dictionary.isLocked = true
        assertEquals("Roelants", names.taken("I met ", "Roelanst"))
        dictionary.isLocked = false
        assertEquals("Oyelaran", names.taken("I met ", "Oyelarna"))
    }
}
