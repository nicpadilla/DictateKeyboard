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

import dev.patrickgold.florisboard.lib.devtools.flogError
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * The word lists and English tables that ship in the APK, each a file of arrays packed beforehand by
 * `tools/glide-dict/pack_tables.py` and searched here as it lies there.
 *
 * As text these tables were parsed on the phone into maps and lists: some 40 MB of memory for English, and seconds on a
 * slow phone before the first slip could be corrected. Reading a pack is copying it, and it takes a quarter of that
 * memory. A downloaded list is still read as text ([LatinLanguageProvider]).
 *
 * Each pack is read once, by whoever asks for it first. One that could not be read answers null, so that its part of
 * the keyboard does without, and is tried again only after [retryFailed]: a phone short of memory at one moment gets
 * its corrections back, and a file that is broken for good is not opened at every key press.
 *
 * @param open opens the asset at a path; it may throw.
 */
internal class PackedTables(private val open: (path: String) -> InputStream) {

    private inner class Table<T : Any>(private val name: String, private val read: (InputStream) -> T) {
        @Volatile
        var ifRead: T? = null
            private set

        @Volatile
        var failed = false
            private set

        fun get(): T? = ifRead ?: if (failed) null else synchronized(this) { ifRead ?: if (failed) null else readNow() }

        private fun readNow(): T? = try {
            open("$DIRECTORY/$name").use(read).also { ifRead = it }
        } catch (e: Throwable) {
            // Throwable, because the likeliest of them is a lack of memory.
            flogError { "$name: $e" }
            failed = true
            null
        }

        fun retryIfFailed() {
            failed = false
        }
    }

    private fun <T : Any> pack(name: String, kind: Char, read: (PackInput) -> T) =
        Table(name) { PackInput.read(it, kind, read) }

    private val wordLists = ConcurrentHashMap<String, Table<PackedWords>>()
    private val contextPack = pack("en_context.bin", 'C', ::PackedContext)
    private val fixesPack = pack("en_fixes.bin", 'F', ::PackedFixes)
    private val apostrophesPack = pack("en_apostrophes.bin", 'A', ::PackedWindows)

    /** The one that ships as text, because it is searched as it lies there: packed it would only be larger. */
    private val leftAsTypedText = Table(LEFT_AS_TYPED) { text ->
        LeftAsTyped.parse(text.readBytes()).also { if (it === LeftAsTyped.EMPTY) throw IOException("no such table") }
    }

    /** What another language in the text is known by, as text because it is small. */
    private val otherLanguagesText = Table(OTHER_LANGUAGES) { text ->
        OtherLanguages.parse(text.reader().readText()).also {
            if (it === OtherLanguages.EMPTY) throw IOException("no such table")
        }
    }

    private val wordListReading = Mutex()

    /**
     * [lang]'s word list. Every letter typed while it is being read waits here for it, and most of them for nothing,
     * since the next letter takes their question back: so they wait without holding a thread, and end when they are
     * cancelled.
     */
    suspend fun words(lang: String): PackedWords? {
        val pack = wordLists.getOrPut(lang) { pack("$lang$WORD_LIST_SUFFIX", 'W') { PackedWords(lang, it) } }
        return pack.ifRead ?: wordListReading.withLock { pack.get() }
    }

    val context: PackedContext? get() = contextPack.get()

    val fixes: PackedFixes? get() = fixesPack.get()

    val apostrophes: PackedWindows? get() = apostrophesPack.get()

    val leftAsTyped: LeftAsTyped? get() = leftAsTypedText.get()

    val otherLanguages: OtherLanguages? get() = otherLanguagesText.get()

    /** [otherLanguages] for whoever cannot wait for the file. */
    val otherLanguagesIfRead: OtherLanguages? get() = otherLanguagesText.ifRead

    private val asked
        get() = wordLists.values + contextPack + fixesPack + apostrophesPack + leftAsTypedText + otherLanguagesText

    /** Whether one that was asked for could not be read. */
    val hasFailed: Boolean get() = asked.any { it.failed }

    fun retryFailed() = asked.forEach { it.retryIfFailed() }

