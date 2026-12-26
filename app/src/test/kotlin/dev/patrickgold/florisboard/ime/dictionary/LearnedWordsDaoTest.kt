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
        runBlocking { dao.forgetWord(lang, DictFold.foldKey(lang, word)) }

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
    fun `nor is one that begins with an umlaut, is Cyrillic or has the other apostrophe`() {
        follow("mir", "Übelst", lang = "de")
        follow("ganz", "übelst", lang = "de")
        forget("Übelst", lang = "de")
        follow("в", "Москве", lang = "ru")
        forget("москве", lang = "ru")
        follow("ask", "O’Shea")
        follow("tell", "O'Shea")
        forget("O'Shea")
        assertEquals(emptyList(), dao.pairs)
    }

    @Test
    fun `a word learned after very many others is forgotten after all of them`() {
        for (i in 1..1200) follow("word$i", "again")
        forget("Again")
        assertEquals(emptyList(), dao.pairs)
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

    // ── Backup ───────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun pruningSparesPromotedWordsAndExpiresSingleSightingsFirst() {
        val now = 1000L * 86_400
        fun entry(id: Long, daysOld: Int, count: Int, promoted: Boolean = false) =
            LearnedWordEntry(id, "word$id", "word$id", "en", count, now - 86_400L * daysOld, promoted)
        val words = listOf(
            entry(1, 900, 1, promoted = true), entry(2, 30, 1), entry(3, 31, 1),
            entry(4, 31, 2), entry(5, 450, 2), entry(6, 600, 3, promoted = true),
        )
        assertEquals(listOf(3L, 5L), LearnedWordsStore.wordsToPrune(words, now))
        val full = (1L..LearnedWordsStore.MAX_WORDS_PER_LANG.toLong()).map { entry(it + 6, 0, 3) }
        assertEquals(listOf(3L, 5L, 2L, 4L), LearnedWordsStore.wordsToPrune(words + full, now))
    }

    @Test
    fun aGroupForgetsPairsOnBothSidesOnceAndOnlyInItsLanguage() = runBlocking {
        type("O'Shea", "Nextcloud", "Keep")
        type("Nextcloud", lang = "de")
        val selected = dao.words.filter { it.word != "Keep" }
        dao.setPromoted(selected.first().id, true)
        dao.retitleWord(selected.first().id, "O’Shea")
        follow("see", "O’Shea")
        follow("o'shea", "later")
        follow("nextcloud", "O'Shea")
        follow("use", "NEXTCLOUD")
        follow("use", "Nextcloud", "de")
        follow("please", "Keep")

        val removed = dao.forgetWords("en", selected)
        assertEquals(listOf("O’Shea", "Nextcloud"), removed.map { it.word })
        assertEquals(listOf("O’Shea"), removed.filter { it.promoted }.map { it.word })
        assertEquals(listOf("Keep", "Nextcloud"), dao.words.map { it.word })
        assertEquals(listOf("de Nextcloud", "en Keep"), dao.pairs.map { "${it.lang} ${it.word}" })
        assertEquals(1, dao.pairReads)
        assertEquals(emptyList(), dao.forgetWords("en", selected))
    }

    @Test
    fun aStaleSelectionCannotForgetAReplacementOrARelearnedWord() = runBlocking {
        type("Old", "Fresh")
        val selected = dao.words.toList()
        dao.words[0] = selected[0].copy(word = "Replacement", key = "replacement")
        dao.words[1] = selected[1].copy(id = 99)
        follow("just", "Fresh")
        assertEquals(emptyList(), dao.forgetWords("en", selected))
        assertEquals(listOf("Replacement", "Fresh"), dao.words.map { it.word })
        assertEquals("Fresh", dao.pairs.single().word)
    }

    @Test
    fun largeRemovalsAndKeyMergesFitInDatabaseStatements() = runBlocking {
        val size = 1_207
        for (i in 1..size) {
            val id = i.toLong()
            dao.words += LearnedWordEntry(id, "Water$i", "water$i", "en", 1, id)
            dao.pairs += LearnedBigramEntry(id, "water$i", "again", "en", 1, id)
        }
        val selected = dao.words.take(1_100)
        assertEquals(selected, dao.forgetWords("en", selected))
        assertEquals(size - selected.size, dao.words.size)
        assertEquals(size - selected.size, dao.pairs.size)

        dao.words.addAll(selected)
        dao.pairs.addAll(selected.map { LearnedBigramEntry(it.id, it.key, "again", "en", 1, it.lastUsed) })
        dao.refold { _, _ -> "water" }
        assertEquals(size, dao.words.single().count)
        assertEquals(size, dao.pairs.single().count)
        assertEquals("water", dao.words.single().key)
        assertEquals("water", dao.pairs.single().prev)
    }

    @Test
    fun restoringAPairKeepsTheHigherCountAndTheLaterDateIndependently() = runBlocking {
        suspend fun restore(count: Int, time: Long) {
            val pair = LearnedBigramEntry(prev = "Call", word = "Eloise", lang = "en", count = count, lastUsed = time)
            dao.merge(emptyList(), listOf(pair), DictFold::foldKey)
        }
        fun expect(count: Int, time: Long) {
            val pair = dao.pairs.single()
            assertEquals("call", pair.prev)
            assertEquals("Eloise", pair.word)
            assertEquals(count, pair.count)
            assertEquals(time, pair.lastUsed)
        }
        repeat(3) { restore(1, 12) }
        expect(1, 12)
        restore(9, 8)
        expect(9, 12)
        restore(2, 15)
        expect(9, 15)
        dao.noteBigram("call", "Eloise", "en", 16)
        expect(10, 16)
    }

    @Test
    fun `what a backup holds is filed under the keys of today`() {
        val fold = { lang: String, word: String -> DictFold.foldKey(lang, word) }
        type("O'Shea")
        // As a version of the keyboard wrote them that still told the two kinds of apostrophe apart.
        val words = listOf(
            LearnedWordEntry(7, "O’Shea", "o’shea", "en", count = 5, lastUsed = 10, promoted = true),
            LearnedWordEntry(8, "D’Souza", "d’souza", "en", count = 2, lastUsed = 20),
        )
        val pairs = listOf(LearnedBigramEntry(9, "d’souza", word = "said", lang = "en", count = 3, lastUsed = 20))
        runBlocking { dao.merge(words, pairs, fold) }
        val rows = dao.words.associateBy { it.key }
        assertEquals(setOf("o'shea", "d'souza"), rows.keys)
        assertEquals("O'Shea", rows.getValue("o'shea").word, "typed after the backup was made")
        assertEquals(5, rows.getValue("o'shea").count)
        assertTrue(rows.getValue("o'shea").promoted)
        assertEquals("D’Souza", rows.getValue("d'souza").word)
        assertEquals("d'souza", dao.pairs.single().prev)
        // Restored a second time, it adds no rows.
        runBlocking { dao.merge(words, pairs, fold) }
        assertEquals(2 to 1, dao.words.size to dao.pairs.size)
    }
}
