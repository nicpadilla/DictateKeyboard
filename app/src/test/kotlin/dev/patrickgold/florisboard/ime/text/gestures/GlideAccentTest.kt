/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.text.gestures

import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.keyboard.CaseSelector
import dev.patrickgold.florisboard.ime.nlp.GlideVocabulary
import dev.patrickgold.florisboard.ime.nlp.latin.EvalKeyboard
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.lib.FlorisLocale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Glide typing for letters that are not plain a–z (issue #426): Hungarian `á é ö ü` on keys of their own,
 * `ő ű` only on long-press, and the same two shapes in other languages — Russian `й`, Swedish `å`, German
 * `ß`, Polish `ł`, Turkish `ı`.
 *
 * Built from the shipped assets — the layout's letter rows and the language's popup mapping — so what is
 * tested is what a user gets, and swiped along the path a finger takes rather than along whatever the
 * classifier itself considers ideal. The route a swipe takes is decided here, independently of
 * [GlideKeyMap]: a letter's own key if the layout has one, otherwise its base letter, otherwise the first
 * key that offers it.
 *
 * The first half runs on small fixed vocabularies with the real frequencies, so it holds on a clean
 * checkout. [measureAccentedWordsAcrossLanguages] runs whole dictionaries from `tools/glide-dict/dist/`
 * and skips when they are not there, like [dev.patrickgold.florisboard.ime.nlp.latin.FrenchElisionEvalTest].
 */
class GlideAccentTest {

    private companion object {
        const val ASSETS = "app/src/main/assets/ime/keyboard"
        const val WIDTH = 1080f
        const val ROW_HEIGHT = 140f
        const val TRACE_STEP = 12f
    }

    private fun repoFile(relative: String): File? {
        var dir = File(".").absoluteFile
        repeat(5) {
            val candidate = File(dir, relative)
            if (candidate.exists()) return candidate
            dir = dir.parentFile ?: return null
        }
        return null
    }

    private fun json(relative: String): JsonElement =
        Json.parseToJsonElement(requireNotNull(repoFile(relative)) { "missing asset $relative" }.readText())

    /** Lower and upper code of a layout or popup entry; null for anything that is not a plain key. */
    private fun codesOf(entry: JsonElement?): Pair<Int, Int>? {
        val obj = entry as? JsonObject ?: return null
        return when (obj["$"]?.jsonPrimitive?.content) {
            "case_selector" -> {
                val lower = codesOf(obj["lower"])?.first ?: return null
                val upper = codesOf(obj["upper"])?.first ?: return null
                lower to upper
            }
            null, "auto_text_key", "text_key" -> {
                val code = obj["code"]?.jsonPrimitive?.int ?: return null
                if (code <= 0) null else code to Character.toUpperCase(code)
            }
            else -> null
        }
    }

    private fun data(code: Int) = TextKeyData(type = KeyType.CHARACTER, code = code, label = String(Character.toChars(code)))

    private class Board(val keys: List<TextKey>, val locale: Locale, val subtype: Subtype) {
        /** The key printed with [letter], if the layout has one. */
        fun ownKey(letter: Char): TextKey? = keys.firstOrNull { it.glideCode() == letter.code }

        /** Where a typist goes for [letter] when nobody tells them otherwise. */
        fun naturalKey(letter: Char): TextKey? {
            val lower = letter.toString().lowercase(locale).first()
            ownKey(lower)?.let { return it }
            val base = Normalizer.normalize(lower.toString(), Normalizer.Form.NFD)[0]
            if (base != lower) ownKey(base)?.let { return it }
            return keys.firstOrNull { key ->
                (listOfNotNull(key.computedPopups.main) + key.computedPopups.relevant).any { popup ->
                    String(Character.toChars(popup.code)).lowercase(locale).first() == lower
                }
            }
        }
    }

    /**
     * The layout's letter rows, a shift and a delete key on the third row and a space bar below, laid out on a
     * 1080 px wide keyboard the way the emulator draws it, with the language's popups on each key.
     *
     * [shifted] computes the popups the way the keyboard does at a sentence start, upper half of every case
     * selector — the state the classifier often receives its keys in.
     */
    private fun board(layout: String, popups: String, language: String, shifted: Boolean = false): Board {
        val locale = Locale(language)
        val rows = json("$ASSETS/org.florisboard.layouts/layouts/characters/$layout.json").jsonArray
        val mapping = json("$ASSETS/org.florisboard.localization/popupMappings/$popups.json")
            .jsonObject["all"]?.jsonObject.orEmpty()
        val keys = mutableListOf<TextKey>()

        fun place(key: TextKey, left: Float, row: Int, width: Float) {
            key.touchBounds.apply {
                this.left = left
                top = row * ROW_HEIGHT
                right = left + width
                bottom = (row + 1) * ROW_HEIGHT
            }
            key.visibleBounds.applyFrom(key.touchBounds).deflateBy(4f, 10f)
            keys.add(key)
        }

        rows.forEachIndexed { r, rowElement ->
            val entries = (rowElement as JsonArray).mapNotNull { entry -> codesOf(entry)?.let { entry to it } }
            val withModifiers = r == rows.size - 1
            val slots = entries.size + if (withModifiers) 3 else 0
            val pitch = minOf(WIDTH / 10f, WIDTH / slots)
            var x = (WIDTH - entries.size * pitch) / 2f
            if (withModifiers) {
                place(TextKey(TextKeyData(type = KeyType.MODIFIER, code = KeyCode.SHIFT, label = "shift")), 0f, r, x)
                place(TextKey(TextKeyData(type = KeyType.ENTER_EDITING, code = KeyCode.DELETE, label = "delete")),
                    WIDTH - x, r, x)
            }
            for ((entry, codes) in entries) {
                val (lower, upper) = codes
                val raw = if ((entry as JsonObject)["$"]?.jsonPrimitive?.content == "case_selector") {
                    CaseSelector(lower = data(lower), upper = data(upper))
                } else {
                    data(lower)
                }
                val key = TextKey(raw)
                val label = String(Character.toChars(lower))
                (mapping[label] as? JsonObject)?.let { popup ->
                    fun pick(e: JsonElement?) = codesOf(e)?.let { (lo, up) -> data(if (shifted) up else lo) }
                    key.computedPopups.main = pick(popup["main"])
                    popup["relevant"]?.jsonArray?.forEach { e -> pick(e)?.let { key.computedPopups.relevant.add(it) } }
                }
                place(key, x, r, pitch)
                x += pitch
            }
        }
        place(TextKey(TextKeyData(type = KeyType.CHARACTER, code = KeyCode.SPACE, label = "space")),
            WIDTH * 0.25f, rows.size, WIDTH * 0.5f)

        val subtype = Subtype.DEFAULT.copy(id = layout.hashCode().toLong(), primaryLocale = FlorisLocale.from(language))
        return Board(keys, locale, subtype)
    }

    private class FixedVocabulary(private val freq: Map<String, Int>) : StatisticalGlideTypingClassifier.Vocabulary {
        override fun words(subtype: Subtype) = freq.keys.toList()
        override fun frequency(subtype: Subtype, word: String) = (freq[word] ?: 0) / 255.0
    }

    private fun classifier(board: Board, freq: Map<String, Int>) =
        StatisticalGlideTypingClassifier(FixedVocabulary(freq)).also { it.setLayout(board.keys, board.subtype) }

    /**
     * A finger's trace through [route]'s key for every letter of [word]: dense points along straight lines, a
     * small loop on a doubled letter, and — with [random] — each key aimed at a little off its centre.
     */
    private fun trace(
        board: Board,
        word: String,
        route: (Char) -> TextKey? = board::naturalKey,
        random: Random? = null,
    ): List<GlideTypingGesture.Detector.Position> {
        val out = mutableListOf<GlideTypingGesture.Detector.Position>()
        var last: Pair<Float, Float>? = null
        var previous: Char? = null
        for (letter in word) {
            val key = route(letter) ?: continue
            val bounds = key.visibleBounds
            val spread = 0.18f * bounds.width
            val x = bounds.center.x + (random?.let { (it.nextFloat() * 2f - 1f) * spread } ?: 0f)
            val y = bounds.center.y + (random?.let { (it.nextFloat() * 2f - 1f) * spread } ?: 0f)
            val from = last
            if (from == null) {
                out.add(GlideTypingGesture.Detector.Position(x, y))
            } else if (previous == letter) {
                val r = bounds.width / 4f
                for ((dx, dy) in listOf(r to r, r to -r, -r to -r, -r to r, 0f to 0f)) {
                    out.add(GlideTypingGesture.Detector.Position(x + dx, y + dy))
                }
            } else {
                val steps = maxOf(1, (hypot(x - from.first, y - from.second) / TRACE_STEP).toInt())
                for (i in 1..steps) {
                    val t = i.toFloat() / steps
                    out.add(GlideTypingGesture.Detector.Position(
                        from.first + (x - from.first) * t, from.second + (y - from.second) * t,
                    ))
                }
            }
            last = x to y
            previous = letter
        }
        return out
    }

    private fun StatisticalGlideTypingClassifier.swipe(points: List<GlideTypingGesture.Detector.Position>): List<String> {
        clear()
        points.forEach { addGesturePoint(it) }
        return getSuggestions(8, true).map { it.toString() }.also { clear() }
    }

    /** Route [letter] through the key printed with [via] instead of its natural one. */
    private fun Board.via(vararg pairs: Pair<Char, Char>): (Char) -> TextKey? {
        val overrides = pairs.toMap()
        return { letter -> overrides[letter]?.let { ownKey(it) } ?: naturalKey(letter) }
    }

    // ── Hungarian, the report ──────────────────────────────────────────────────────────────────────────────

    private val hungarian = mapOf(
        "állatkert" to 151, "át" to 206, "és" to 241, "én" to 231, "ötlet" to 192, "ősember" to 141,
        "első" to 205, "idő" to 200, "őrült" to 191, "örült" to 164, "működik" to 192, "okosság" to 130,
        "léha" to 133, "ismert" to 178, "ismer" to 179, "pitéket" to 131, "elkap" to 155, "ünnep" to 157,
        "kar" to 161, "kár" to 185, "sor" to 178, "sör" to 172, "ember" to 211, "ok" to 192, "orvos" to 187,
        "ló" to 173, "lő" to 163,
    )

    @Test
    fun `laying out keys never reads the dictionary and the first swipe shares the warmup`() {
        val board = board("qwerty", "en", "en")
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val loads = AtomicInteger()
        val glide = StatisticalGlideTypingClassifier { _, _ ->
            loads.incrementAndGet()
            started.countDown()
            check(finish.await(10, TimeUnit.SECONDS))
            GlideVocabulary(listOf("cat")) { 1.0 }
        }
        glide.setLayout(board.keys, board.subtype)
        assertEquals(0, loads.get())
        val pool = Executors.newFixedThreadPool(2)
        try {
            val warm = pool.submit { glide.warmUp(privateMode = false) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            trace(board, "cat").forEach(glide::addGesturePoint)
            val swipe = glide.Swipe(8)
            glide.clear()
            val answer = pool.submit<List<String>> { swipe.suggestions() }
            finish.countDown()
            warm.get(10, TimeUnit.SECONDS)
            assertEquals(listOf("cat"), answer.get(10, TimeUnit.SECONDS))
            assertEquals(1, loads.get())
            glide.invalidateWordData(board.subtype)
            assertTrue(!swipe.isCurrent)
            assertEquals(1, loads.get())
            assertEquals(listOf("cat"), glide.swipe(trace(board, "cat")))
            assertEquals(2, loads.get())
        } finally {
            finish.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `a late dictionary load cannot replace a newer one`() {
        val board = board("qwerty", "en", "en")
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val loads = AtomicInteger()
        val glide = StatisticalGlideTypingClassifier { _, _ ->
            if (loads.getAndIncrement() == 0) {
                started.countDown()
                check(finish.await(10, TimeUnit.SECONDS))
                GlideVocabulary(listOf("cat")) { 1.0 }
            } else {
                GlideVocabulary(listOf("cart")) { 1.0 }
            }
        }
        glide.setLayout(board.keys, board.subtype)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val old = pool.submit { glide.warmUp(privateMode = false) }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            glide.invalidateWordData(board.subtype)
            val points = trace(board, "cat")
            assertEquals(listOf("cart"), glide.swipe(points))
            finish.countDown()
            old.get(10, TimeUnit.SECONDS)
            assertEquals(listOf("cart"), glide.swipe(points))
        } finally {
            finish.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `eight personal matches cannot crowd a public word off a private swipe`() {
        val board = board("qwerty", "en", "en")
        val loads = mutableListOf<Boolean>()
        var privateScores = 0
        val personal = listOf("cat", "caT", "cAt", "cAT", "Cat", "CaT", "CAt", "CAT")
        val glide = StatisticalGlideTypingClassifier { _, privateMode ->
            loads.add(privateMode)
            val words = if (privateMode) listOf("cart") else personal + "cart"
            GlideVocabulary(words) {
                if (privateMode) privateScores++
                if (it == "cart") 0.001 else 1.0
            }
        }
        glide.setLayout(board.keys, board.subtype)
        trace(board, "cat").forEach(glide::addGesturePoint)
        val incognito = glide.Swipe(8, privateMode = true)
        val normal = glide.Swipe(8)
        glide.clear()
        assertEquals(listOf("cart"), incognito.suggestions())
        assertEquals(listOf(true), loads)
        val firstScores = privateScores
        assertEquals(personal.toSet(), normal.suggestions().toSet())
        assertEquals(listOf("cart"), incognito.suggestions())
        assertTrue(privateScores > firstScores, "do not reuse the last private trace")
        assertEquals(personal.toSet(), normal.suggestions().toSet())
        assertEquals(listOf(true, false), loads)
    }

    @Test
    fun `a popup displayed as SS still offers sharp s after Shift changes`() {
        val board = board("qwerty", "en", "en")
        val s = requireNotNull(board.ownKey('s'))
        val keys = s.computedPopups.relevant
        keys.clear()
        keys.add(TextKeyData(type = KeyType.CHARACTER, code = 'S'.code, label = "SS"))
        assertEquals(listOf(s), GlideKeyMap(board.keys, board.locale).keysFor('ß'))
        val glide = classifier(board, mapOf("dog" to 255))
        trace(board, "dog").forEach(glide::addGesturePoint)
        val pending = glide.Swipe(8)
        keys[0] = data('ß'.code)
        glide.setLayout(board.keys, board.subtype)
        assertTrue(pending.isCurrent)
        assertEquals("dog", pending.suggestions().firstOrNull())
        keys[0] = data('S'.code)
        glide.setLayout(board.keys, board.subtype)
        assertTrue(!pending.isCurrent)
    }

    @Test
    fun `an identical swipe uses the vocabulary of the selected language`() {
        val board = board("qwerty", "en", "en")
        val first = board.subtype
        val second = first.copy(id = first.id + 1L, primaryLocale = FlorisLocale.from("fr"))
        val vocabulary = object : StatisticalGlideTypingClassifier.Vocabulary {
            override fun words(subtype: Subtype) = if (subtype == first) listOf("cat") else listOf("cart")
            override fun frequency(subtype: Subtype, word: String) = 1.0
        }
        val points = trace(board, "cat")
        val glide = StatisticalGlideTypingClassifier(vocabulary)
        glide.setLayout(board.keys, first)
        assertEquals(listOf("cat"), glide.swipe(points))
        glide.setLayout(board.keys, second)
        assertEquals(listOf("cart"), glide.swipe(points))
        glide.setLayout(board.keys, first)
        assertEquals(listOf("cat"), glide.swipe(points))
    }

    @Test
    fun `an identical swipe uses the current key positions`() {
        val board = board("qwerty", "en", "en")
        val points = trace(board, "cat")
        val glide = classifier(board, mapOf("cat" to 255, "bat" to 255))
        assertEquals("cat", glide.swipe(points).firstOrNull())
        val moved = board("qwerty", "en", "en")
        val b = requireNotNull(moved.ownKey('b'))
        val c = requireNotNull(moved.ownKey('c'))
        val first = b.visibleBounds.left
        val last = c.visibleBounds.left
        b.visibleBounds.apply { right += last - first; left = last }
        c.visibleBounds.apply { right += first - last; left = first }
        glide.setLayout(moved.keys, board.subtype)
        assertEquals("bat", glide.swipe(points).firstOrNull())
    }

    @Test
    fun `a short gesture does not retain points from a longer one in its cache key`() {
        val used = StatisticalGlideTypingClassifier.Gesture()
        used.addPoint(1f, 2f)
        used.addPoint(100f, 200f)
        used.clear()
        used.addPoint(0f, 2f)
        val fresh = StatisticalGlideTypingClassifier.Gesture()
        fresh.addPoint(-0f, 2f)
        assertEquals(fresh, used)
        assertEquals(fresh.hashCode(), used.hashCode())
        assertEquals("hit", mapOf(used to "hit")[fresh])
    }

    @Test
    fun `a worker reads just its own swipe even if the next one has finished`() {
        val board = board("qwerty", "en", "en")
        val glide = classifier(board, mapOf("cat" to 255, "dog" to 255))
        trace(board, "cat").forEach(glide::addGesturePoint)
        val first = glide.Swipe(8)
        glide.clear()
        trace(board, "dog").forEach(glide::addGesturePoint)
        val second = glide.Swipe(8)
        glide.clear()
        assertTrue(glide.getSuggestions(8, true).isEmpty())
        assertEquals("dog", second.suggestions().firstOrNull())
        assertEquals("cat", first.suggestions().firstOrNull())
        assertTrue(first.isCurrent)
        glide.invalidateWordData(board.subtype)
        assertTrue(!first.isCurrent && !second.isCurrent)
    }

    @Test
    fun `moving the same key objects invalidates a pending result without changing its path`() {
        val board = board("qwerty", "en", "en")
        val glide = classifier(board, mapOf("cat" to 255, "bat" to 255))
        val points = trace(board, "cat")
        points.forEach(glide::addGesturePoint)
        val first = glide.Swipe(8)
        glide.clear()
        glide.setLayout(board.keys, board.subtype)
        assertTrue(first.isCurrent)
        val b = requireNotNull(board.ownKey('b')).visibleBounds
        val c = requireNotNull(board.ownKey('c')).visibleBounds
        val offset = b.left - c.left
        b.left -= offset
        b.right -= offset
        c.left += offset
        c.right += offset
        glide.setLayout(board.keys, board.subtype)
        assertTrue(!first.isCurrent)
        assertEquals("cat", first.suggestions().firstOrNull())
        assertEquals("bat", glide.swipe(points).firstOrNull())
    }

    @Test
    fun `raising Shift keeps the same letter paths but changing a popup invalidates them`() {
        val board = board("qwerty", "en", "en")
        val key = requireNotNull(board.ownKey('a'))
        key.computedPopups.main = data('á'.code)
        key.computedPopups.relevant.add(data('ä'.code))
        val glide = classifier(board, mapOf("cat" to 255, "cát" to 255))
        trace(board, "cat").forEach(glide::addGesturePoint)
        val swipe = glide.Swipe(8)
        key.computedPopups.main = data('Á'.code)
        key.computedPopups.relevant.apply { this[lastIndex] = data('Ä'.code) }
        glide.setLayout(board.keys, board.subtype)
        assertTrue(swipe.isCurrent)
        key.computedPopups.main = data('ß'.code)
        glide.setLayout(board.keys, board.subtype)
        assertTrue(!swipe.isCurrent)
    }

    @Test
    fun `a word that starts or ends on a key of its own is found`() {
        val board = board("hungarian", "hu", "hu")
        val glide = classifier(board, hungarian)
        for (word in listOf("állatkert", "át", "és", "én", "ötlet", "okosság", "működik")) {
            assertEquals(word, glide.swipe(trace(board, word)).firstOrNull(), "swiping $word")
        }
    }

    @Test
    fun `a long-press letter is found through either key that offers it`() {
        val board = board("hungarian", "hu", "hu")
        val glide = classifier(board, hungarian)
        for (word in listOf("ősember", "első", "idő", "őrült", "lő")) {
            assertEquals(word, glide.swipe(trace(board, word, board.via('ő' to 'ö'))).firstOrNull(), "$word through ö")
        }
        for (word in listOf("ősember", "első", "idő", "őrült")) {
            assertEquals(word, glide.swipe(trace(board, word, board.via('ő' to 'o'))).firstOrNull(), "$word through o")
        }
        // Through o, `lő` draws exactly the path of `ló` — `ó` lives on that key too — and the commoner word
        // wins. That is the price of accepting the base key, and why it is the strip's second word, not missing.
        val throughO = glide.swipe(trace(board, "lő", board.via('ő' to 'o')))
        assertEquals("ló", throughO.firstOrNull())
        assertTrue("lő" in throughO, "lő is offered next to ló: $throughO")

        assertEquals("működik", glide.swipe(trace(board, "működik", board.via('ű' to 'ü'))).firstOrNull())
    }

    @Test
    fun `a key of its own still tells two words apart that differ only in the accent`() {
        val board = board("hungarian", "hu", "hu")
        val glide = classifier(board, hungarian)
        for (word in listOf("kar", "kár", "sor", "sör", "ló")) {
            assertEquals(word, glide.swipe(trace(board, word)).firstOrNull(), "swiping $word")
        }
    }

    // ── The same two shapes elsewhere ──────────────────────────────────────────────────────────────────────

    @Test
    fun `Russian words ending in the й key are found`() {
        val board = board("jcuken_russian", "ru", "ru")
        val glide = classifier(board, mapOf(
            "какой" to 207, "мой" to 221, "твой" to 213, "который" to 211, "другой" to 203, "мои" to 210,
            "как" to 239, "кто" to 224,
        ))
        for (word in listOf("какой", "мой", "твой", "который", "другой")) {
            assertEquals(word, glide.swipe(trace(board, word)).firstOrNull(), "swiping $word")
        }
    }

    @Test
    fun `a letter that exists only on long-press is found through that key`() {
        val german = board("qwertz", "de", "de")
        val de = classifier(german, mapOf(
            "weiß" to 227, "groß" to 198, "heiß" to 192, "weist" to 171, "weis" to 163, "weise" to 192,
            "wer" to 222, "was" to 243, "über" to 221,
        ))
        for (word in listOf("weiß", "groß", "heiß", "über")) {
            assertEquals(word, de.swipe(trace(german, word)).firstOrNull(), "swiping $word")
        }

        val polish = board("qwerty", "pl", "pl")
        val pl = classifier(polish, mapOf(
            "był" to 222, "miał" to 211, "mógł" to 204, "ładny" to 181, "bym" to 203, "byk" to 155, "być" to 224,
        ))
        for (word in listOf("był", "miał", "mógł", "ładny")) {
            assertEquals(word, pl.swipe(trace(polish, word)).firstOrNull(), "swiping $word")
        }
    }

    private val turkish = mapOf(
        "bir" to 255, "ışık" to 186, "için" to 241, "bu" to 249, "iyi" to 231, "ılık" to 155, "şık" to 171,
        "sık" to 191, "çok" to 240,
    )

    @Test
    fun `Turkish dotless i is found on the long-press of i, even with the shift on`() {
        for (shifted in listOf(false, true)) {
            val board = board("qwerty", "tr", "tr", shifted = shifted)
            val glide = classifier(board, turkish)
            for (word in listOf("ışık", "ılık", "bir", "iyi", "çok")) {
                assertEquals(word, glide.swipe(trace(board, word)).firstOrNull(), "swiping $word, shifted=$shifted")
            }
        }
    }

    @Test
    fun `Turkish Q's two i keys are case selectors and still keys`() {
        val board = board("turkish_q", "tr", "tr")
        val glide = classifier(board, turkish)
        for (word in listOf("ışık", "ılık", "bir", "iyi", "için")) {
            assertEquals(word, glide.swipe(trace(board, word)).firstOrNull(), "swiping $word")
        }
    }

    // ── Words added to a list ──────────────────────────────────────────────────────────────────────────────

    /**
     * A rare word whose path is nearly that of a common one could come first for it. A word's rank does not depend on
     * the other words of the list, so if none of the added ones comes first, what does is what came first without them.
     */
    @Test
    fun `none of the words added to the English list takes the place of a common one`() {
        val english = EvalKeyboard.parseDict(requireNotNull(repoFile("tools/glide-dict/bundled/en.json")).readText())
        val added = requireNotNull(repoFile("tools/glide-dict/en_added_words.tsv")).readLines()
            .filterNot { it.startsWith("#") }.map { it.substringBefore('\t') }.toSet()
        assertTrue(added.all { it in english }, "the list holds the words of the table")
        val board = board("qwerty", "en", "en")
        val glide = classifier(board, english)
        val common = english.entries.filter { (word, _) -> word.length > 1 && word.all { it in 'a'..'z' } }
            .sortedByDescending { it.value }.take(3000).map { it.key }
        val taken = common.mapNotNull { word ->
            glide.swipe(trace(board, word)).firstOrNull()?.takeIf { it in added }?.let { "$word: $it" }
        }
        assertEquals(emptyList(), taken)
    }

    // ── The measurement ───────────────────────────────────────────────────────────────────────────────────

    private data class Lang(val code: String, val layout: String, val popups: String)

    /**
     * Every language whose layout has a key of its own for an accented letter, or a letter only a popup
     * offers, swiped across its 1500 most frequent words with each key aimed a little off-centre. "Edge" is
     * the population this issue is about: words whose first or last letter is such a letter.
     */
    @Test
    fun measureAccentedWordsAcrossLanguages() {
        val langs = listOf(
            Lang("hu", "hungarian", "hu"), Lang("ru", "jcuken_russian", "ru"), Lang("uk", "jcuken_ukrainian", "uk"),
            Lang("fi", "swedish_finnish", "fi"), Lang("sv", "swedish_finnish", "sv"), Lang("sl", "slovenian", "sl-SI"),
            Lang("fr", "canadian_french", "fr"), Lang("de", "qwertz", "de"), Lang("pl", "qwerty", "pl"),
            Lang("tr", "qwerty", "tr"), Lang("en", "qwerty", "en"),
        )
        println("\n=== #426 · glide typing, accented letters ===")
        println("lang  words  top-1    edge words  edge top-1  edge nothing  ms/swipe")
        for (lang in langs) {
            val dictFile = repoFile("tools/glide-dict/dist/${lang.code}.json")
                ?: repoFile("${EvalKeyboard.PACKED_FROM}/${lang.code}.json")
            if (dictFile == null) {
                println("${lang.code.padEnd(5)} skipped: no dictionary")
                continue
            }
            val freq = EvalKeyboard.parseDict(dictFile.readText())
            val board = board(lang.layout, lang.popups, lang.code)
            val glide = classifier(board, freq)
            // A letter with a key of its own that Unicode does not decompose: what the classifier always handled.
            fun plain(c: Char): Boolean {
                val lower = c.toString().lowercase(board.locale).first()
                return board.ownKey(lower) != null &&
                    Normalizer.normalize(lower.toString(), Normalizer.Form.NFD).length == 1
            }
            val sample = freq.entries
                .filter { (w, _) -> w.length >= 2 && w.all { it.isLetter() } && w.all { board.naturalKey(it) != null } }
                .sortedByDescending { it.value }
                .take(1500)
                .map { it.key }
            val random = Random(426)
            var hits = 0
            var edge = 0
            var edgeHits = 0
            var edgeNothing = 0
            val edgeMisses = mutableListOf<String>()
            val started = System.nanoTime()
            for (word in sample) {
                val result = glide.swipe(trace(board, word, random = random))
                val hit = result.firstOrNull()?.equals(word, ignoreCase = true) == true
                if (hit) hits++
                if (!plain(word.first()) || !plain(word.last())) {
                    edge++
                    if (hit) edgeHits++ else edgeMisses.add("$word→${result.firstOrNull() ?: "∅"}")
                    if (result.isEmpty()) edgeNothing++
                }
            }
            val ms = (System.nanoTime() - started) / 1e6 / sample.size
            fun pct(a: Int, b: Int) = if (b == 0) "    –" else "%5.1f%%".format(100.0 * a / b)
            println("%-5s %5d  %s    %5d       %s      %s       %5.1f".format(
                lang.code, sample.size, pct(hits, sample.size), edge, pct(edgeHits, edge), pct(edgeNothing, edge), ms,
            ))
            if (edgeMisses.isNotEmpty()) println("      edge misses: ${edgeMisses.take(10).joinToString(" ")}")

            // Floors, not targets: measured 91–100 % on the edge words and 96–99 % overall when this was written,
            // against 0–76 % and 82–94 % before (issue #426).
            assertEquals(0, edgeNothing, "${lang.code}: an edge word swiped and nothing came back")
            if (edge > 0) assertTrue(edgeHits >= 0.88 * edge, "${lang.code}: edge words ${pct(edgeHits, edge)}")
            assertTrue(hits >= 0.95 * sample.size, "${lang.code}: overall ${pct(hits, sample.size)}")
        }
    }
}