    companion object {
        const val DIRECTORY = "ime/dict"

        const val LEFT_AS_TYPED = "en_left_as_typed.txt"
        const val OTHER_LANGUAGES = "en_other_languages.txt"

        /** What the name of a packed word list ends in, after its language. */
        private const val WORD_LIST_SUFFIX = "_words.bin"

        /** The languages whose word list is among the files [names] of [DIRECTORY]. */
        fun languagesOf(names: Iterable<String>): Set<String> =
            names.filter { it.endsWith(WORD_LIST_SUFFIX) }.map { it.removeSuffix(WORD_LIST_SUFFIX) }.toSet()
    }
}

/**
 * Reads a pack section by section, in the order its packer wrote them, each straight into the array that keeps it: no
 * copy of the file is held in memory. What belongs to each kind of pack, its reader below knows by the same order.
 */
internal class PackInput private constructor(private val source: InputStream) {
    private val buffer = ByteArray(BUFFER_BYTES)

    fun count(): Int {
        fill(buffer, Int.SIZE_BYTES)
        val count = littleEndian(Int.SIZE_BYTES).getInt()
        if (count < 0) throw IOException("a pack with a count of $count")
        return count
    }

    fun bytes(n: Int): ByteArray = ByteArray(n).also { fill(it, n) }

    fun shorts(n: Int): ShortArray = ShortArray(n).also { shorts ->
        inChunks(n, Short.SIZE_BYTES) { at, count ->
            littleEndian(count * Short.SIZE_BYTES).asShortBuffer().get(shorts, at, count)
        }
    }

    fun ints(n: Int): IntArray = IntArray(n).also { ints ->
        inChunks(n, Int.SIZE_BYTES) { at, count ->
            littleEndian(count * Int.SIZE_BYTES).asIntBuffer().get(ints, at, count)
        }
    }

    /** A list of words in Latin-1. */
    fun words(): PackedWordList {
        val starts = starts(count(), Byte.SIZE_BYTES)
        return PackedWordList(bytes(starts.last()), starts)
    }

    /** A list of strings in UTF-8. */
    fun strings(): PackedStrings {
        val starts = starts(count(), Byte.SIZE_BYTES)
        return PackedStrings(bytes(starts.last()), starts)
    }

    /** [n] rows of numbers. */
    fun rows(n: Int): PackedRows {
        val starts = starts(n, Short.SIZE_BYTES)
        return PackedRows(starts, shorts(starts.last()))
    }

    /** Where each of [n] strings or rows starts, and last where they end: added up from their lengths in the file. */
    private fun starts(n: Int, bytesEach: Int): IntArray {
        val starts = IntArray(n + 1)
        var end = 0
        inChunks(n, bytesEach) { at, count ->
            for (i in 0 until count) {
                end += if (bytesEach == 1) {
                    buffer[i].toInt() and 0xFF
                } else {
                    (buffer[2 * i].toInt() and 0xFF) or ((buffer[2 * i + 1].toInt() and 0xFF) shl 8)
                }
                starts[at + i + 1] = end
            }
        }
        return starts
    }

    private fun littleEndian(length: Int): ByteBuffer =
        ByteBuffer.wrap(buffer, 0, length).order(ByteOrder.LITTLE_ENDIAN)

    /** Fills [buffer] as often as [n] numbers need it, and says each time which of them it holds. */
    private inline fun inChunks(n: Int, bytesEach: Int, take: (at: Int, count: Int) -> Unit) {
        var at = 0
        while (at < n) {
            val count = minOf(n - at, BUFFER_BYTES / bytesEach)
            fill(buffer, count * bytesEach)
            take(at, count)
            at += count
        }
    }

    private fun fill(into: ByteArray, n: Int) {
        var at = 0
        while (at < n) {
            val read = source.read(into, at, n - at)
            if (read < 0) throw EOFException("a pack that ends too early")
            at += read
        }
    }

