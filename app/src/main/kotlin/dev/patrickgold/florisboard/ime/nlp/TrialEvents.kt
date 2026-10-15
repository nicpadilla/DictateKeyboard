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

import dev.patrickgold.florisboard.ime.editor.ImeOptions
import dev.patrickgold.florisboard.ime.editor.InputAttributes
import dev.patrickgold.florisboard.ime.nlp.latin.AutoCommitGate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * What the phone trial's typing log records, and where it records nothing (keyboards project, phase 11): its rules and
 * the shape of its lines, apart from Android so that the tests run them as they are. [TrialLog] puts them to work.
 *
 * Every line is one JSON object with the time (`t`, local, with its offset), the event (`e`), the app's package (`app`)
 * and the field's input class and variation (`class`, `variation`). The events:
 *  - `word`, a word that ended: `typed`, the letters as typed; `wrote`, what the keyboard wrote for them; `end`, how
 *    the word ended (`space`, `enter`, `pick` for a word taken from the strip, or the mark that ended it); `lang`, the
 *    keyboard's language; `before`, up to [WORDS_BEFORE] words in front of it in the field, a line break as "\n". Where
 *    the English corrector decided on the word: `path` (TOUCH, SPELLING, CLASSIC, COMPLETION, TWO_EDITS or SPLIT),
 *    `conf` (how far the lead led every other reading, in nats), `lead`, `runnerUp` (the best other reading, or the
 *    word as typed when keeping it came second) and `context` (whether there were words before to weigh), whether or
 *    not the keyboard took it. `table` is the bundled misspelling table's fix for the word: the table answers before
 *    the corrector, which is never asked about a word the table fixes and no word begins with (`chekc`), so such a
 *    word has no `path`. Where the keyboard changed the word unasked, `src` says what changed it: `table`, `decision`,
 *    `personal` (one of the user's own words) or `other` (a capital, an apostrophe or a letter put back, another
 *    language). `strip` holds the strip's first [STRIP_WORDS] words when the word stood as typed, `slot` the place in
 *    the strip of a word picked from it;
 *  - `capital`, a capital Space wrote once the word stood (`i` to `I`): `typed`, `wrote`;
 *  - `undo`, a change taken back: `by` (`backspace` or `chip`), `kind` (`correction`, `capital`, `conversion` or
 *    `revision`), `restored`, the word put back, and `removed`, the keyboard's;
 *  - `undo_kept`, a take-back that stood, and so counts (phase 4b): `restored`, `removed`;
 *  - `revision`, a word changed one word back once the next one ended (phase 6): `typed`, `wrote`, `next` and `before`;
 *  - `field`, the field's text before the cursor as the user left it, its last [FIELD_TEXT] characters at most:
 *    `reason` (`send`, `done`, `go`, `search`, `next` or `previous` for the field's action at Enter, `hidden` when the
 *    keyboard closed, `finish` when the keyboard left the field, `emptied` when the app emptied the field, as most do
 *    on sending) and `text`. Once emptied, the field gives nothing more: its text is then the keyboard's own copy, the
 *    last 256 characters or so.
 *
 * Each file starts with a header line ([header]): the log's `format`, its `day`, the `app`'s version, the `commit` it
 * was built from, the `device` and its `android` version.
 */
internal object TrialEvents {
    /** Words in front of a word, at most. */
    const val WORDS_BEFORE = 12

    /** Characters of a field's text, at most: its end, before the cursor. */
    const val FIELD_TEXT = 2000

    /** Words of the strip, for a word left as typed. */
    const val STRIP_WORDS = 3

    /** How a word picked from the strip ends. */
    const val END_PICK = "pick"

    /** How a header line starts, and no event line. */
    const val HEADER_START = "{\"header\":"

    private const val FORMAT = 1

    /**
     * A field's text this long or longer may be the end of a longer one, cut where the keyboard's content stops (it keeps
     * 256 characters before the cursor).
     */
    private const val CACHED_TEXT = 200

    /** Rounding a score may leave between the lead's score less its confidence and the rival's. */
    private const val SCORE_SLACK = 1e-9

    private val PASSWORDS = setOf(
        InputAttributes.Variation.PASSWORD,
        InputAttributes.Variation.VISIBLE_PASSWORD,
        InputAttributes.Variation.WEB_PASSWORD,
    )

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")

    /** Where an event happened: when ([time], in milliseconds since the epoch), the app's package and the input type. */
    class Here(val time: Long, val pkg: String?, val inputType: Int)

