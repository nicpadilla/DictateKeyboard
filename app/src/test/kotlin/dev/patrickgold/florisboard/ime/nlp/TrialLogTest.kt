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
import dev.patrickgold.florisboard.ime.nlp.latin.AutoCommitGate
import dev.patrickgold.florisboard.ime.nlp.latin.EvalKeyboard
import dev.patrickgold.florisboard.ime.nlp.latin.TrialKeys
import dev.patrickgold.florisboard.ime.nlp.latin.TrialReasons
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.zip.ZipInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The phone trial's typing log (keyboards project, phase 11): where it records nothing, and what its lines hold. */
class TrialLogTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private val time = ZonedDateTime.of(2026, 10, 15, 9, 12, 3, 123_000_000, zone).toInstant().toEpochMilli()
    private val chat = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or
        InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    private val here = TrialEvents.Here(time, "org.example.chat", chat)

    private fun parse(line: String): JsonObject = Json.parseToJsonElement(line).jsonObject

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

    private fun JsonObject.strings(vararg keys: String) = keys.map { string(it) }

    private fun JsonObject.words(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive.double

    private fun JsonObject.isOn(key: String) = key in this && getValue(key).jsonPrimitive.boolean

    /** The numbers of [key], with null for each that is none. */
    private fun JsonObject.numbers(key: String): List<Int?> =
        getValue(key).jsonArray.map { if (it is JsonNull) null else it.jsonPrimitive.int }

    /** The line [TrialEvents.word] makes for [typed], written as [wrote], parsed. */
    private fun wordLine(
        typed: String,
        wrote: String,
        end: String = TrialEvents.END_SPACE,
        before: String = "",
        isOwn: Boolean = false,
        reasons: TrialReasons.Reasons? = null,
        keys: TrialKeys.Word? = null,
        strip: List<SuggestionCandidate> = emptyList(),
        slot: Int = -1,
        firstMs: Long? = null,
        isConversion: Boolean = false,
        stays: Boolean = false,
        isUndone: Boolean = false,
    ): JsonObject {
        val word = TrialEvents.WordEnd(
            "en-US", typed, wrote, end, before, isOwn, isConversion, isTypedAgain = false, stays, isUndone, reasons,
            keys, EvalKeyboard.layout, strip, slot, firstMs,
        )
        return parse(TrialEvents.word(here, zone, word))
    }

    private fun reasons(what: TrialReasons.Reasons.() -> Unit) = TrialReasons.Reasons(0).apply(what)

    private fun decided(lead: String, isTaken: Boolean, tapOnly: String? = null) = TrialReasons.Decided(
        lead = lead,
        path = AutoCommitGate.Path.TOUCH,
        confidence = if (isTaken) 6.5012 else 1.25,
        bar = 2.0,
        isBarred = false,
        hasContext = true,
        asTyped = -14.0,
        readings = listOf(TrialReasons.Weighed(lead, -7.5), TrialReasons.Weighed("other", Double.NEGATIVE_INFINITY)),
        isTaken = isTaken,
        tapOnly = tapOnly,
    )

    /** [keys] tapped [dx] and [dy] key widths off the middle of each, those without a key nowhere. */
    private fun keysOf(keys: String, dx: Float = 0f, dy: Float = 0f, hasEnd: Boolean = true): TrialKeys.Word {
        val centres = keys.map { EvalKeyboard.centres[it.lowercaseChar()] }
        return TrialKeys.Word(
            keys,
            xs = FloatArray(keys.length) { centres[it]?.first?.plus(dx) ?: Float.NaN },
            ys = FloatArray(keys.length) { centres[it]?.second?.plus(dy) ?: Float.NaN },
            strip = IntArray(keys.length) { if (it == 1) -1 else 20 + it },
            firstAt = 0,
            waited = 3,
            isLate = false,
            hasEnd = hasEnd,
        )
    }

    private fun tempDir(): File = Files.createTempDirectory("trial-log").toFile().apply { deleteOnExit() }

    private fun excludes(type: Int, options: Int = 0, pkg: String = "org.example.chat", hint: String? = null) =
        TrialEvents.excludes(type, options, pkg, hint)

    // ── What is never recorded ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `every kind of password field is never recorded`() {
        val text = InputType.TYPE_CLASS_TEXT
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) {
            assertTrue(excludes(text or variation), "text variation $variation")
            assertTrue(excludes(text or variation or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS), "a flag, $variation")
        }
        assertTrue(excludes(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD), "number password")
    }

    @Test
    fun `a field whose hint asks for a secret is never recorded`() {
        for (hint in listOf(
            "Password", "Enter your passcode", "PIN", "Card number", "CVV", "6-digit verification code",
            "One-time code",
        )) {
            assertTrue(excludes(chat, hint = hint), hint)
        }
        for (hint in listOf("Message", "Search", "Add a comment", "Pinned note", "Opinion")) {
            assertFalse(excludes(chat, hint = hint), hint)
        }
    }

    @Test
    fun `a field that asks for no learning is never recorded, as private browsing asks`() {
        val noLearning = EditorInfoCompat.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertTrue(excludes(chat, noLearning))
        assertTrue(excludes(InputType.TYPE_CLASS_TEXT, noLearning or 0x3), "with Go")
    }

    @Test
    fun `fields that hold no words, addresses and terminals are never recorded`() {
        for (type in listOf(
            InputType.TYPE_NULL,
            InputType.TYPE_CLASS_NUMBER,
            InputType.TYPE_CLASS_PHONE,
            InputType.TYPE_CLASS_DATETIME,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )) {
            assertTrue(excludes(type), "input type $type")
        }
        assertTrue(excludes(InputType.TYPE_CLASS_TEXT, pkg = "com.termux"))
    }

    @Test
    fun `a field in which the keyboard changes nothing whatever is typed is never recorded`() {
        val text = InputType.TYPE_CLASS_TEXT
        val corrects = InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        val web = text or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
        for (type in listOf(
            text or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or corrects,
            text or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS or corrects,
            text or InputType.TYPE_TEXT_VARIATION_PHONETIC,
            text or InputType.TYPE_TEXT_VARIATION_FILTER,
            // The recipients of a mail.
            text or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE,
            // A terminal or a login on a web page, with autocorrect off.
            web,
        )) {
            assertTrue(excludes(type), "input type $type")
        }
        for (hint in listOf("Username", "Email", "Benutzername", "IBAN", "Coupon")) {
            assertTrue(excludes(text, hint = hint), hint)
        }
        assertFalse(excludes(web or corrects))
        assertFalse(excludes(text, hint = "Notes"))
    }

    @Test
    fun `a field that asks for no suggestions is recorded only where the user overrules that`() {
        val quiet = chat or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertTrue(excludes(quiet))
        assertFalse(TrialEvents.excludes(quiet, 0, "org.example.chat", null, ignoresAppBlock = true))
        val password = quiet or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertTrue(TrialEvents.excludes(password, 0, "org.example.chat", null, ignoresAppBlock = true))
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
            assertFalse(excludes(type), "input type $type")
        }
    }

    @Test
    fun `a field that was not to be recorded once is not until the keyboard leaves it`() {
        val field = TrialField()
        assertTrue(field.allows(isExcluded = false))
        // Incognito switched on and off again, or a password field that shows its text now.
        assertFalse(field.allows(isExcluded = true))
        assertFalse(field.allows(isExcluded = false))
        field.finished()
        assertTrue(field.allows(isExcluded = false), "the next field")
        // Incognito switched on by its key before any word ended.
        field.close()
        assertFalse(field.allows(isExcluded = false))
    }

    @Test
    fun `numbers and codes are made unreadable, and nothing else`() {
        for ((text, masked) in listOf(
            "my card is 4111 1111 1111 1111 ok" to "my card is #### #### #### #### ok",
            "call 555-123-4567" to "call ###-###-####",
            "use hunter2pass here" to "use xxxxxx#xxxx here",
            "at 10:30 in room 12, top10 of the 90s" to "at 10:30 in room 12, top10 of the 90s",
            "no digits at all" to "no digits at all",
        )) {
            assertEquals(masked, TrialEvents.masked(text))
            assertEquals(text.length, masked.length)
        }
        val line = wordLine("hunter2pass", "hunter2pass", before = "it is 123456", keys = keysOf("hunter2pass "))
        assertEquals("xxxxxx#xxxx", line.string("typed"))
        assertEquals(listOf("it", "is", "######"), line.words("before"))
        assertFalse("keys" in line || "taps" in line || "strip" in line)
        // Typed and erased again.
        assertFalse("keys" in wordLine("hi", "hi", keys = keysOf("12345⌫⌫⌫⌫⌫hi ")))
        assertEquals("ref ######", parse(TrialEvents.field(here, zone, "send", "ref 778899")).string("text"))
    }

    // ── What a line holds ──────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a correction carries what the corrector made of the word`() {
        val line = wordLine(
            "drea", "dream", before = "I had a",
            reasons = reasons {
                decided = decided("dream", isTaken = true)
                addRule("dream", TrialReasons.DECISION)
            },
        )
        assertEquals("2026-10-15T09:12:03.123+02:00", line.string("t"))
        assertEquals(
            listOf("word", "org.example.chat", "TEXT", "SHORT_MESSAGE", "en-US", "drea", "dream", "space", "decision"),
            line.strings("e", "app", "class", "variation", "lang", "typed", "wrote", "end", "src"),
        )
        assertEquals(listOf("I", "had", "a"), line.words("before"))
        assertEquals(listOf("dream", "TOUCH"), line.strings("lead", "path"))
        assertEquals(listOf(6.5, 2.0, -14.0), listOf(line.number("conf"), line.number("bar"), line.number("asTyped")))
        assertTrue(line.isOn("context"))
        assertFalse("barred" in line || "slip" in line || "table" in line || "slot" in line)
        val readings = line.getValue("readings").jsonArray.map { it.jsonArray }
        assertEquals("dream", readings[0][0].jsonPrimitive.content)
        assertEquals(-7.5, readings[0][1].jsonPrimitive.double)
        assertEquals(JsonNull, readings[1][1], "no number for one that cannot be")
    }

    @Test
    fun `a word left alone says what it was close to`() {
        val left = decided("dream", isTaken = false)
        val line = wordLine("drea", "drea", end = ".", reasons = reasons { decided = left })
        assertFalse("src" in line, "the word stood as typed")
        assertEquals("dream", line.string("lead"))
        assertTrue(line.number("conf") < line.number("bar"))
        val weak = TrialReasons.Slip("job", 2.5, 4.0, isTaken = false)
        val slip = wordLine("jog", "jog", reasons = reasons { slip = weak }).getValue("slip").jsonObject
        assertEquals("job", slip.string("to"))
        assertEquals(2.5 to 4.0, slip.number("nats") to slip.number("limit"))
        assertFalse(slip.isOn("on"))
    }

    @Test
    fun `an unasked change says which rule made it`() {
        fun source(typed: String, wrote: String, isOwn: Boolean = false, what: TrialReasons.Reasons.() -> Unit = {}) =
            wordLine(typed, wrote, isOwn = isOwn, reasons = reasons(what)).string("src")
        fun ruled(typed: String, wrote: String, by: String) = source(typed, wrote) { addRule(wrote.lowercase(), by) }
        assertEquals("own", source("monzi", "Monzo", isOwn = true))
        assertEquals("table", source("chekc", "check") { table = "check" })
        assertEquals("slip", source("jog", "job") { slip = TrialReasons.Slip("job", 5.0, 4.0, isTaken = true) })
        val pair = TrialReasons.Slip("we're", Double.POSITIVE_INFINITY, 4.0, isTaken = true)
        assertEquals("pair", source("were", "we're") { slip = pair })
        for (by in listOf("decision", "accent", "touch", "spelling", "rather")) {
            assertEquals(by, ruled("Drea", "Dream", by))
        }
        // In capitals among others, and with the apostrophe the user types.
        assertEquals("decision", source("DKNT", "DON’T") { addRule("don't", "decision") })
        assertEquals("case", source("monday", "Monday") { table = "Monday" })
        assertEquals("case", source("o’brien", "O'Brien"))
        assertEquals("apostrophe", source("shes", "she's"))
        assertEquals("conversion", wordLine("nihao", "你好", isConversion = true).string("src"))
        assertEquals("other", source("tset", "test"), "a rule the log knows nothing of")
        // The table speaks before the corrector and keeps its word.
        val both = wordLine(
            "chekc", "check",
            reasons = reasons {
                table = "check"
                decided = decided("check", isTaken = true)
            },
        )
        assertEquals("table", both.string("src"))
    }

    @Test
    fun `what the user took back before and a field that takes no change are told`() {
        assertTrue(wordLine("yurt", "yurt", reasons = reasons { isTakenBackBefore = true }).isOn("tookBack"))
        for (before in listOf("see example.com/", "ask @", "run `cta and ")) {
            assertTrue(wordLine("yurt", "yurt", before = before).isOn("exact"), before)
        }
        val plain = wordLine("yurt", "yurt", before = "the old ")
        assertFalse("tookBack" in plain || "exact" in plain || "stays" in plain || "held" in plain || "kept" in plain)
        assertTrue(wordLine("yurt", "yurt", isUndone = true).isOn("tookBack"))
        assertTrue(wordLine("yurt", "yurt", stays = true).isOn("stays"))
    }

    @Test
    fun `a change that was ready and not written is told, and what kept a word`() {
        val held = wordLine("wouls", "wouls", end = "'", reasons = reasons { marked = "would" })
        assertEquals("would", held.string("held"))
        assertEquals("Monday", wordLine("monday", "monday", reasons = reasons { marked = "Monday" }).string("held"))
        assertFalse("held" in wordLine("wouls", "would", reasons = reasons { marked = "would" }))
        assertFalse("held" in wordLine("WOULS", "WOULD", reasons = reasons { marked = "would" }), "in capitals")
        val name = wordLine("Kaern", "Kaern", reasons = reasons { kept = setOf(TrialReasons.NAME_IN_SENTENCE) })
        assertEquals(listOf("name"), name.words("kept"))
    }

    @Test
    fun `the strip's first five words are kept, and no clip, emoji or chip`() {
        val clip = object : SuggestionCandidate {
            override val text: CharSequence = "a copied password"
            override val secondaryText: CharSequence? = null
            override val confidence = 1.0
            override val isEligibleForAutoCommit = false
            override val isEligibleForUserRemoval = false
            override val icon: ImageVector? = null
            override val sourceProvider: SuggestionProvider? = null
        }
        val strip = listOf(clip) + listOf("a", "b", "c", "d", "e", "f").map { WordSuggestionCandidate(it) }
        assertEquals(listOf("a", "b", "c", "d", "e"), wordLine("a", "a", strip = strip).words("strip"))
        assertEquals(listOf("a", "b", "c", "d", "e"), wordLine("x", "a", strip = strip).words("strip"))
    }

    @Test
    fun `the log distinguishes a tap from an ignored offer and leaves out an offer that never appeared`() {
        val why = reasons { decided = decided("shot", false, tapOnly = "shit") }
        val strip = listOf("Shkt", "Shot", "Shit").map { WordSuggestionCandidate(it) }
        val pick = wordLine("Shkt", "Shit", end = TrialEvents.END_PICK, slot = 2, reasons = why, strip = strip)
        assertEquals(listOf("Shit", "pick", "Shit"), pick.strings("tapOnly", "end", "wrote"))
        assertFalse("src" in pick)
        assertEquals("Shit", wordLine("Shkt", "Shkt", reasons = why, strip = strip).string("tapOnly"))
        assertFalse("tapOnly" in wordLine("Shkt", "Shkt", reasons = why, strip = strip.take(2)))
    }

    @Test
    fun `a strip pick carries the typed word, the word picked and its place`() {
        val keys = keysOf("helo", hasEnd = false)
        val line = wordLine("helo", "hello", end = TrialEvents.END_PICK, slot = 1, keys = keys)
        assertEquals(listOf("helo", "hello", "pick", "helo"), line.strings("typed", "wrote", "end", "keys"))
        assertEquals(1, line.getValue("slot").jsonPrimitive.int)
        assertFalse("src" in line, "a pick is the user's own choice")
    }

    @Test
    fun `the taps are told from the middle of the key each one typed`() {
        val layout = EvalKeyboard.layout
        val keys = keysOf("hp⌫ome ", dx = 0.2f * layout.pitchX, dy = -0.1f * layout.pitchY)
        val line = wordLine("home", "home", keys = keys, firstMs = 812)
        assertEquals("hp⌫ome ", line.string("keys"))
        val taps = line.numbers("taps").chunked(2)
        assertEquals(7, taps.size)
        for (i in listOf(0, 1, 3, 4, 5)) assertEquals(listOf<Int?>(20, -10), taps[i], "key $i")
        assertEquals(listOf(null, null), taps[2], "the backspace")
        assertEquals(listOf(20, null, 22, 23, 24, 25, 26), line.numbers("ms"))
        assertEquals(3.0, line.number("wait"))
        assertEquals(812.0, line.number("first"))
        assertFalse("late" in line)
    }

    @Test
    fun `a tap far from its key was on another page of keys`() {
        val layout = EvalKeyboard.layout
        val (x, y) = EvalKeyboard.centres.getValue('h')
        fun at(dx: Float, dy: Float) = TrialEvents.offsetOf('h', x + dx, y + dy, layout)
        assertEquals(0 to 0, at(0f, 0f))
        assertEquals(50 to 0, at(0.5f * layout.pitchX, 0f))
        assertNull(at(3f, 0f))
        assertNull(at(0f, 2f * layout.pitchY))
        assertNull(TrialEvents.offsetOf('é', x, y, layout), "no key of its own")
        assertNull(at(Float.NaN, 0f))
    }

    @Test
    fun `the keys of another word are left out`() {
        assertEquals("home ", wordLine("home", "home", keys = keysOf("cathome ")).string("keys"))
        val finishedHere = wordLine("words", "words", keys = keysOf("⌫s "))
        assertFalse("keys" in finishedHere || "taps" in finishedHere)
        assertEquals(3.0, finishedHere.number("wait"), "the space was waited for all the same")
    }

    @Test
    fun `the keyboard's layout and settings`() {
        val line = parse(TrialEvents.layoutLine(time, zone, TrialEvents.layout(EvalKeyboard.layout)))
        assertEquals("layout", line.string("e"))
        assertEquals(EvalKeyboard.layout.size, line.getValue("keys").jsonArray.size)
        assertTrue(line.number("pitchX") > 0 && line.number("pitchY") > 0)
        assertTrue("dp" in line && "space" in line)
        val settings = parse(TrialEvents.settingsLine(time, zone, mapOf("strength" to "BALANCED")))
        assertEquals(listOf("settings", "BALANCED"), settings.strings("e", "strength"))
    }

    @Test
    fun `take-backs, capitals, glides, shortcuts and revisions`() {
        val undo = parse(TrialEvents.undo(here, zone, "backspace", "correction", "yurt", "hurt"))
        assertEquals(
            listOf("undo", "backspace", "correction", "yurt", "hurt"),
            undo.strings("e", "by", "kind", "restored", "removed"),
        )
        val kept = parse(TrialEvents.undoKept(here, zone, "yurt", "hurt"))
        assertEquals(listOf("undo_kept", "yurt", "hurt"), kept.strings("e", "restored", "removed"))
        val capital = parse(TrialEvents.capital(here, zone, "i", "I"))
        assertEquals(listOf("capital", "i", "I"), capital.strings("e", "typed", "wrote"))
        val glide = parse(TrialEvents.glide(here, zone, "en", "hello"))
        assertEquals(listOf("glide", "hello"), glide.strings("e", "wrote"))
        val shortcut = parse(TrialEvents.snippet(here, zone, "addr"))
        assertEquals(listOf("snippet", "addr"), shortcut.strings("e", "typed"))
        val lead = TrialReasons.Revised(TrialReasons.SLIP, 6.25, 4.0)
        val revision = parse(TrialEvents.revision(here, zone, "while", "whole", "lot", "It was a ", lead))
        assertEquals(
            listOf("revision", "while", "whole", "lot", "slip"),
            revision.strings("e", "typed", "wrote", "next", "src"),
        )
        assertEquals(listOf("It", "was", "a"), revision.words("before"))
        assertEquals(6.25 to 4.0, revision.number("nats") to revision.number("limit"))
        val byTable = TrialReasons.Revised(TrialReasons.PAIR, Double.NaN, Double.NaN)
        val pair = parse(TrialEvents.revision(here, zone, "were", "we're", "going", "", byTable))
        assertEquals("pair", pair.string("src"))
        assertFalse("nats" in pair || "limit" in pair)
    }

    @Test
    fun `the words before keep the last twelve, and a line break as a word`() {
        val text = (1..15).joinToString(" ") { "w$it" } + "\nHi  there,\t"
        assertEquals((7..15).map { "w$it" } + listOf("\n", "Hi", "there,"), TrialEvents.wordsBefore(text))
        assertEquals(emptyList(), TrialEvents.wordsBefore(""))
        assertEquals(emptyList(), TrialEvents.wordsBefore("   "))
    }

    @Test
    fun `a field's text is recorded once for the words typed in it, and its end at most`() {
        val field = TrialField()
        assertFalse(field.takesText(), "nothing was typed: the text is somebody else's")
        field.wordRecorded()
        assertTrue(field.takesText())
        assertFalse(field.takesText(), "sent, then emptied")
        field.wordRecorded()
        field.finished()
        assertFalse(field.takesText())

        val long = "word ".repeat(600)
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
        val version = "6.5.1-bench (144)"
        val files = TrialLogFiles(dir) { day -> TrialEvents.header(day, version, "b899e2a8", "Pixel", 34) }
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
            listOf("2026-10-15", version, "b899e2a8", "Pixel"),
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
    fun `each day's file says once what its lines are to be read by, and again when that changes`() {
        val files = TrialLogFiles(tempDir()) { "{\"header\":\"h\"}" }
        var made = 0
        fun word(day: String, settings: String) {
            files.describe(day, "settings", settings) { settings.also { made++ } }
            files.append(day, "word")
        }
        word("2026-10-15", "a")
        word("2026-10-15", "a")
        word("2026-10-15", "b")
        word("2026-10-16", "b")
        files.flush()
        val lines = files.files().map { it.readLines().drop(1) }
        assertEquals(listOf(listOf("a", "word", "word", "b", "word"), listOf("b", "word")), lines)
        assertEquals(3, made)
        files.deleteAll()
        word("2026-10-16", "b")
        files.flush()
        assertEquals(listOf("b", "word"), files.files().single().readLines().drop(1), "after the log was deleted")
    }

    @Test
    fun `the archive holds every day's file`() {
        val files = TrialLogFiles(tempDir()) { day -> "{\"header\":\"$day\"}" }
        for (day in listOf("2026-10-15", "2026-10-16")) files.append(day, "line of $day")
        val out = ByteArrayOutputStream()
        files.zipTo(out)
        val found = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                found[entry.name] = zip.readBytes().decodeToString()
            }
        }
        assertEquals(files.files().associate { it.name to it.readText() }, found)
        assertTrue(found.getValue("typing-2026-10-16.jsonl").endsWith("line of 2026-10-16\n"))
    }

    private fun threadOver(dir: File, batchMs: Long = 60_000) =
        TrialLogThread(batchMs) { TrialLogFiles(dir) { day -> TrialEvents.header(day, "v", "c", "d", 34) } }

    private fun TrialLogThread.capital(word: String, flush: Boolean = false) = post(time, flush) { files, day, zone ->
        files.append(day, TrialEvents.capital(here, zone, word, word.uppercase()))
    }

    private fun linesIn(dir: File): Int = dir.listFiles()?.singleOrNull()?.readLines()?.size ?: 0

    @Test
    fun `the log's thread writes what it is handed in order, and nothing once switched off`() {
        val dir = tempDir()
        val thread = threadOver(dir)
        repeat(1_000) { thread.capital("i$it") }
        fun lines() = thread.call { files -> checkNotNull(files).also { it.flush() }.files().single().readLines() }
        val lines = lines()
        assertEquals(1_001, lines.size)
        assertEquals("i0", parse(lines[1]).string("typed"))
        assertEquals("i999", parse(lines.last()).string("typed"))
        thread.on = false
        thread.capital("late")
        assertEquals(1_001, lines().size)
    }

    @Test
    fun `a thread that has fallen behind loses events rather than keep them all`() {
        val dir = tempDir()
        val thread = threadOver(dir)
        val gate = CountDownLatch(1)
        thread.execute { gate.await() }
        repeat(10_000) { thread.capital("i") }
        gate.countDown()
        val lines = thread.call { files -> checkNotNull(files).also { it.flush() }.files().single().readLines().size }
        assertTrue(lines in 1_900..2_002, "$lines lines")
    }

    @Test
    fun `lines reach the disk in batches, after a while and when the field is left`() {
        val dir = tempDir()
        val slow = threadOver(dir)
        slow.capital("a")
        slow.call { }
        assertTrue(linesIn(dir) < 2, "still in memory")
        slow.capital("b", flush = true)
        slow.call { }
        assertEquals(3, linesIn(dir))

        val later = tempDir()
        threadOver(later, batchMs = 50).capital("a")
        val deadline = System.currentTimeMillis() + 5_000
        while (linesIn(later) < 2 && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(2, linesIn(later))
    }
}