    companion object {
        private const val MAGIC = "KBT1"
        private const val BUFFER_BYTES = 1 shl 16

        /** What [read] makes of the pack in [source], which has to be one of that [kind] and nothing beyond it. */
        fun <T> read(source: InputStream, kind: Char, read: (PackInput) -> T): T {
            val input = PackInput(source)
            val header = String(input.bytes(MAGIC.length + 1), Charsets.ISO_8859_1)
            if (header != MAGIC + kind) throw IOException("'$header' instead of a pack of the kind $kind")
            return read(input).also {
                if (source.read() >= 0) throw IOException("a pack with more in it than it should have")
            }
        }
    }
}

/** Sorted strings in UTF-8: string i is `bytes[starts[i] until starts[i + 1]]`. */
internal class PackedStrings(private val bytes: ByteArray, private val starts: IntArray) {
    val size: Int get() = starts.size - 1

    fun stringAt(i: Int): String = String(bytes, starts[i], starts[i + 1] - starts[i], Charsets.UTF_8)

    /** Compare only as far as [prefix]. A word that starts with it compares equal. */
    fun comparePrefix(i: Int, prefix: ByteArray): Int {
        val start = starts[i]
        val length = starts[i + 1] - start
        for (at in 0 until minOf(length, prefix.size)) {
            val difference = (bytes[start + at].toInt() and 0xFF) - (prefix[at].toInt() and 0xFF)
            if (difference != 0) return difference
        }
        return if (length < prefix.size) -1 else 0
    }

    /** The place of `text[from until to]` among them, or -1. */
    fun placeOf(text: String, from: Int = 0, to: Int = text.length): Int {
        for (at in from until to) {
            if (text[at].code > 0x7F) {
                // One letter for each of its bytes, since bytes are what it is compared with.
                val encoded = String(text.substring(from, to).toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)
                return packedPlaceOf(bytes, starts, encoded, 0, encoded.length)
            }
        }
        return packedPlaceOf(bytes, starts, text, from, to)
    }
}

/**
 * Rows of numbers from 0 to 65,535, rising within each row: which words follow a word, say. What is known about a
 * number in a row, such as how often it follows, lies in arrays of the caller's, at the same place ([placeOf]).
 */
internal class PackedRows(private val starts: IntArray, private val numbers: ShortArray) {
    /** How many numbers there are, in all rows. */
    val size: Int get() = numbers.size

    fun startOf(row: Int): Int = starts[row]

    fun endOf(row: Int): Int = starts[row + 1]

    fun numberAt(place: Int): Int = numbers[place].toInt() and 0xFFFF

    /** The place of [number] in [row], or -1; also where the row or the number is itself a -1, found nowhere. */
    fun placeOf(row: Int, number: Int): Int {
        if (row < 0) return -1
        var lo = startOf(row)
        var hi = endOf(row) - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val there = numberAt(mid)
            when {
                there < number -> lo = mid + 1
                there > number -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }
}

/**
 * A map looked up in arrays. Its keys become strings only when it is walked, one by one. A key press asks one thousands
 * of times, so a place goes from function to function as the plain number it is, which it would not through lambdas.
 */
private abstract class PackedMap<V : Any>(override val size: Int) : AbstractMap<String, V>() {
    abstract fun keyAt(place: Int): String

    /** Where [key] stands, or -1. */
    abstract fun placeOf(key: String): Int

    /** What is known of [key], which stands at [place]; never null, but `V?` keeps a boxed number in its box. */
    abstract fun valueAt(place: Int, key: String): V?

    override fun containsKey(key: String): Boolean = placeOf(key) >= 0

    override fun get(key: String): V? {
        val place = placeOf(key)
        return if (place < 0) null else valueAt(place, key)
    }

