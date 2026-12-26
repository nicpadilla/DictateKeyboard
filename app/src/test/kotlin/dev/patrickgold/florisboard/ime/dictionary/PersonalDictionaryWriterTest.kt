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

import dev.patrickgold.florisboard.lib.FlorisLocale
import kotlin.test.Test
import kotlin.test.assertEquals

/** Taking a learned word out of the personal dictionary again. */
class PersonalDictionaryWriterTest {
    private fun entry(id: Long, word: String, locale: String?) =
        UserDictionaryEntry(id = id, word = word, freq = 255, locale = locale, shortcut = null)

    private val dao = UserDictionaryInMemory(
        entry(1, "nextcloud", FlorisLocale.from("en", "US").localeTag()),
        entry(2, "Nextcloud", null),
        entry(3, "Nextcloud", FlorisLocale.from("de", "DE").localeTag()),
        entry(4, "nextclouds", null),
        entry(5, "O’Shea", FlorisLocale.from("en", "GB").localeTag()),
    )

    private fun left() = dao.entries.map { it.id }

    @Test
    fun removingPromotedWordsReadsTheDictionaryOnce() {
        fun promoted(word: String) = LearnedWordEntry(
            word = word, key = word.lowercase(), lang = "en", count = 3, lastUsed = 1, promoted = true,
        )
        PersonalDictionaryWriter.removeWords(dao, listOf(promoted(" NextCloud "), promoted("O'SHEA")))
        assertEquals(listOf(3L, 4L), left())
        assertEquals(1, dao.reads)
    }

    @Test
    fun `it goes in every spelling and for every English, not for another language`() {
        PersonalDictionaryWriter.removeWord(dao, "NextCloud", "en")
        assertEquals(listOf(3L, 4L, 5L), left())
        PersonalDictionaryWriter.removeWord(dao, "O'Shea", "en")
        assertEquals(listOf(3L, 4L), left())
    }

    @Test
    fun `whether a word still stands there is asked by its language, or by none`() {
        fun held(word: String, lang: String?) = PersonalDictionaryWriter.entriesOf(dao, word, lang).map { it.id }
        assertEquals(listOf(1L, 2L), held("Nextcloud", "en"))
        assertEquals(listOf(2L), held("nextcloud", "fr"))
        assertEquals(listOf(1L, 2L, 3L), held("nextcloud", null))
        assertEquals(emptyList(), held("rclone", null))
        assertEquals(listOf("en", null, "de"), dao.entries.take(3).map(PersonalDictionaryWriter::langOf))
    }
}
