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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Words the English list writes with a capital, wherever in the word it stands: `Berlin`, `NASA`, `McCarthy`,
 * `iPhone`. On a list of a few words, so that the rule is tested and not what the shipped list happens to hold.
 */
class CapitalsTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val shipped = ShippedHost(prefs).apply { subtypes = listOf(Subtype.DEFAULT) }

    /** The keyboard as shipped, but for the English word list. */
    private val host = object : LatinLanguageProvider.Host by shipped {
        override fun dictText(lang: String): String = if (lang == "en") LIST else shipped.dictText(lang)
    }

    private val provider = LatinLanguageProvider(host)

    /** The keyboard with the English word list it ships. */
    private val asShipped by lazy { LatinLanguageProvider(shipped) }

    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    private fun candidates(
        prefix: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { on.suggest(subtype, content, on.maxCandidates, true, isPrivateSession = false) }
    }

    /** What Space leaves in the text for [word] after [prefix]. */
    private fun atSpace(
        prefix: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
        on: LatinLanguageProvider = provider,
    ): String = candidates(prefix, word, subtype, on).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString() ?: word

    @Test
    fun `typed small, a word gets the capitals the list writes it with`() {
        for ((typed, written) in listOf(
            "berlin" to "Berlin", "nasa" to "NASA", "tv" to "TV", "mccarthy" to "McCarthy", "ipad" to "iPad", "ebay" to "eBay",
        )) {
            assertEquals(written, atSpace("I saw the ", typed))
            assertEquals(written, atSpace("", typed))
        }
        assertEquals("table", atSpace("I saw the ", "table"))
    }

    @Test
    fun `a big first letter may be the keyboard's own, and is no spelling of its own`() {
        for ((typed, written) in listOf("Nasa" to "NASA", "Tv" to "TV", "Mccarthy" to "McCarthy", "Ipad" to "iPad")) {
            assertEquals(written, atSpace("", typed))
            assertEquals(written, atSpace("I saw the ", typed))
        }
        assertEquals("Berlin", atSpace("", "Berlin"))
        assertEquals("Table", atSpace("", "Table"))
    }

    @Test
    fun `a name of the contacts gets its capital, and none that typing alone has taught`() {
        val names = ShippedHost(prefs).apply { subtypes = listOf(Subtype.DEFAULT) }
        for (name in listOf("Kaelani", "Nordwick", "Bex", "kubectl")) names.learned.promote(name, -1, "en_US")
        val seen = names.learned.noteWord("Quendor", "quendor", "en", 8)
        names.learned.promote("Quendor", seen.id, "en_US")
        val keyboard = LatinLanguageProvider(names)
        for ((typed, written) in listOf(
            "kaelani" to "Kaelani", "nordwick" to "Nordwick", "nordwick's" to "Nordwick's", "Kaelani" to "Kaelani",
            "bex" to "bex", "kubectl" to "kubectl", "quendor" to "quendor",
        )) {
            assertEquals(written, atSpace("Please call ", typed, on = keyboard))
        }
        assertEquals("kaelani", atSpace("Ask @", "kaelani", on = keyboard))
        assertTrue(candidates("Please call ", "kaelani", on = keyboard).take(2).any { it.text.toString() == "kaelani" })
        assertEquals("kaelani", atSpace("Please call ", "kaelani", on = asShipped))
    }

    @Test
    fun `a word begun in capitals is completed in them`() {
        fun offered(prefix: String, word: String) =
            candidates(prefix, word, on = asShipped).map { it.text.toString() }
        assertTrue(offered("That is ", "TOMOR").first() == "TOMORROW", "${offered("That is ", "TOMOR")}")
        assertTrue("Tomorrow" in offered("", "Tomor"))
        // One letter may be the keyboard's own capital.
        assertTrue("The" in offered("", "T"))
        val german = candidates("Das ist ", "MORG", german, asShipped).map { it.text.toString() }
        assertTrue("MORGEN" !in german, "$german")
    }

    @Test
    fun `a name gets them before an ending as well, but where that is a contraction with a slip in it`() {
        for ((typed, written) in listOf(
            "dan's" to "Dan's", "nasa's" to "NASA's", "mccarthy's" to "McCarthy's", "chatgpt's" to "ChatGPT's",
            "dan'll" to "Dan'll", "Dan's" to "Dan's",
            "sje's" to "she's", "qe're" to "we're", "doj't" to "don't", "dob't" to "don't",
        )) {
            assertEquals(written, atSpace("I think ", typed, on = asShipped))
        }
        assertEquals("nasa's", atSpace("Ask @", "nasa's", on = asShipped))
        // "Gere's" is somebody's where the capital was typed.
        assertEquals("Gere's", atSpace("I think ", "Gere's", on = asShipped))
        assertNotEquals("Gere's", atSpace("I think ", "gere's", on = asShipped))
    }

    @Test
    fun `an apostrophe takes the capital of a name, but where a contraction may have been meant`() {
        fun atApostrophe(typed: String) = candidates("I think ", typed, on = asShipped)
            .firstOrNull { it.isEligibleForAutoCommit && mayTakeAtMark(it, typed, '\'') }?.text?.toString()
        assertEquals("London", atApostrophe("london"))
        assertEquals("NASA", atApostrophe("nasa"))
        for (typed in listOf("doj", "dob", "qe", "dan")) assertNull(atApostrophe(typed), typed)
        assertEquals("DOJ", atSpace("I think ", "doj", on = asShipped))
    }

    @Test
    fun `what people write small on purpose stays small, though it is a name or an abbreviation as well`() {
        for (typed in listOf(
            "bcs", "idr", "vc", "dps", "nerf", "mons", "dino", "azure", "roms", "inc", "corp", "yuri", "velcro", "alma", "neo",
            "scot", "famer", "las", "los", "una", "dias", "oder", "chile",
        )) {
            assertEquals(typed, atSpace("I like the ", typed, on = asShipped))
        }
        assertEquals("Chile", atSpace("She is from ", "chile", on = asShipped))
        // Those that are hardly ever anything else, however lazily people type them, still get theirs.
        for ((typed, written) in listOf("pokemon" to "Pokemon", "reddit" to "Reddit", "pc" to "PC", "smith" to "Smith")) {
            assertEquals(written, atSpace("I like the ", typed, on = asShipped))
        }
    }

    @Test
    fun `with auto-capitalisation off a slip of a name typed small is put right in small letters`() {
        assertEquals("Friday", atSpace("See you on ", "frisay", on = asShipped))
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        for ((typed, written) in listOf(
            "friday" to "friday", "frisay" to "friday", "londin" to "london", "youtibe" to "youtube", "Frisay" to "Friday",
            "wensday" to "wednesday", "febuary" to "february",
        )) {
            assertEquals(written, atSpace("See you on ", typed, on = asShipped))
        }
        // What takes a tap is as the list writes it.
        assertTrue(candidates("We flew to ", "lond", on = asShipped).any { it.text.toString() == "London" })
    }

    @Test
    fun `the typed spelling stays one tap away`() {
        assertEquals(listOf("Ipad", "iPad"), candidates("", "Ipad").take(2).map { it.text.toString() })
    }

    @Test
    fun `any other capital was typed on purpose`() {
        for (typed in listOf("NASA", "NaSa", "IPAD", "iPad", "BERLIN", "McCarthy", "MCCARTHY", "EBay")) {
            assertEquals(typed, atSpace("I saw the ", typed))
        }
        // A handle and a hashtag too.
        assertEquals("nasa", atSpace("Ask @", "nasa"))
        assertEquals("nasa", atSpace("Look at #", "nasa"))
    }

    @Test
    fun `completed or put right after a big first letter, a word that starts small still does`() {
        assertTrue(candidates("", "Ipho").any { it.text.toString() == "iPhone" })
        assertTrue(candidates("", "Tabl").any { it.text.toString() == "Table" })
        assertEquals("iPhone", atSpace("Where is my ", "iphnoe"))
        assertTrue(candidates("", "Iphnoe").any { it.text.toString() == "iPhone" })
    }

    @Test
    fun `a slip in such a name is put right in mid-sentence, where names are left alone`() {
        // The list's own capital says that the word meant is a name as well, also when it is not the first letter.
        assertEquals("iPhone", atSpace("Where is my ", "Iphnoe"))
        assertEquals("Berlin", atSpace("We met in ", "Berlni"))
    }

    @Test
    fun `one's own spelling in the personal dictionary goes before the list's`() {
        shipped.learned.promote("nasa", entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        assertEquals("nasa", atSpace("I saw the ", "nasa"))
        assertEquals("iPad", atSpace("I saw the ", "ipad"))
        // Stored with its capitals, it says nothing against them.
        shipped.learned.promote("McCarthy", entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        assertEquals("McCarthy", atSpace("I saw ", "mccarthy"))
    }

    @Test
    fun `one's own spelling with capitals goes before the list's too`() {
        for (own in listOf("Nasa", "Mccarthy", "Berlin")) {
            shipped.learned.promote(own, entryId = -1, Subtype.DEFAULT.primaryLocale.localeTag())
        }
        for ((typed, written) in listOf(
            "nasa" to "Nasa", "Nasa" to "Nasa", "mccarthy" to "Mccarthy", "Mccarthy" to "Mccarthy", "berlin" to "Berlin",
            "tv" to "TV",
        )) {
            assertEquals(written, atSpace("I saw ", typed))
            assertEquals(written, atSpace("", typed))
        }
        assertEquals("Mccarthy's", atSpace("I saw ", "mccarthy's", on = asShipped))
        val offered = candidates("I saw ", "mccar").map { it.text.toString() }
        assertTrue("Mccarthy" in offered && "McCarthy" !in offered, "$offered")
    }

    @Test
    fun `a name typed with its own capital stays, where that is as good a spelling`() {
        for (name in listOf(
            "Isis", "Ira", "Liv", "Iga", "Emi", "Fia", "Eda", "Amr", "Lan", "Vin", "Nas", "Cid", "Rei", "Jama", "Uri", "Rok",
            "Macdonald", "Dupont", "Demarco", "Maclean", "Lacroix", "Leblanc", "Mckenzie", "Covid", "Ikea", "Macdonald's", "Ikea's",
        )) {
            for (prefix in listOf("I had lunch with ", "")) assertEquals(name, atSpace(prefix, name, on = asShipped), "'$prefix'")
        }
        // Typed so in mid-sentence only: at the start of one the capital is the keyboard's.
        for ((typed, written) in listOf("Nato" to "NATO", "Ngo" to "NGO", "Unesco" to "UNESCO")) {
            assertEquals(typed, atSpace("I read that ", typed, on = asShipped))
            assertEquals(written, atSpace("", typed, on = asShipped))
        }
        // The other spelling is one tap away, and a word hardly anybody writes so gets its capitals.
        assertEquals(listOf("Dupont", "DuPont"), candidates("I met ", "Dupont", on = asShipped).take(2).map { it.text.toString() })
        for ((typed, written) in listOf("Nasa" to "NASA", "Ipad" to "iPad", "Mccarthy" to "McCarthy", "Youtube" to "YouTube")) {
            assertEquals(written, atSpace("I read about ", typed, on = asShipped))
        }
        assertEquals("DuPont", atSpace("I work at ", "dupont", on = asShipped))
    }

    @Test
    fun `in a path, a command or code no word gets capitals`() {
        for ((prefix, word) in listOf(
            "cd ~/github/" to "nasa", "ls /usr/lib/" to "nasa", "look at lnkd.in/" to "ebay", "call `" to "nasa", "npx --" to "nasa",
            "#include <" to "nasa", "print(" to "nasa", "x=" to "nasa", "see www." to "ebay", "open my_" to "ipad",
            "C:\\" to "nasa", "a@" to "nasa", "libs-" to "nasa",
        )) {
            assertEquals(word, atSpace(prefix, word), prefix)
            assertTrue(candidates(prefix, word).any { it.text.toString().equals(word, ignoreCase = true) }, "still offered")
        }
        // Where a word begins in prose as well.
        for (prefix in listOf("(", "(see ", "\"", "she said \"", "so...", "yes—", "anti-", "hi,", "**", "🎉")) {
            assertEquals("NASA", atSpace(prefix, "nasa"), prefix)
        }
        assertEquals("Berlin", atSpace("made-in-", "berlin"), "after a hyphen a name is still one")
    }

    @Test
    fun `where a spelling belongs`() {
        assertTrue(mayTakeCapitals("USB", "") && mayTakeCapitals("USB", "a ") && mayTakeCapitals("EU", "pro-"))
        assertFalse(mayTakeCapitals("VIN", "coq-au-"))
        assertTrue(mayTakeCapitals("China", "coq-au-"))
        assertFalse(mayTakeCapitals("China", "--") || mayTakeCapitals("China", "x86-") || mayTakeCapitals("China", "1"))
        assertFalse(mayTakeCapitals("China", "f(\""), "a quotation mark in code")
        assertTrue(mayTakeCapitals("China", "我住在"), "a script without spaces")
    }

    @Test
    fun `a dictation in mid-sentence keeps them`() {
        val small = runBlocking { provider.writtenSmallMidSentence() }
        for (word in listOf("NASA", "Nasa", "IPad", "Ipad", "McCarthy", "McCarthy's", "Berlin")) assertFalse(small(word), word)
        assertTrue(small("Table"))
    }

    @Test
    fun `a German noun keeps its capital beside an English brand of the same letters`() {
        assertEquals("Haus", atSpace("Das ist mein ", "haus", german))
        // `iHaus` in the English list is no English word written small.
        shipped.subtypes = listOf(german, Subtype.DEFAULT)
        assertEquals("Haus", atSpace("Das ist mein ", "haus", german))
        assertEquals("table", atSpace("Das ist mein ", "table", german))
    }

    @Test
    fun `a word is spelt by the list, with a big first letter only where it has no capital`() {
        assertEquals("iPhone", withFirstCapital("iPhone", capitalized = true))
        assertEquals("Table", withFirstCapital("table", capitalized = true))
        assertEquals("table", withFirstCapital("table", capitalized = false))
        assertEquals("", withFirstCapital("", capitalized = true))
        assertEquals("New York", withFirstCapital("new York", capitalized = true), "two words typed as one")
        assertEquals("iPhone case", withFirstCapital("iPhone case", capitalized = true))
        assertTrue(hasItsOwnCapital("iPhone") && hasItsOwnCapital("eBay") && hasItsOwnCapital("Haus"))
        assertFalse(hasItsOwnCapital("table") || hasItsOwnCapital("new York") || hasItsOwnCapital(""))
        assertTrue(takesCapitalsOf("Nasa", "NASA") && takesCapitalsOf("ipad", "iPad"))
        // Only its capitals: a spelling with other letters is another rule's business.
        assertFalse(takesCapitalsOf("Etat", "État"))
        assertFalse(takesCapitalsOf("nAsa", "NASA") || takesCapitalsOf("NASA", "NASA") || takesCapitalsOf("Us", "us"))
    }

    private companion object {
        const val LIST = """{"the": 255, "a": 250, "I": 250, "is": 245, "my": 240, "saw": 200, "where": 215, "we": 230,
            "met": 190, "in": 245, "look": 210, "at": 235, "ask": 200, "table": 190, "stable": 170, "Berlin": 180, "NASA": 170,
            "TV": 210, "McCarthy": 160, "iPad": 175, "iPhone": 185, "eBay": 170, "iHaus": 130}"""
    }
}
