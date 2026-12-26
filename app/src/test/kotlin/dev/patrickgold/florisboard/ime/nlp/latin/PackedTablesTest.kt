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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The packs that ship against the text tables they were made of, entry by entry and in both directions: the keyboard
 * reads only the packs, so a table that is changed without them changes nothing on the phone. And how a pack is read,
 * and refused.
 */
class PackedTablesTest {
    private fun packFile(name: String) = ShippedHost.assetFile("${PackedTables.DIRECTORY}/$name")

    private val shipped = PackedTables { path -> ShippedHost.assetFile(path).inputStream() }

    private val disagree = "the packs and the text tables disagree: run python3 tools/glide-dict/pack_tables.py"

    /** For two that are too large to print. */
    private fun <T> assertSameEntries(expected: Collection<T>, actual: Collection<T>, what: String) {
        assertEquals(expected.size, actual.size, "$what: how many. If they changed, $disagree")
        val there = actual.iterator()
        for ((i, entry) in expected.withIndex()) assertEquals(entry, there.next(), "$what, entry $i: $disagree")
    }

    // ── The word lists ───────────────────────────────────────────────────────────────────────────────────────────

    private fun checkWords(lang: String) {
        val list = SourceTables.words(lang)
        val packed = assertNotNull(runBlocking { shipped.words(lang) })
        val index = LowerIndex.of(lang, list)
        assertTrue(!DictFold.hasNonTrivialFold(lang), "a pack is searched by the words in small letters")

        val ranked = list.entries.sortedByDescending { it.value }.map { it.key }
        assertSameEntries(ranked, packed.ranked, "$lang words by frequency")
        assertSameEntries(list.toList(), packed.byWord.toList(), "$lang words as listed")
        for ((word, frequency) in list) {
            assertEquals(frequency, packed.byWord[word], "$word: $disagree")
            val key = word.lowercase()
            assertEquals(index.freq[key], packed.index.freq[key], key)
            assertEquals(index.canonical[key], packed.index.canonical[key], key)
            assertEquals(index.placeOf(key), packed.index.placeOf(key), key)
            if (word != key) assertNull(packed.byWord[key], "$key is not how it is written")
        }
        for (key in listOf("", "a a", "zzyzxqk", "\u0131", "\u4e16", "tuesda", "tuesdayy")) {
            assertEquals(index.freq[key], packed.index.freq[key], key)
            assertEquals(key in index.canonical, key in packed.index.canonical, key)
            assertEquals(-1, packed.index.placeOf(key), key)
        }
        assertEquals(index.freq.size, packed.index.freq.size)
        assertEquals(index.freq.keys, packed.index.freq.keys, "walked, too")
        assertEquals(index.canonical.values.toSet(), packed.index.canonical.values.toSet())
        assertEquals(index.variants, packed.index.variants)
        assertEquals(index.knowsCase, packed.index.knowsCase)
        assertEquals(index.alphabet.toList(), packed.index.alphabet.toList(), "the order edits are made in, too")

        val sorted = index.freq.keys.toTypedArray().apply { sort() }
        assertSameEntries(sorted.asList(), sorted.indices.map { packed.prefixIndex.words.wordAt(it) }, "$lang keys")
        assertContentEquals(IntArray(sorted.size) { index.freq.getValue(sorted[it]) }, packed.prefixIndex.freqs)

        // Counted by the packer, which has to count as the keyboard does.
        val letters = LetterModel(sorted.asList())
        for (one in 'a'..'z') for (two in 'a'..'z') for (three in 'a'..'z') {
            for (string in listOf("$one$two", "$one$two$three")) {
                assertEquals(letters.meanLog(string), packed.prefixIndex.letters.meanLog(string), "$string: $disagree")
            }
        }

        val order = ListPrefixOrder(ranked, keys = null)
        val rng = Random(20_261_222)
        repeat(2_000) {
            val word = ranked[rng.nextInt(ranked.size)].let { word -> word.take(1 + rng.nextInt(word.length)) }
            val prefix = when (it % 4) {
                0 -> word
                1 -> word.uppercase()
                2 -> word.dropLast(1) + "qx\u0131\u017f\u00b5\u4e16".random(rng)
                else -> word.replaceFirstChar { first -> first.uppercaseChar() }
            }
            val limit = if (it % 2 == 0) 1024 else 3
            assertEquals(
                order.ranksStartingWith(prefix, limit)?.toList(),
                packed.prefixOrder.ranksStartingWith(prefix, limit)?.toList(),
                "'$prefix', $limit at most",
            )
        }
    }