    /**
     * Whether nothing typed in a field of [inputType] and [imeOptions] may be recorded:
     *  - every kind of password field: a text, visible, web or number password;
     *  - a field that asks for no learning ([ImeOptions.flagNoPersonalizedLearning]), as private browsing does, whatever
     *    the incognito setting makes of it;
     *  - anything typed while Dictate's incognito mode is on ([incognito]);
     *  - a field that holds no words: numbers, phone numbers and dates, where a PIN is often asked for without being
     *    marked as a password, and a field whose text the keyboard cannot read, such as a terminal, whose prompts ask for
     *    passwords unmarked.
     */
    fun excludes(inputType: Int, imeOptions: Int, incognito: Boolean): Boolean {
        val attributes = InputAttributes.wrap(inputType)
        return incognito || attributes.type != InputAttributes.Type.TEXT || attributes.variation in PASSWORDS ||
            ImeOptions.wrap(imeOptions).flagNoPersonalizedLearning
    }

    /**
     * The last [max] words of [text], the field in front of a word: split at spaces, with each line break kept as a word
     * of its own ("\n"), since a sentence starts after one.
     */
    fun wordsBefore(text: CharSequence, max: Int = WORDS_BEFORE): List<String> {
        val words = ArrayList<String>()
        val word = StringBuilder()
        fun endWord() {
            if (word.isEmpty()) return
            words.add(word.toString())
            word.setLength(0)
        }
        for (c in text) {
            when {
                c == '\n' -> {
                    endWord()
                    words.add("\n")
                }
                c.isWhitespace() -> endWord()
                else -> word.append(c)
            }
        }
        endWord()
        return if (words.size > max) words.subList(words.size - max, words.size).toList() else words
    }

    /** The first [STRIP_WORDS] words of the strip [candidates]: no clip, emoji or sum, and not the restore chip. */
    fun stripWords(candidates: List<SuggestionCandidate>): List<String> = candidates.asSequence()
        .filterIsInstance<WordSuggestionCandidate>()
        .map { it.text.toString() }
        .take(STRIP_WORDS)
        .toList()

    /**
     * The text of a field to record when it is left: [fresh], as the editor gives it, or [cached], as the keyboard last
     * saw it, where the editor gives nothing. Null for no text, or when it is the text recorded last ([last]) or, for a
     * text as long as the keyboard's content keeps, its end: one field is often left several ways at once (sent, then
     * emptied or restarted), and was recorded the first time.
     */
    fun fieldTextToRecord(fresh: String?, cached: String, last: String?): String? {
        val text = fresh?.takeIf { it.isNotEmpty() } ?: cached
        if (text.isBlank()) return null
        if (last != null && (text == last || text.length >= CACHED_TEXT && last.endsWith(text))) return null
        return text
    }

    /** The day [time] falls on in [zone], as the log's file for it is named. */
    fun day(time: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(time).atZone(zone))

    fun header(day: String, version: String, commit: String, device: String, android: Int): String = buildJsonObject {
        put("header", "dictate-trial-typing-log")
        put("format", FORMAT)
        put("day", day)
        put("app", version)
        put("commit", commit)
        put("device", device)
        put("android", android)
    }.toString()

    /**
     * A word that ended: [typed], written as [wrote], ended by [end], after the field's text [before] it, with the English
     * corrector's [decision] when it was made for this very word, the misspelling table's [tableFix] for it, [personal]
     * when one of the user's own words replaced it, the strip [candidates] for a word left as typed, and the [slot] in
     * the strip of a word picked from it.
     */
    fun word(
        here: Here,
        zone: ZoneId,
        lang: String,
        typed: String,
        wrote: String,
        end: String,
        before: CharSequence,
        decision: AutoCommitGate.Decision?,
        tableFix: String?,
        personal: Boolean,
        candidates: List<SuggestionCandidate>,
        slot: Int = -1,
    ): String = line(here, "word", zone) {
        put("lang", lang)
        put("typed", typed)
        put("wrote", wrote)
        put("end", end)
        putWords("before", wordsBefore(before))
        val decided = decision?.takeIf { it.word == typed }
        if (decided != null) putDecision(decided, typed)
        if (tableFix != null) put("table", tableFix)
        if (end != END_PICK && wrote != typed) {
            put(
                "src",
                when {
                    personal -> "personal"
                    // The table holds the slot before the corrector decides, and keeps it.
                    tableFix != null && tableFix.equals(wrote, ignoreCase = true) -> "table"
                    decided != null && decided.lead.equals(wrote, ignoreCase = true) -> "decision"
                    else -> "other"
                },
            )
        }
        if (slot >= 0) put("slot", slot)
        if (end != END_PICK && wrote == typed) putWords("strip", stripWords(candidates))
    }