    override val entries: Set<Map.Entry<String, V>> = object : AbstractSet<Map.Entry<String, V>>() {
        override val size: Int get() = this@PackedMap.size

        override fun iterator(): Iterator<Map.Entry<String, V>> = (0 until size).asSequence().map { place ->
            val key = keyAt(place)
            java.util.AbstractMap.SimpleImmutableEntry(key, valueAt(place, key)!!)
        }.iterator()
    }
}

/**
 * A language's word list with everything looked up in it, over one copy of its words: what is otherwise built from a
 * downloaded list in several maps and lists. Only for a language whose keys are its words in small letters
 * ([DictFold.hasNonTrivialFold]) and all different, in Latin-1; the packer refuses any other.
 *
 * A word has two numbers: its place among the sorted keys, and its rank, which is its place in the list, the most
 * frequent word at 0.
 */
internal class PackedWords(lang: String, input: PackInput) {
    private val sortedKeys = input.words()
    private val frequencies = IntArray(sortedKeys.size).also { all ->
        val bytes = input.bytes(sortedKeys.size)
        for (place in all.indices) all[place] = bytes[place].toInt() and 0xFF
    }
    private val rankAt = ranks(input.shorts(sortedKeys.size))
    private val placeAt = IntArray(sortedKeys.size).also { for (place in it.indices) it[rankAt[place]] = place }
    private val case = input.bytes(sortedKeys.size)
    private val spelledOut = input.words()

    /** The places of the words that are [spelledOut], in the same order. */
    private val spelledOutAt = IntArray(spelledOut.size).also { places ->
        // A plain loop and no `filter`, which would make an object of each of the 70,000 places.
        var found = 0
        for (place in case.indices) if (case[place] == SPELLED_OUT) places[found++] = place
    }

    /** The letters of the list, in the order [LowerIndex.of] meets them: the order of a hash set hangs on it. */
    private val alphabet: Set<Char> = HashSet<Char>().apply {
        input.words().wordAt(0).forEach { add(it) }
        add('\'')
    }

    private val letters = LetterModel(input.bytes(LetterModel.SIZE))

    /** The packer writes a word's place among those as frequent as itself, which are fewer. */
    private fun ranks(amongEquals: ShortArray): IntArray {
        val moreFrequent = IntArray(257)
        for (frequency in frequencies) moreFrequent[frequency]++
        for (frequency in 255 downTo 0) moreFrequent[frequency] += moreFrequent[frequency + 1]
        return IntArray(amongEquals.size) { moreFrequent[frequencies[it] + 1] + (amongEquals[it].toInt() and 0xFFFF) }
    }

    /** The word at [place] as the list writes it; [key], its key, is the answer for most. */
    private fun writtenAt(place: Int, key: String): String = when (case[place]) {
        SMALL -> key
        CAPITAL -> key.replaceFirstChar { it.uppercaseChar() }
        else -> spelledOut.wordAt(spelledOutAt.binarySearch(place))
    }

    /** Every word as written, the most frequent first. */
    val ranked: List<String> = object : AbstractList<String>() {
        override val size: Int get() = sortedKeys.size
        override fun get(index: Int): String = placeAt[index].let { writtenAt(it, sortedKeys.wordAt(it)) }
    }

    /** Word as written to frequency, the most frequent first. */
    val byWord: Map<String, Int> = object : PackedMap<Int>(sortedKeys.size) {
        override fun keyAt(place: Int): String = ranked[place]

        override fun placeOf(key: String): Int {
            val small = key.lowercase()
            val place = sortedKeys.placeOf(small)
            return if (place >= 0 && writtenAt(place, small) == key) rankAt[place] else -1
        }

        override fun valueAt(place: Int, key: String): Int? = BOXED[frequencies[placeAt[place]]]
    }

    /** What is known of each key, by its place among them. */
    private abstract inner class ByKey<V : Any> : PackedMap<V>(sortedKeys.size) {
        override fun keyAt(place: Int): String = sortedKeys.wordAt(place)
        override fun placeOf(key: String): Int = sortedKeys.placeOf(key)
    }

    val index = LowerIndex(
        lang = lang,
        freq = object : ByKey<Int>() {
            override fun valueAt(place: Int, key: String): Int? = BOXED[frequencies[place]]
        },
        canonical = object : ByKey<String>() {
            override fun valueAt(place: Int, key: String): String = writtenAt(place, key)
        },
        alphabet = alphabet,
        capitals = {
            case.count { it == CAPITAL } +
                (0 until spelledOut.size).count { spelledOut.wordAt(it).first().isUpperCase() }
        },
        rankOf = { key -> sortedKeys.placeOf(key).let { if (it < 0) -1 else rankAt[it] } },
    )

