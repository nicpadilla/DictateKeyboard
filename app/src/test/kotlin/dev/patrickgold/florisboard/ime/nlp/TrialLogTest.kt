/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp

import android.text.InputType
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.view.inputmethod.EditorInfoCompat
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.latin.AutoCommitGate
import dev.patrickgold.florisboard.ime.nlp.latin.CorrectionReaders
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.ime.nlp.latin.ShippedHost
import dev.patrickgold.florisboard.ime.nlp.latin.TouchBeamDecoder
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The phone trial's typing log (keyboards project, phase 11): where it records nothing, and what its lines hold. */
class TrialLogTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val time = ZonedDateTime.of(2026, 10, 15, 9, 12, 3, 123_000_000, zone).toInstant().toEpochMilli()
    private val chat = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    private val here = TrialEvents.Here(time, "org.example.chat", chat)

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private fun parse(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.strings(vararg keys: String) = keys.map { string(it) }

    private fun JsonObject.words(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    /** The line [TrialEvents.word] makes for [typed], written as [wrote], parsed. */
    private fun wordLine(
        typed: String,
        wrote: String,
        end: String = "space",
        before: String = "",
        decision: AutoCommitGate.Decision? = null,
        tableFix: String? = null,
        personal: Boolean = false,
        strip: List<SuggestionCandidate> = emptyList(),
        slot: Int = -1,
    ): JsonObject =
        parse(TrialEvents.word(here, zone, "en-US", typed, wrote, end, before, decision, tableFix, personal, strip, slot))

    private fun tempDir(): File = Files.createTempDirectory("trial-log").toFile().apply { deleteOnExit() }

    // ── What is never recorded ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `every kind of password field is never recorded`() {
        val text = InputType.TYPE_CLASS_TEXT
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) {
            assertTrue(TrialEvents.excludes(text or variation, 0, incognito = false), "text variation $variation")
            assertTrue(
                TrialEvents.excludes(text or variation or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, 0, false),
                "with a flag, variation $variation",
            )
        }
        val pin = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        assertTrue(TrialEvents.excludes(pin, 0, incognito = false), "number password")
    }

    @Test
    fun `a field that asks for no learning is never recorded, as private browsing asks`() {
        val noLearning = EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertTrue(TrialEvents.excludes(chat, noLearning, incognito = false))
        assertTrue(TrialEvents.excludes(InputType.TYPE_CLASS_TEXT, noLearning or 0x3, incognito = false), "with Go")
    }

    @Test
    fun `nothing is recorded while incognito is on, nor afterwards in the same field`() {
        assertTrue(TrialEvents.excludes(chat, 0, incognito = true))
        val field = TrialField()
        assertTrue(field.allows(excluded = false, incognito = false))
        assertFalse(field.allows(excluded = false, incognito = true))
        assertFalse(field.allows(excluded = false, incognito = false), "switched off again in the same field")
        field.finished()
        assertTrue(field.allows(excluded = false, incognito = false), "the next field")
        // Switched on by its key before any word ended: the field is out of the log all the same.
        field.incognitoOn()
        assertFalse(field.allows(excluded = false, incognito = false))
        field.finished()
        assertFalse(field.allows(excluded = true, incognito = false), "an excluded field")
    }

    @Test
    fun `fields that hold no words are never recorded`() {
        for (type in listOf(
            InputType.TYPE_NULL,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
        )) {
            assertTrue(TrialEvents.excludes(type, 0, incognito = false), "input type $type")
        }
    }

    @Test
    fun `fields of words are recorded`() {
        for (type in listOf(
            InputType.TYPE_CLASS_TEXT,
            chat,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )) {
            assertFalse(TrialEvents.excludes(type, 0, incognito = false), "input type $type")
        }
    }

    // ── What a line holds ──────────────────────────────────────────────────────────────────────────────────────────

    /** The corrector's own decision for [typed] over the words of [freq], as the keyboard asks for it. */
    private fun decide(freq: Map<String, Int>, typed: String): AutoCommitGate.Decision? {
        val words = freq.keys.sorted().toTypedArray()
        val index = TouchBeamDecoder.PrefixIndex(words, IntArray(words.size) { freq.getValue(words[it]) })
        val alphabet = freq.keys.flatMapTo(HashSet()) { it.asIterable() } + typed.toSet()
        val reading = CorrectionReaders.byString(typed, freq, alphabet, index, { _, _ -> 1f }, { 0.0 }, true)
        return CorrectionReaders.decide(
            word = typed,
            folded = typed,
            freq = freq,
            alphabet = alphabet,
            prefixIndex = index,
            touch = null,
            stringTop = reading.words.firstOrNull(),
            distance1Empty = reading.distance1Empty,
            hadCandidatesBefore = index.rangeOf(typed) >= 0,
            mayUseSpelling = true,
            mayComplete = true,
            sqDistance = { _, _ -> 1f },
            contextScore = { 0.0 },
            hasContext = false,
        )
    }

    @Test
    fun `a correction carries the corrector's decision, its runner-up named`() {
        val decision = decide(mapOf("dream" to 250, "dread" to 249), "drea")
        assertNotNull(decision)
        assertEquals("dream", decision.lead)
        assertEquals("dread", decision.rivalWord, "the reading the rival score is")
        val line = wordLine("drea", "dream", before = "I had a", decision = decision)
        assertEquals("2026-10-15T09:12:03.123+02:00", line.string("t"))
        assertEquals("word", line.string("e"))
        assertEquals("org.example.chat", line.string("app"))
        assertEquals("TEXT", line.string("class"))
        assertEquals("SHORT_MESSAGE", line.string("variation"))
        assertEquals("en-US", line.string("lang"))
        assertEquals("drea", line.string("typed"))
        assertEquals("dream", line.string("wrote"))
        assertEquals("space", line.string("end"))
        assertEquals(listOf("I", "had", "a"), line.words("before"))
        assertEquals(decision.path.name, line.string("path"))
        assertEquals(decision.confidence, line.getValue("conf").jsonPrimitive.double, 0.001)
        assertEquals("dream", line.string("lead"))
        assertEquals("dread", line.string("runnerUp"))
        assertFalse(line.getValue("context").jsonPrimitive.boolean)
        assertEquals("decision", line.string("src"))
        assertFalse("strip" in line, "no strip for a word the keyboard changed")
        assertFalse("slot" in line)
    }

    @Test
    fun `keeping the word as typed is the runner-up where no other reading came close`() {
        val decision = decide(mapOf("dream" to 250), "drea")
        assertNotNull(decision)
        assertNull(decision.rivalWord)
        val line = wordLine("drea", "drea", end = ".", decision = decision)
        assertEquals("drea", line.string("runnerUp"))
        assertEquals("dream", line.string("lead"), "a decision Space did not take is still recorded")
        assertFalse("src" in line, "the word stood as typed")
    }

    @Test
    fun `a decision made for another word is not recorded with this one`() {
        val decision = decide(mapOf("dream" to 250), "drea")
        val line = wordLine("dre", "dre", decision = decision)
        assertFalse("path" in line)
        assertFalse("lead" in line)
    }

    @Test
    fun `a word left as typed carries the strip's first three words, and no clip, emoji or chip`() {
        val clip = object : SuggestionCandidate {
            override val text: CharSequence = "a copied password"
            override val secondaryText: CharSequence? = null
            override val confidence = 1.0
            override val isEligibleForAutoCommit = false
            override val isEligibleForUserRemoval = false
            override val icon: ImageVector? = null
            override val sourceProvider: SuggestionProvider? = null
        }
        val strip = listOf(clip) + listOf("Strava", "Strata", "strata", "stray").map { WordSuggestionCandidate(it) }
        val line = wordLine("Strava", "Strava", strip = strip)
        assertEquals(listOf("Strava", "Strata", "strata"), line.words("strip"))
        assertEquals(emptyList(), line.words("before"))
        assertFalse("path" in line)
        assertFalse("src" in line)
    }

    @Test
    fun `a change the decision did not make says where it came from`() {
        assertEquals("personal", wordLine("monzo", "Monzo", personal = true).string("src"))
        assertEquals("other", wordLine("dont", "don't").string("src"))
    }

    @Test
    fun `a word the misspelling table fixed says so, with or without a decision of its own`() {
        // As on the phone: the corrector was never asked about `chekc`, which no word begins with.
        val alone = wordLine("chekc", "check", tableFix = "check")
        assertEquals("table", alone.string("src"))
        assertEquals("check", alone.string("table"))
        assertFalse("path" in alone)
        // A table word that begins a word is weighed by the corrector too, but the table holds the slot.
        val decision = decide(mapOf("check" to 250), "chekc")
        assertNotNull(decision)
        val weighed = wordLine("chekc", "check", decision = decision, tableFix = "check")
        assertEquals("table", weighed.string("src"))
        assertEquals("check", weighed.string("lead"))
        // Its fix taken back: the word stands, and the line still says what the table offered.
        val stood = wordLine("chekc", "chekc", tableFix = "check")
        assertFalse("src" in stood)
        assertEquals("check", stood.string("table"))
    }

    @Test
    fun `the corrector is never asked about a word the table fixes and no word begins with`() {
        // The phone's case, on the shipped word list and tables: a word the corrector decides, then `chekc`.
        fun suggest(prefix: String, word: String): List<SuggestionCandidate> {
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            return runBlocking { provider.suggest(Subtype.DEFAULT, content, provider.maxCandidates, true, true) }
        }
        suggest("Can you ", "cjeck")
        assertEquals("cjeck", provider.lastDecision?.word, "the corrector decides a word the table does not hold")
        val fixed = suggest("Can you ", "chekc")
        assertEquals("check", fixed.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString())
        // No decision of its own: the one about the word before stands, and the log must not take it for this one.
        assertEquals("cjeck", provider.lastDecision?.word)
        assertEquals("chekc" to "check", provider.lastTableFix)
    }

    @Test
    fun `a strip pick carries the typed word, the word picked and its place`() {
        val line = wordLine("helo", "hello", end = TrialEvents.END_PICK, slot = 1)
        assertEquals("helo", line.string("typed"))
        assertEquals("hello", line.string("wrote"))
        assertEquals("pick", line.string("end"))
        assertEquals(1, line.getValue("slot").jsonPrimitive.int)
        assertFalse("src" in line, "a pick is the user's own choice")
        assertFalse("strip" in line)
    }

    @Test
    fun `take-backs, capitals and revisions`() {
        val undo = parse(TrialEvents.undo(here, zone, "backspace", "correction", "yurt", "hurt"))
        assertEquals(
            listOf("undo", "backspace", "correction", "yurt", "hurt"),
            undo.strings("e", "by", "kind", "restored", "removed"),
        )
        val kept = parse(TrialEvents.undoKept(here, zone, "yurt", "hurt"))
        assertEquals(listOf("undo_kept", "yurt", "hurt"), kept.strings("e", "restored", "removed"))
        val capital = parse(TrialEvents.capital(here, zone, "i", "I"))
        assertEquals(listOf("capital", "i", "I"), capital.strings("e", "typed", "wrote"))
        val revision = parse(TrialEvents.revision(here, zone, "while", "whole", "lot", "It was a "))
        assertEquals(listOf("revision", "while", "whole", "lot"), revision.strings("e", "typed", "wrote", "next"))
        assertEquals(listOf("It", "was", "a"), revision.words("before"))
    }

    @Test
    fun `the words before keep the last twelve, and a line break as a word`() {
        val text = (1..15).joinToString(" ") { "w$it" } + "\nHi  there,\t"
        assertEquals((7..15).map { "w$it" } + listOf("\n", "Hi", "there,"), TrialEvents.wordsBefore(text))
        assertEquals(emptyList(), TrialEvents.wordsBefore(""))
        assertEquals(emptyList(), TrialEvents.wordsBefore("   "))
    }

    @Test
    fun `a field left is recorded once, and its last 2000 characters at most`() {
        val field = TrialField()
        assertEquals("see you soon", field.textToRecord(fresh = "see you soon", cached = "see you"))
        assertNull(field.textToRecord(fresh = null, cached = "see you soon"), "sent, then emptied: recorded already")
        assertNull(field.textToRecord(fresh = "", cached = " "), "an empty field")
        // A long message: the editor gives it whole, and the content keeps its end, which is no new text.
        val long = "word ".repeat(600)
        assertEquals(long, field.textToRecord(fresh = long, cached = long.takeLast(256)))
        assertNull(field.textToRecord(fresh = null, cached = long.takeLast(256)))
        // The same short message typed again is a new one.
        field.wordRecorded()
        assertEquals("ok", field.textToRecord(fresh = "ok", cached = "ok"))
        assertNull(field.textToRecord(fresh = null, cached = "ok"))
        field.wordRecorded()
        assertEquals("ok", field.textToRecord(fresh = null, cached = "ok"))

        val line = parse(TrialEvents.field(here, zone, "send", long))
        assertEquals(listOf("field", "send"), line.strings("e", "reason"))
        assertEquals(long.takeLast(TrialEvents.FIELD_TEXT), line.string("text"))
        // Cut inside a character: the half left at the start goes.
        val emoji = "😀".repeat(1000) + "a"
        val cut = parse(TrialEvents.field(here, zone, "finish", emoji)).string("text")
        assertEquals(TrialEvents.FIELD_TEXT - 1, cut.length)
        assertTrue(cut[0].isHighSurrogate())
    }

    // ── Where it is kept ───────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `each day has a file of its own that starts with the header`() {
        val dir = tempDir()
        val files = TrialLogFiles(dir) { day -> TrialEvents.header(day, "6.4.0-bench-v3 (142)", "b899e2a8", "Pixel", 34) }
        files.append("2026-10-15", TrialEvents.capital(here, zone, "i", "I"))
        files.append("2026-10-15", TrialEvents.undo(here, zone, "chip", "correction", "yurt", "hurt"))
        files.append("2026-10-16", TrialEvents.capital(here, zone, "i", "I"))
        files.flush()
        assertEquals(listOf("typing-2026-10-15.jsonl", "typing-2026-10-16.jsonl"), files.files().map { it.name })
        val first = files.files().first().readLines()
        assertEquals(3, first.size)
        assertTrue(first[0].startsWith(TrialEvents.HEADER_START))
        val header = parse(first[0])
        assertEquals(
            listOf("2026-10-15", "6.4.0-bench-v3 (142)", "b899e2a8", "Pixel"),
            header.strings("day", "app", "commit", "device"),
        )
        val stats = files.stats()
        assertEquals(3, stats.events)
        assertEquals("2026-10-15T09:12:03.123+02:00", stats.since)
        files.deleteAll()
        assertEquals(emptyList(), files.files())
        assertEquals(0, files.stats().events)
        assertNull(files.stats().since)
    }

    @Test
    fun `the oldest day goes first, and a day that alone fills the files takes no more`() {
        val dir = tempDir()
        val header = "{\"header\":\"h\"}" // 15 bytes with its line break
        val line = "x".repeat(100) // 101
        val files = TrialLogFiles(dir, maxBytes = 1000) { header }
        repeat(5) { files.append("2026-10-13", line) } // 520 bytes
        repeat(5) { files.append("2026-10-14", line) } // 1040 in all: the 13th goes
        files.flush()
        assertEquals(listOf("typing-2026-10-14.jsonl"), files.files().map { it.name })
        repeat(10) { files.append("2026-10-14", line) } // full after five more
        files.flush()
        val full = File(dir, TrialLogFiles.nameOf("2026-10-14"))
        assertEquals(15L + 10 * 101, full.length())
        files.append("2026-10-14", line)
        files.flush()
        assertEquals(15L + 10 * 101, full.length(), "a full day takes no more")
        files.append("2026-10-15", line) // a new day: the full one goes
        files.flush()
        assertEquals(listOf("typing-2026-10-15.jsonl"), files.files().map { it.name })
        assertEquals(listOf(header, line), files.files().single().readLines())
    }

    @Test
    fun `the keyboard's thread only hands an event over, and the log's thread writes them in order`() {
        val dir = tempDir()
        val thread = TrialLogThread { TrialLogFiles(dir) { day -> TrialEvents.header(day, "v", "c", "d", 34) } }
        val events = 20_000
        val started = System.nanoTime()
        repeat(events) { i -> thread.post(time) { zone -> TrialEvents.capital(here, zone, "i$i", "I$i") } }
        val perEvent = (System.nanoTime() - started) / events
        fun lines() = thread.call { files ->
            files!!.flush()
            files.files().single().readLines()
        }
        val lines = lines()
        assertEquals(events + 1, lines.size)
        assertEquals("i0", parse(lines[1]).string("typed"))
        assertEquals("i${events - 1}", parse(lines.last()).string("typed"))
        println("TrialLogThread.post: ${perEvent / 1000.0} µs an event on the keyboard's thread")
        assertTrue(perEvent < 100_000, "$perEvent ns an event")
        // Switched off: what is handed over is not written.
        thread.on = false
        thread.post(time) { zone -> TrialEvents.capital(here, zone, "late", "Late") }
        assertEquals(events + 1, lines().size)
    }

    @Test
    fun `the log's thread flushes once it runs out of work`() {
        val dir = tempDir()
        val thread = TrialLogThread { TrialLogFiles(dir) { day -> TrialEvents.header(day, "v", "c", "d", 34) } }
        thread.post(time) { zone -> TrialEvents.capital(here, zone, "i", "I") }
        // Read from this thread, which hands the log's thread nothing more: it flushed, as nothing else was waiting.
        val deadline = System.currentTimeMillis() + 5_000
        var lines = 0
        while (lines < 2 && System.currentTimeMillis() < deadline) {
            lines = dir.listFiles()?.singleOrNull()?.readLines()?.size ?: 0
            if (lines < 2) Thread.sleep(10)
        }
        assertEquals(2, lines)
    }
}