    fun capital(here: Here, zone: ZoneId, typed: String, wrote: String): String = line(here, "capital", zone) {
        put("typed", typed)
        put("wrote", wrote)
    }

    fun undo(here: Here, zone: ZoneId, by: String, kind: String, restored: String, removed: String): String =
        line(here, "undo", zone) {
            put("by", by)
            put("kind", kind)
            put("restored", restored)
            put("removed", removed)
        }

    fun undoKept(here: Here, zone: ZoneId, restored: String, removed: String): String = line(here, "undo_kept", zone) {
        put("restored", restored)
        put("removed", removed)
    }

    fun revision(here: Here, zone: ZoneId, typed: String, wrote: String, next: String, before: CharSequence): String =
        line(here, "revision", zone) {
            put("typed", typed)
            put("wrote", wrote)
            put("next", next)
            putWords("before", wordsBefore(before))
        }

    fun field(here: Here, zone: ZoneId, reason: String, text: String): String = line(here, "field", zone) {
        put("reason", reason)
        // The end of the text, without half a character at its start.
        val end = text.takeLast(FIELD_TEXT)
        put("text", if (end.isNotEmpty() && end[0].isLowSurrogate()) end.substring(1) else end)
    }

    private inline fun line(here: Here, event: String, zone: ZoneId, fields: JsonObjectBuilder.() -> Unit): String {
        val attributes = InputAttributes.wrap(here.inputType)
        return buildJsonObject {
            put("t", TIME.format(Instant.ofEpochMilli(here.time).atZone(zone)))
            put("e", event)
            put("app", here.pkg)
            put("class", attributes.type.name)
            put("variation", attributes.variation.name)
            fields()
        }.toString()
    }

    private fun JsonObjectBuilder.putWords(key: String, words: List<String>) {
        putJsonArray(key) { for (word in words) add(word) }
    }

    /**
     * The corrector's [decision] for [typed]: the rule that put its lead forward, how far the lead led, the lead, the
     * runner-up and whether there were words before to weigh.
     */
    private fun JsonObjectBuilder.putDecision(decision: AutoCommitGate.Decision, typed: String) {
        put("path", decision.path.name)
        put("conf", rounded(decision.confidence))
        put("lead", decision.lead)
        // The confidence is the lead's score less the higher of the rival's and that of keeping the word as typed.
        val second = decision.score - decision.confidence
        put("runnerUp", decision.rivalWord?.takeIf { decision.rival >= second - SCORE_SLACK } ?: typed)
        put("context", decision.hasContext)
    }

    private fun rounded(value: Double): Double? = if (value.isFinite()) Math.round(value * 1000.0) / 1000.0 else null
}

/**
 * What the typing log keeps of the field being typed in (keyboards project, phase 11): whether incognito was on at any
 * time in it, which keeps the whole field out of the log, its text included, and the text recorded last as a field was
 * left ([TrialEvents.fieldTextToRecord]). Used on the main thread, but for [incognitoOn].
 */
internal class TrialField {
    @Volatile
    private var incognitoSeen = false

    private var lastText: String? = null

    /**
     * The keyboard left the field. Not when the field restarts, which an app may do with text in it that was typed while
     * incognito was on.
     */
    fun finished() {
        incognitoSeen = false
    }

    /** Incognito was switched on: nothing more of this field is recorded, until the keyboard leaves it. */
    fun incognitoOn() {
        incognitoSeen = true
    }

    /** Whether an event may be recorded now: the field is not [excluded], and incognito has not been on in it. */
    fun allows(excluded: Boolean, incognito: Boolean): Boolean {
        if (incognito) incognitoSeen = true
        return !excluded && !incognitoSeen
    }

    /** A word was recorded: the field's text as the user leaves it next is recorded even if it reads as before. */
    fun wordRecorded() {
        lastText = null
    }

    /** The text to record as the field is left ([TrialEvents.fieldTextToRecord]), now taken as recorded; or null. */
    fun textToRecord(fresh: String?, cached: String): String? =
        TrialEvents.fieldTextToRecord(fresh, cached, lastText)?.also { lastText = it }
}