    val prefixIndex = TouchBeamDecoder.PrefixIndex(sortedKeys, frequencies, letters)

    /** The words that start with a prefix, found in [prefixIndex]; in small letters, as the keys are. */
    val prefixOrder = PrefixOrder { prefix, limit ->
        val range = prefixIndex.rangeOf(prefix.map { PrefixOrder.withoutCase(it) }.joinToString(""))
        val from = (range ushr 32).toInt()
        val to = (range and 0xFFFFFFFFL).toInt()
        when {
            range < 0 -> IntArray(0)
            to - from > limit -> null
            else -> rankAt.copyOfRange(from, to).apply { sort() }
        }
    }

    private companion object {
        // How a word is written, against its key. The packer's numbers.
        const val SMALL: Byte = 0
        const val CAPITAL: Byte = 1
        const val SPELLED_OUT: Byte = 2

        /** Every frequency as an object, once: they are asked for thousands of times at one key press. */
        val BOXED = Array<Int?>(256) { it }
    }
}

/**
 * What follows an English word ([pairs]) and what follows two ([triples]), and how often anything does ([totals]), over
 * one vocabulary. A history of two words has a number too, its place among the pairs of words that are one.
 */
internal class PackedContext(input: PackInput) {
    private val vocabulary = input.strings()
    private val wordTotals = input.ints(vocabulary.size)
    private val pairRows = input.rows(vocabulary.size)

    val pairs: NgramIndex = Counted(pairRows, input.ints(pairRows.size)) { key, end -> vocabulary.placeOf(key, 0, end) }

    private val histories = input.rows(vocabulary.size)
    private val historyTotals = Counted(histories, input.ints(histories.size)) { key, end ->
        vocabulary.placeOf(key, 0, end)
    }
    private val tripleRows = input.rows(histories.size)

    val triples: NgramIndex = Counted(tripleRows, input.ints(tripleRows.size), historyTotals::placeOf)

    val totals: NgramIndex = object : NgramIndex() {
        override val size: Int = wordTotals.count { it > 0 } + histories.size

        override fun countOf(key: String): Long {
            if (' ' in key) return historyTotals.countOf(key)
            val word = vocabulary.placeOf(key)
            return if (word < 0) 0L else wordTotals[word].toLong()
        }

        override fun spellingOf(key: String): Pair<String, Int>? =
            if (' ' in key) historyTotals.spellingOf(key) else countOf(key).toInt().takeIf { it > 0 }?.let { key to it }

        override fun topContinuations(prefix: String, max: Int, startingWith: String): List<String> =
            historyTotals.topContinuations(prefix, max, startingWith)
    }

    /** The number of the word or the words in `key[0 until end]`, or -1. */
    private fun interface RowOf {
        fun rowOf(key: String, end: Int): Int
    }

