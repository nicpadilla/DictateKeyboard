/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.dictionary

import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the learned words' transactions make of their rows. */
class LearnedWordsDaoTest {
    private val dao = LearnedWordsInMemory()
    private var now = 1_000L

    private fun type(vararg words: String, lang: String = "en") = runBlocking {
        for (word in words) dao.noteWord(word, DictFold.foldKey(lang, word), lang, weight = 1, now = now++)
    }

    private fun follow(prev: String, word: String, lang: String = "en") =
        runBlocking { dao.noteBigram(prev, word, lang, now++) }

    private fun forget(word: String, lang: String = "en") =
        runBlocking { dao.forgetWord(lang, DictFold.foldKey(lang, word), word) }

    private fun promote(word: String) = runBlocking { dao.setPromoted(dao.words.single { it.word == word }.id, true) }

    // ── Spelling ─────────────────────────────────────────────────────────────────────────────────────────

    private fun spelled(vararg typed: String, lang: String = "en"): String {
        dao.words.clear()
        type(*typed, lang = lang)
        val row = dao.words.single()
        assertEquals(typed.size, row.count)
        return row.word
    }

    @Test
    fun `the capital of a sentence start or of a text in capitals is not kept`() {
        assertEquals("nextcloud", spelled("nextcloud", "nextcloud", "Nextcloud"))
        assertEquals("nextcloud", spelled("Nextcloud", "nextcloud", "Nextcloud"))
        assertEquals("rclone", spelled("rclone", "rclone", "RCLONE"))
        assertEquals("rclone", spelled("RCLONE", "Rclone", "rclone"))
        assertEquals("Szymanska", spelled("Szymanska", "SZYMANSKA"))
        assertEquals("rPi", spelled("rPi", "RPi"))
    }

    @Test
    fun `a capital that tells is kept, and so is the spelling typed last`() {
        assertEquals("Szymanska", spelled("Szymanska", "Szymanska", "Szymanska"))
        assertEquals("NextCloud", spelled("nextcloud", "Nextcloud", "NextCloud"))
        assertEquals("GKE", spelled("GKE", "GKE"))
        assertEquals("O'Shea", spelled("o'shea", "O'Shea"))
    }

    @Test
    fun `other languages keep the spelling typed last`() {
        assertEquals("Fahrradkeller", spelled("fahrradkeller", "Fahrradkeller", lang = "de"))
        assertEquals("fahrradkeller", spelled("Fahrradkeller", "fahrradkeller", lang = "de"))
    }

    // ── Forgetting ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a word is forgotten in whatever capitals it is shown`() {
        type("NextCloud")
        assertEquals(ForgetOutcome.FORGOTTEN, forget("nextcloud"))
        assertTrue(dao.words.isEmpty())
        type("jellyfin", "jellyfin", "jellyfin")
        promote("jellyfin")
        // At the start of a sentence the strip shows it with a capital.
        assertEquals(ForgetOutcome.WAS_PROMOTED, forget("Jellyfin"))
        assertTrue(dao.words.isEmpty())
    }

    @Test
    fun `nothing is said to be forgotten where nothing was learned`() {
        type("nextcloud")
        assertEquals(ForgetOutcome.NOTHING, forget("Kowalczyk"))
        assertEquals(ForgetOutcome.NOTHING, forget("nextcloud", lang = "de"))
        assertEquals(1, dao.words.size)
    }

    @Test
    fun `a forgotten word is not offered after another any more`() {
        type("nextcloud")
        follow("use", "nextcloud")
        follow("use", "rclone")
        follow("nextcloud", "again")
        follow("the", "Nextcloud", lang = "de")
        forget("Nextcloud")
        assertEquals(listOf("use rclone", "the Nextcloud"), dao.pairs.map { "${it.prev} ${it.word}" })
    }

    @Test
    fun `a listed word offered for a learned pair is forgotten as its pair`() {
        follow("blue", "shirt")
        follow("shirt", "pocket")
        assertEquals(ForgetOutcome.FORGOTTEN, forget("shirt"))
        assertEquals(listOf("shirt pocket"), dao.pairs.map { "${it.prev} ${it.word}" })
    }

    @Test
    fun `the languages are those of the words and of the pairs`() {
        type("nextcloud")
        follow("das", "Wetter", lang = "de")
        assertEquals(setOf("en", "de"), runBlocking { dao.languages() }.toSet())
    }
}
