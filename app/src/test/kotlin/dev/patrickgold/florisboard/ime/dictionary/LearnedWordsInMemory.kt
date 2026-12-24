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

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import java.lang.reflect.Proxy

/** The learned words' tables without a database: each query as its SQL reads, to test the transactions with. */
internal class LearnedWordsInMemory : LearnedWordsDao() {
    val words = ArrayList<LearnedWordEntry>()
    val pairs = ArrayList<LearnedBigramEntry>()
    private var nextId = 1L

    private fun change(id: Long, to: (LearnedWordEntry) -> LearnedWordEntry) =
        words.replaceAll { if (it.id == id) to(it) else it }

    override suspend fun wordsFor(lang: String) = words.filter { it.lang == lang }
    override fun allAsFlow(): Flow<List<LearnedWordEntry>> = flowOf(words)
    override suspend fun allWords() = words.toList()
    override suspend fun findWordByKey(lang: String, key: String) = words.find { it.lang == lang && it.key == key }
    override suspend fun retitleWord(id: Long, word: String) = change(id) { it.copy(word = word) }

    override suspend fun insertWord(entry: LearnedWordEntry): Long {
        if (findWordByKey(entry.lang, entry.key) != null) return -1
        words += entry.copy(id = nextId)
        return nextId++
    }

    override suspend fun bumpWord(id: Long, weight: Int, now: Long) =
        change(id) { it.copy(count = it.count + weight, lastUsed = now) }

    override suspend fun setWordCount(id: Long, count: Int, now: Long) =
        change(id) { it.copy(count = count, lastUsed = now) }

    override suspend fun setPromoted(id: Long, promoted: Boolean) = change(id) { it.copy(promoted = promoted) }
    override suspend fun deleteWord(id: Long) = deleteWordsById(listOf(id))
    override suspend fun languages() = (words.map { it.lang } + pairs.map { it.lang }).distinct()
    override suspend fun deleteAllWords() = words.clear()

    override suspend fun deleteUnpromotedWords() {
        words.removeAll { !it.promoted }
    }

    override suspend fun deleteWords(lang: String, ids: List<Long>) {
        words.removeAll { it.lang == lang && it.id in ids }
    }

    override suspend fun bigramsFor(lang: String) = pairs.filter { it.lang == lang }
    override suspend fun allBigrams() = pairs.toList()

    override suspend fun findBigram(lang: String, prev: String, word: String) =
        pairs.find { it.lang == lang && it.prev == prev && it.word == word }

    override suspend fun insertBigram(entry: LearnedBigramEntry): Long {
        if (findBigram(entry.lang, entry.prev, entry.word) != null) return -1
        pairs += entry.copy(id = nextId)
        return nextId++
    }

    override suspend fun bumpBigram(id: Long, now: Long) =
        pairs.replaceAll { if (it.id == id) it.copy(count = it.count + 1, lastUsed = now) else it }

    override suspend fun deleteBigram(id: Long) = deleteBigramsById(listOf(id))

    override suspend fun deletePairsOffering(lang: String, word: String): Int {
        val before = pairs.size
        pairs.removeAll { it.lang == lang && it.word.equals(word, ignoreCase = true) }
        return before - pairs.size
    }

    override suspend fun deletePairsAfter(lang: String, prev: String): Int {
        val before = pairs.size
        pairs.removeAll { it.lang == lang && it.prev == prev }
        return before - pairs.size
    }

    override suspend fun deleteAllBigrams() = pairs.clear()

    override suspend fun updateWords(entries: List<LearnedWordEntry>) =
        entries.forEach { entry -> change(entry.id) { entry } }

    override suspend fun updateBigrams(entries: List<LearnedBigramEntry>) =
        entries.forEach { entry -> pairs.replaceAll { if (it.id == entry.id) entry else it } }

    override suspend fun deleteWordsById(ids: List<Long>) {
        words.removeAll { it.id in ids }
    }

    override suspend fun deleteBigramsById(ids: List<Long>) {
        pairs.removeAll { it.id in ids }
    }
}

/** A user dictionary without a database: [queryAll] and the writes, and an error for any other question. */
internal class UserDictionaryInMemory(vararg entries: UserDictionaryEntry) : UserDictionaryDao by notAsked() {
    val entries = entries.toMutableList()

    override fun queryAll(): List<UserDictionaryEntry> = entries.toList()

    override fun insert(entry: UserDictionaryEntry) {
        entries += entry
    }

    override fun delete(entry: UserDictionaryEntry) {
        entries.removeAll { it.id == entry.id }
    }

    private companion object {
        fun notAsked(): UserDictionaryDao = Proxy.newProxyInstance(
            UserDictionaryDao::class.java.classLoader, arrayOf(UserDictionaryDao::class.java),
        ) { _, method, _ -> error("${method.name} is not to be asked here") } as UserDictionaryDao
    }
}