    /** Counts of a last word after what is before it, which has a row of [rows]. */
    private inner class Counted(
        private val rows: PackedRows,
        private val counts: IntArray,
        private val before: RowOf,
    ) : NgramIndex() {
        override val size: Int get() = rows.size

        /** Where the words in `key[0 until end]` are counted, or -1. */
        fun placeOf(key: String, end: Int): Int {
            val space = key.lastIndexOf(' ', startIndex = end - 1)
            if (space < 0) return -1
            val row = before.rowOf(key, space)
            return if (row < 0) -1 else rows.placeOf(row, vocabulary.placeOf(key, space + 1, end))
        }

        override fun countOf(key: String): Long {
            val place = placeOf(key, key.length)
            return if (place < 0) 0L else counts[place].toLong()
        }

        override fun spellingOf(key: String): Pair<String, Int>? {
            val place = placeOf(key, key.length)
            return if (place < 0) null else key.substringAfterLast(' ') to counts[place]
        }

        override fun topContinuations(prefix: String, max: Int, startingWith: String): List<String> {
            val row = before.rowOf(prefix, prefix.length)
            if (row < 0 || max <= 0) return emptyList()
            var from = rows.startOf(row)
            val end = rows.endOf(row)
            if (from == end) return emptyList()
            val letters = if (startingWith.isEmpty()) null else startingWith.toByteArray(Charsets.UTF_8)
            if (letters != null) {
                // Word numbers within a row follow the same order as the vocabulary.
                var high = end
                while (from < high) {
                    val mid = (from + high) ushr 1
                    if (vocabulary.comparePrefix(rows.numberAt(mid), letters) < 0) from = mid + 1 else high = mid
                }
                if (from == end || vocabulary.comparePrefix(rows.numberAt(from), letters) != 0) return emptyList()
            }
            val top = Commonest(minOf(max, end - from))
            top.offer(from, counts[from])
            for (place in from + 1 until end) {
                if (letters != null && vocabulary.comparePrefix(rows.numberAt(place), letters) != 0) break
                top.offer(place, counts[place])
            }
            return top.entries().map { vocabulary.stringAt(rows.numberAt(it)) }
        }
    }
}

/** The table of common misspellings, and [rareForms], the words that are none although the list lacks them. */
internal class PackedFixes(input: PackInput) {
    private val typed = input.strings()
    private val targetOf = input.shorts(typed.size)
    private val onlyInLowerCase = input.bytes(typed.size)
    private val targets = input.strings()

    val rareForms: PackedStrings = input.strings()

    val corrections = EnglishTypingCorrections.Table(
        fixes = EnglishTypingCorrections.withTable(
            object : PackedMap<String>(typed.size) {
                override fun keyAt(place: Int): String = typed.stringAt(place)
                override fun placeOf(key: String): Int = typed.placeOf(key)
                override fun valueAt(place: Int, key: String): String =
                    targets.stringAt(targetOf[place].toInt() and 0xFFFF)
            },
        ),
        lowerCaseOnly = object : AbstractSet<String>() {
            /** Only for whoever walks them; no key press does. */
            private val places by lazy { onlyInLowerCase.indices.filter { onlyInLowerCase[it] != 0.toByte() } }

            override val size: Int get() = places.size

            override fun contains(element: String): Boolean =
                typed.placeOf(element).let { it >= 0 && onlyInLowerCase[it] != 0.toByte() }

            override fun iterator(): Iterator<String> = places.asSequence().map { typed.stringAt(it) }.iterator()
        },
    )
}

/**
 * The window table of the apostrophe pairs: how often each of the twenty forms stands after a word (`L word form`),
 * before one (`R form word`), and between two (`S word form word`).
 */
internal class PackedWindows(input: PackInput) : NgramCounts {
    private val forms = input.strings()
    private val words = input.strings()
    private val before = input.rows(forms.size)
    private val beforeCounts = input.ints(before.size)
    private val behind = input.rows(forms.size)
    private val behindCounts = input.ints(behind.size)

    /** The words before a form that is counted between two; each has a row of [around], the words behind the form. */
    private val firstOfTwo = input.rows(forms.size)
    private val around = input.rows(firstOfTwo.size)
    private val aroundCounts = input.ints(around.size)

    override val size: Int get() = before.size + behind.size + around.size

    override fun countOf(key: String): Long {
        val second = key.indexOf(' ', startIndex = 2)
        if (second < 0) return 0L
        val third = key.indexOf(' ', startIndex = second + 1)
        return when {
            key.startsWith("L ") -> beforeCounts.at(
                before.placeOf(forms.placeOf(key, second + 1), words.placeOf(key, 2, second)),
            )
            key.startsWith("R ") -> behindCounts.at(
                behind.placeOf(forms.placeOf(key, 2, second), words.placeOf(key, second + 1)),
            )
            key.startsWith("S ") && third >= 0 -> aroundCounts.at(
                around.placeOf(
                    firstOfTwo.placeOf(forms.placeOf(key, second + 1, third), words.placeOf(key, 2, second)),
                    words.placeOf(key, third + 1),
                ),
            )
            else -> 0L
        }
    }

    private fun IntArray.at(place: Int): Long = if (place < 0) 0L else this[place].toLong()
}
