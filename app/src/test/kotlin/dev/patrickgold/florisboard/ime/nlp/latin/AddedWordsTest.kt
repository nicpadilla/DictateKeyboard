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
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The words `tools/glide-dict/generate_added_words.py` puts into the English list, on the shipped keyboard: they
 * complete, can be swiped, and a slip in one is put right as it is in any other word.
 */
class AddedWordsTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider = LatinLanguageProvider(ShippedHost(prefs).apply { subtypes = listOf(Subtype.DEFAULT) })

    private fun candidates(prefix: String, word: String): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
    }

    /** What Space leaves in the text for [word] after [prefix]. */
    private fun atSpace(prefix: String, word: String): String =
        candidates(prefix, word).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString() ?: word

    /** Every added word, spelt as the list writes it. */
    private val added: List<String> by lazy {
        val table = generateSequence(File(".").absoluteFile) { it.parentFile }
            .map { File(it, "tools/glide-dict/en_added_words.tsv") }.first { it.isFile }
        table.readLines().filterNot { it.startsWith("#") }.map { it.substringBefore('\t') }
    }

    @Test
    fun `half typed, a word of today is offered`() {
        for ((typed, meant) in listOf("mamd" to "Mamdani", "Mamd" to "Mamdani", "ozemp" to "Ozempic", "delul" to "delulu", "chatg" to "ChatGPT")) {
            val strip = candidates("I read about ", typed).map { it.text.toString() }
            assertTrue(meant in strip, "$typed: $strip")
        }
    }

    @Test
    fun `typed right, it stays, and typed small it gets its capitals`() {
        assertTrue(added.size > 3_000, "only ${added.size} words read")
        val changed = added.flatMap { word ->
            listOf(word to atSpace("I read about ", word), word.lowercase() to atSpace("I read about ", word.lowercase()))
                .filter { (_, taken) -> taken != word }
        }
        assertEquals(emptyList(), changed)
    }

    @Test
    fun `a slip in one is put right by itself only where nothing else is likely`() {
        assertEquals("ChatGPT", atSpace("I asked ", "chatgtp"))
        assertEquals("situationship", atSpace("I read about ", "situatoinship"))
        assertEquals("doomscrolling", atSpace("I was ", "doomscrollimg"))
        assertEquals("biosecurity", atSpace("I read about ", "biosecurty"))
        assertEquals("Mamdani", atSpace("I read about ", "Mamdnai"))
        // It may as well be somebody else's name.
        val strip = candidates("I read about ", "Mamdami")
        assertTrue(strip.any { it.text.toString() == "Mamdani" }, "${strip.map { it.text }}")
        assertFalse(strip.any { it.isEligibleForAutoCommit }, "${strip.first().text}")
    }

    @Test
    fun `one that is a letter from a common word is not taken for it, whatever the words around it say`() {
        fun revised(before: String, typed: String, next: String): String? {
            val text = "$before$typed $next"
            val composing = EditorRange(text.length - next.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content) }?.revised
        }
        runBlocking { provider.readApostropheTables().join() }
        assertEquals("nothing", revised("There is ", "noting", "wrong"), "what these words do to a slip")
        for ((before, typed, next) in listOf(
            Triple("Do not ", "yeet", "the"), Triple("Have you done it ", "yeet", "or"), Triple("We were ", "talkin", "about"),
            Triple("We are ", "movin", "to"), Triple("There is ", "nothin", "wrong"), Triple("I am ", "lovin", "it"),
            Triple("I was ", "lookin", "at"), Triple("They were ", "playin", "with"), Triple("he was ", "runnin", "for"),
            Triple("what are you ", "doin", "here"), Triple("I was ", "livin", "in"), Triple("We are ", "comin", "to"),
        )) {
            assertEquals(typed, atSpace(before, typed))
            assertEquals(null, revised(before, typed, next), "$before$typed $next")
        }
    }

    @Test
    fun `they can be swiped`() {
        val swiped = runBlocking { provider.getListOfWords(Subtype.DEFAULT) }.toSet()
        assertEquals(emptyList(), added.filterNot { it in swiped })
    }
}