    @Test
    fun `the English words are those of the list`() = checkWords("en")

    @Test
    fun `the German words are those of the list`() = checkWords("de")

    // ── What follows a word ──────────────────────────────────────────────────────────────────────────────────────

    /** [packed] holds [name] and, of how sentences begin, the keys of [starts]. */
    private fun checkCounts(name: String, packed: NgramIndex, starts: (String) -> Boolean = { false }) {
        val counts = SourceTables.counts(name) + SourceTables.counts("en_sentence_starts.txt").filterKeys(starts)
        val parsed = NgramIndex.parse(counts.entries.joinToString("\n") { (key, count) -> "$key\t$count" })
        assertEquals(counts.size, packed.size, "$name: $disagree")
        val histories = LinkedHashSet<String>()
        for ((key, count) in counts) {
            assertEquals(count.toLong(), packed.countOf(key), "$name, $key: $disagree")
            assertEquals(parsed.spellingOf(key), packed.spellingOf(key), key)
            if (' ' in key) histories.add(key.substringBeforeLast(' '))
        }
        for (history in histories) {
            assertEquals(parsed.topContinuations(history, 32), packed.topContinuations(history, 32), history)
        }
        // Search long rows, short rows and the first and last matches within each.
        val sample = histories.filterIndexed { i, _ -> i % 173 == 0 }.toSet() + setOf("the", "in the", "<s>")
        val rows = counts.entries.filter { ' ' in it.key && it.key.substringBeforeLast(' ') in sample }
            .groupBy { it.key.substringBeforeLast(' ') }
        for ((history, row) in rows) {
            val all = row.sortedBy { it.key }.sortedByDescending { it.value }.map { it.key.substringAfterLast(' ') }
            val prefixes = listOf(all.first().take(1), all.last().take(2), all.last(), "zzxyz", "é")
            for (prefix in prefixes) {
                val expected = all.filter { it.startsWith(prefix) }.take(3)
                assertEquals(expected, parsed.topContinuations(history, 3, prefix), "$history $prefix")
                assertEquals(expected, packed.topContinuations(history, 3, prefix), "$history $prefix")
            }
        }
        val first = counts.keys.first { ' ' in it }
        val absent = listOf("zzyzxqk", "zzyzxqk the", "the zzyzxqk", "$first ", " $first", "$first zzyzxqk", "\u4e16 a")
        for (key in absent + "" + " ") {
            assertEquals(parsed.countOf(key), packed.countOf(key), "'$key'")
            assertEquals(parsed.spellingOf(key), packed.spellingOf(key), "'$key'")
            assertEquals(parsed.topContinuations(key, 3), packed.topContinuations(key, 3), "'$key'")
        }
        assertEquals(emptyList(), packed.topContinuations(histories.first(), 0))
    }

    @Test
    fun `packed prefix comparisons follow unsigned byte order and stop at a word boundary`() {
        val bytes = "aété🍎".toByteArray()
        val strings = PackedStrings(bytes, intArrayOf(0, 1, 6, bytes.size))
        assertTrue(strings.comparePrefix(0, "aé".toByteArray()) < 0)
        assertTrue(strings.comparePrefix(1, "a".toByteArray()) > 0)
        assertEquals(0, strings.comparePrefix(1, "ét".toByteArray()))
        assertTrue(strings.comparePrefix(1, "🍎".toByteArray()) < 0)
        assertEquals(0, strings.comparePrefix(2, "🍎".toByteArray()))
    }

    @Test
    fun `the pairs, the triples and the totals are those counted`() {
        val context = assertNotNull(shipped.context)
        checkCounts("en_bigrams.txt", context.pairs) { ' ' in it }
        checkCounts("en_trigrams.txt", context.triples)
        checkCounts("en_history_totals.txt", context.totals) { ' ' !in it }
    }

