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
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** That a text in another language is known for one by its commonest words ([OtherLanguages]), and then left alone. */
class OtherLanguagesTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val host by lazy { ShippedHost(prefs) }
    private val provider by lazy { LatinLanguageProvider(host) }
    private val shipped by lazy {
        checkNotNull(PackedTables(host::openAsset).otherLanguages)
    }

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    /** What Space would write after [before] for [word], typed without taps. */
    private fun written(before: String, word: String): String {
        val text = before + word
        val composing = EditorRange(before.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        val strip = runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
        return strip.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
            ?: provider.standaloneCapitalization(word, before, Subtype.DEFAULT) ?: word
    }

    // ── The rule, on a table small enough to read ──────────────────────────────────────────────────────

    /** Build a fixture from readable rows and check the same format against the full shipped file below. */
    private fun pack(text: String): PackWriter {
        val languages = text.lines().filter { it.isNotBlank() && !it.startsWith('#') }
        val codes = sortedMapOf<String, MutableList<Int>>()
        languages.forEachIndexed { index, line ->
            val fields = line.split('\t')
            var place = 0
            fields[1].split(' ').forEach { word ->
                val rank = if (word[0].isUpperCase()) 1024 + place else place++
                codes.getOrPut(word.lowercase()) { mutableListOf() }.add(index * 2048 + rank)
            }
            fields.getOrNull(2)?.split(' ')?.forEach { word ->
                codes.getOrPut(word) { mutableListOf() }.add(index * 2048 + 2047)
            }
        }
        return PackWriter('L').ints(languages.size).strings(*codes.keys.toTypedArray()).rows(*codes.values.toTypedArray())
    }

    private fun table(text: String) = PackInput.read(pack(text).open(), 'L', ::OtherLanguages)

    private val small = table(
        "# head\nen\tthe to you and in was die\nde\tdie der und in das ich ist nicht\nnl\tde van het een en in\n",
    )

    @Test
    fun `two words of a language are enough, and one is not`() {
        assertTrue(small.isOneOfThem("nicht", "das ist "))
        assertTrue(small.isOneOfThem("Haus", "Das ist "), "whatever the word itself is")
        assertTrue(small.isOneOfThem("nicht", "ich "), "the word itself being one of them")
        assertFalse(small.isOneOfThem("nicht", ""))
        assertFalse(small.isOneOfThem("Haus", "Das "))
        assertFalse(small.isOneOfThem("ich", "ich "), "the same word twice")
        assertFalse(small.isOneOfThem("van", "ich "), "of two languages")
    }

    @Test
    fun `English words speak against every other language`() {
        assertFalse(small.isOneOfThem("ist", "and the ich "))
        assertFalse(small.isOneOfThem("ist", "you and the das ich "))
        assertTrue(small.isOneOfThem("ist", "you and the das ich nicht der "), "until enough others follow")
        assertFalse(small.isOneOfThem("haus", "in in die "), "a word of both says nothing")
        assertFalse(small.isOneOfThem("haus", "das ich ist you "), "English again")
        assertTrue(small.isOneOfThem("haus", "das ich ist word "), "a word of neither changes nothing")
    }

    @Test
    fun `only this line, only the last words, and neither tags, capitals nor single letters`() {
        assertFalse(small.isOneOfThem("haus", "das ist nicht\n"))
        assertFalse(small.isOneOfThem("haus", "das ist " + "word ".repeat(8)))
        assertTrue(small.isOneOfThem("haus", "das ist " + "word ".repeat(6)))
        assertFalse(small.isOneOfThem("haus", "#das @ist "))
        assertFalse(small.isOneOfThem("haus", "DAS IST "))
        assertFalse(table("en\ta\nxx\tu n y\n").isOneOfThem("y", "u n "))
    }

    @Test
    fun `a name in English is an everyday word there only while it is asked about`() {
        val names = table("en\tthe to you and\nid\tyang Dan di ini\npt\tde que Eu\n")
        assertTrue(names.isOneOfThem("dan", "ini "))
        assertTrue(names.isOneOfThem("eu", "o que "))
        assertFalse(names.isOneOfThem("dan", ""))
        assertFalse(names.isOneOfThem("dan", "you and "))
        assertFalse(names.isOneOfThem("DAN", "ini "))
        assertFalse(names.isOneOfThem("word", "ini dan "), "the name of somebody before says nothing")
    }

    @Test
    fun supportingWordsCanConfirmALanguageButCannotStartOne() {
        val table = table("en\tthe bus end\nde\tim die\tanfang ende sommer\nfr\til la\tavait bonjour vu\n")
        for (word in listOf("anfang", "ende", "Sommer")) {
            assertTrue(table.sameLanguage("im", word), word)
            assertTrue(table.sameLanguage(word, "im"), word)
            assertFalse(table.sameLanguage("il", word), word)
        }
        assertFalse(table.sameLanguage("sommer", "ende"))
        assertFalse(table.isOneOfThem("ende", "im anfang "))
        assertFalse(table.sameLanguage("im", "im"))
        assertFalse(table.sameLanguage("im", "SOMMER"))
        assertFalse(shipped.sameLanguage("teh", "bus"))
        assertFalse(shipped.sameLanguage("teh", "city"))
        assertTrue(shipped.sameLanguage("voce", "esta"))
        assertTrue(shipped.sameLanguage("je", "ne", requireCommonSecond = true))
        assertTrue(shipped.sameLanguage("si", "es", requireCommonSecond = true))
        assertFalse(shipped.sameLanguage("ti", "pies", requireCommonSecond = true))
    }

    @Test
    fun aQuoteCanStartAnotherLanguageAndANewSentenceCanReturnToEnglish() {
        assertTrue(shipped.isOneOfThem("pas", "She said je ne sais "))
        assertTrue(shipped.followsCommonPair("They said yo no "))
        assertFalse(shipped.followsCommonPair("They said YO NO "))
        assertFalse(shipped.followsCommonPair("They said yo. No "))
        assertFalse(shipped.followsCommonPair("They said yo\nno "))
        assertFalse(shipped.followsCommonPair("They said yo #no "))
        assertEquals("vendo", written("The song goes yo no ", "vendo"))
        assertEquals("the", written("The sign says ", "teh"))
        assertEquals("this", written("Ich bin da. ", "thsi"))
        assertEquals("im", written("Das ist gut. ", "im"))
        assertEquals("im", written("ich bin ", "im"))
        val french = "Il n'augmenterait pas mon salaire. "
        assertTrue(shipped.continuesInSameLanguage(french, "enchante", "de"))
        assertFalse(shipped.continuesInSameLanguage(french, "enchante", "the"))
        assertFalse(shipped.continuesInSameLanguage(french, "enchante", "ich"))
    }

    @Test
    fun invalidLanguagePacksFailToLoad() {
        for (input in listOf(PackWriter('W'), PackWriter('L'), PackWriter('L').ints(0), PackWriter('L').ints(33))) {
            assertFailsWith<IOException> { PackInput.read(input.open(), 'L', ::OtherLanguages) }
        }
    }

    @Test
    fun everyLanguageAndRankAgreesWithTheSourceTable() {
        val expected = pack(EvalKeyboard.dictFile("en_other_languages.txt").readText()).open().readBytes()
        val shipped = host.openAsset("${PackedTables.DIRECTORY}/${PackedTables.OTHER_LANGUAGES}").use { it.readBytes() }
        assertTrue(expected.contentEquals(shipped), "Run python3 tools/glide-dict/pack_tables.py")
    }

    // ── The table that ships ───────────────────────────────────────────────────────────────────────────

    @Test
    fun `a sentence of another language is known by its second or third common word`() {
        for (sentence in listOf(
            "das ist mir egal", "je ne sais pas", "no se por que", "het is een beetje", "eu acho que isso",
            "non lo so che", "nie wiem co to", "jag vet inte vad", "det er ikke noe", "bu ne zaman", "aku tidak tahu",
            "kya kar rahe ho", "hindi ko alam kung", "çok güzel bir şey",
        )) {
            val words = sentence.split(' ')
            val before = words.dropLast(1).joinToString("") { "$it " }
            assertTrue(shipped.isOneOfThem(words.last(), before), sentence)
        }
    }

    @Test
    fun `English is no other language, with foreign names, chat and slips in it`() {
        for (sentence in listOf(
            "I am on the way to the van", "we went to Rio de Janeiro", "u r so on it n im", "on me or in us",
            "teh man si here adn", "a la carte is", "she is in Los Angeles with", "vis a vis the",
            "he sang O sole mio at", "Vincent van Gogh was", "Leonardo da Vinci was", "do to no as so", "im so on it",
            "via Zoom 6-8 pm ET. Earlybird discounted registration ends", "EU and UN DE LA",
            "no affiliation ni compensation", "Tom nad i", "rio de janeiro police freed him after a",
        )) {
            val words = sentence.split(' ')
            for (i in words.indices) {
                assertFalse(shipped.isOneOfThem(words[i], words.take(i).joinToString("") { "$it " }), "$sentence: $i")
            }
        }
    }

    // ── On the keyboard ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `in a sentence of another language nothing is put right`() {
        assertEquals("im", written("das ist ", "im"))
        assertEquals("dont", written("la seule chose ", "dont"))
        assertEquals("mejor", written("es lo ", "mejor"))
        assertEquals("een", written("het is ", "een"))
        assertEquals("i", written("nie wiem ", "i"), "Polish for \"and\", and no pronoun")
        // What the same words are in English.
        assertEquals("the", written("the Tour de France was ", "teh"), "a foreign name is no other language")
        assertEquals("I'm", written("I think ", "im"))
        assertEquals("don't", written("I really ", "dont"))
        assertEquals("I", written("yes ", "i"))
    }

    @Test
    fun `nor does a word get the capital of an English name or abbreviation there`() {
        assertEquals("eu", written("o que ", "eu"))
        assertEquals("ada", written("tidak ", "ada"))
        assertEquals("elle", written("mais ", "elle"))
        assertEquals("los", written("hoy a ", "los"))
        for ((before, word, meant) in listOf(
            Triple("trade with the ", "eu", "EU"), Triple("I told ", "dan", "Dan"), Triple("we asked ", "ella", "Ella"),
            Triple("went to Rio de ", "janeiro", "Janeiro"), Triple("the Tour de ", "france", "France"),
        )) {
            assertEquals(meant, written(before, word), "$before$word")
        }
    }

    @Test
    fun `nor is a word revised once the next one says which language it is`() {
        fun revised(text: String, next: String): String? {
            val composing = EditorRange(text.length + 1, text.length + 1 + next.length)
            val all = "$text $next"
            val content = EditorContent(all, 0, EditorRange.cursor(all.length), composing, composing)
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content)?.revised }
        }
        assertEquals("form", revised("please fill out the from", "and"))
        assertNull(revised("ich komme from", "das"))
    }

    @Test
    fun `the spell checker does not underline it either`() {
        fun fixes(word: String, vararg before: String) =
            runBlocking { provider.spellingFixesFor(word, Subtype.DEFAULT, before.asList(), 5) }
        assertNull(fixes("mejor", "es", "lo"))
        assertTrue(fixes("mejor", "this", "is").orEmpty().isNotEmpty())
    }
}