    // ── Misspellings and rare forms ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the misspellings and the rare forms are those listed`() {
        val fixes = assertNotNull(shipped.fixes)
        val text = EvalKeyboard.dictFile("en_corrections.txt").readText()
        val table = SourceTables.corrections(text)
        for ((typed, fix) in table + EnglishTypingCorrections.HAND_PICKED.fixes) {
            assertEquals(fix, fixes.corrections.fixes[typed], "$typed: $disagree")
        }
        assertEquals((table + EnglishTypingCorrections.HAND_PICKED.fixes).size, fixes.corrections.fixes.size, disagree)
        assertEquals(SourceTables.lowerCaseOnly(text), fixes.corrections.lowerCaseOnly, disagree)
        assertTrue("carmel" in fixes.corrections.lowerCaseOnly && "teh" !in fixes.corrections.lowerCaseOnly)

        val rare = SourceTables.rareForms()
        assertEquals(rare.size, fixes.rareForms.size, "rare forms: $disagree")
        assertEquals(rare.toSet(), List(rare.size) { fixes.rareForms.stringAt(it) }.toSet())
        for (form in rare) assertTrue(fixes.rareForms.placeOf(form) >= 0, "$form: $disagree")
        assertEquals(-1, fixes.rareForms.placeOf("the"))
    }

    // ── The apostrophe pairs ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the windows are those of the file`() {
        val packed = assertNotNull(shipped.apostrophes)
        val windows = SourceTables.counts("en_apostrophe_windows.txt")
        assertEquals(windows.size, packed.size, disagree)
        for ((key, count) in windows) assertEquals(count.toLong(), packed.countOf(key), "$key: $disagree")
        val absent = listOf("L the zzyzxqk", "S the were", "X the were", "S zzyzxqk were going", "L going were x")
        for (key in absent + "" + "L" + "L the") assertEquals(0L, packed.countOf(key), key)
    }

    // ── What ships ───────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `nothing ships twice, as a pack and as text`() {
        val files = packFile("en_words.bin").parentFile.listFiles()!!.toList()
        val shipped = files.map { it.name }.toSet()
        val packed = EvalKeyboard.dictFile("en.json").parentFile.list()!!.toSet()
        assertEquals(emptySet(), shipped intersect packed, "a pack's text belongs in ${EvalKeyboard.PACKED_FROM} alone")
        assertEquals(emptyList(), shipped.filter { it.endsWith(".json") }, "a word list that ships is packed")
        assertEquals(PackedTables.languagesOf(shipped), GlideDictionaryCatalog.BUNDLED, "none of them is downloaded")
        // Parsing a larger one would hold up the first word, and what it makes of the text takes several times as much
        // memory: pack_tables.py is to write it into a pack. The spellings left as typed are searched as the text they
        // are.
        assertEquals(
            emptyList(),
            files.filter { it.extension != "bin" && it.length() > 100_000 }.map { it.name } - PackedTables.LEFT_AS_TYPED,
            "a text this large is packed",
        )
    }

    // ── Reading a pack ───────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `strings are found by their letters, whatever those take in the file`() {
        // By the bytes of their UTF-8.
        val sorted = listOf("a", "ab", "caf\u00e9", "camera\u2019s", "z", "\u00fc", "\u4e16")
        val strings = PackInput.read(PackWriter('T').strings(*sorted.toTypedArray()).open(), 'T') { it.strings() }
        assertEquals(sorted, List(strings.size) { strings.stringAt(it) })
        assertEquals(sorted.indices.toList(), sorted.map { strings.placeOf(it) })
        assertEquals(sorted.indices.toList(), sorted.map { strings.placeOf("x $it y", 2, 2 + it.length) }, "in a text")
        for (absent in listOf("", "b", "caf", "caf\u00e8", "camera's", "camera\u2019", "\u4e17")) {
            assertEquals(-1, strings.placeOf(absent), absent)
        }
    }

    @Test
    fun `numbers go up to what their bytes hold, over as many reads as the file takes`() {
        val many = IntArray(70_000) { it * 31_337 }
        val row = (0 until 65_536 step 2).toList()
        val pack = PackWriter('T').ints(*many).rows(emptyList(), row, listOf(65_535)).shorts(-32_768, 32_767).bytes(255)
        // A stream gives what it has, which is seldom what was asked for.
        val dripping = object : java.io.FilterInputStream(pack.open()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, 1_000))
        }
        PackInput.read(dripping, 'T') { input ->
            assertContentEquals(many, input.ints(many.size))
            val rows = input.rows(3)
            assertEquals(row.size + 1, rows.size)
            assertEquals(listOf(-1, 0, row.size - 1, -1), listOf(1, 0, 65_534, 65_535).map { rows.placeOf(1, it) })
            assertEquals(row.size, rows.placeOf(2, 65_535))
            assertEquals(listOf(-1, -1, -1), listOf(rows.placeOf(0, 0), rows.placeOf(-1, 0), rows.placeOf(1, -1)))
            assertContentEquals(shortArrayOf(-32_768, 32_767), input.shorts(2))
            assertContentEquals(byteArrayOf(-1), input.bytes(1))
        }
    }

    @Test
    fun `a file that is not what it should be is refused`() {
        val whole = packFile("en_fixes.bin").readBytes()
        fun read(bytes: ByteArray, kind: Char = 'F') = PackInput.read(ByteArrayInputStream(bytes), kind, ::PackedFixes)
        read(whole)
        assertFailsWith<IOException>("cut off") { read(whole.copyOf(whole.size - 1)) }
        assertFailsWith<IOException>("empty") { read(ByteArray(0)) }
        assertFailsWith<IOException>("with something behind it") { read(whole + 0) }
        assertFailsWith<IOException>("another kind") { read(packFile("en_context.bin").readBytes()) }
        assertFailsWith<IOException>("no pack at all") { read("teh\tthe\n".toByteArray()) }
        val negative = whole.copyOf().also { it[8] = -1 }
        assertFailsWith<IOException>("a count below nothing") { read(negative) }
    }

    @Test
    fun `a pack is read once, and one that failed again only when asked to`() {
        val opened = ArrayList<String>()
        var failing = true
        val packs = PackedTables { path ->
            opened.add(path.substringAfterLast('/'))
            if (failing) throw OutOfMemoryError("not now")
            ShippedHost.assetFile(path).inputStream()
        }
        repeat(3) {
            assertNull(packs.fixes)
            assertNull(packs.leftAsTyped)
            assertNull(runBlocking { packs.words("de") })
        }
        val files = listOf("en_fixes.bin", "en_left_as_typed.txt", "de_words.bin")
        assertEquals(files, opened, "not at every key press")
        failing = false
        assertNull(packs.fixes)
        assertNull(packs.leftAsTyped)
        packs.retryFailed()
        val fixes = assertNotNull(packs.fixes)
        val leftAsTyped = assertNotNull(packs.leftAsTyped)
        val words = assertNotNull(runBlocking { packs.words("de") })
        assertTrue(leftAsTyped.always("tryna"))
        packs.retryFailed()
        assertSame(fixes, packs.fixes)
        assertSame(leftAsTyped, packs.leftAsTyped)
        assertSame(words, runBlocking { packs.words("de") })
        assertEquals(files + files, opened)
    }

    @Test
    fun `a letter that waits for the word list gives up when the next one takes its place`() {
        val opened = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val packs = PackedTables { path ->
            opened.countDown()
            assertTrue(gate.await(60, TimeUnit.SECONDS), "nobody let it be read")
            ShippedHost.assetFile(path).inputStream()
        }
        val scope = CoroutineScope(Dispatchers.Default)
        val reading = scope.async { packs.words("en") }
        assertTrue(opened.await(20, TimeUnit.SECONDS))
        try {
            runBlocking {
                withTimeout(20_000) {
                    val letters = List(64) { scope.launch { packs.words("en") } }
                    // More of them than there are threads: were each to hold one, this would never get its own.
                    scope.launch { yield() }.join()
                    letters.forEach { it.cancel() }
                    letters.forEach { it.join() }
                }
            }
        } finally {
            gate.countDown()
        }
        assertNotNull(runBlocking { reading.await() })
    }
}
