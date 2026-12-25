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
import dev.patrickgold.florisboard.ime.editor.mayChangeUnasked
import dev.patrickgold.florisboard.ime.editor.mayIgnoreNoSuggestionsFlag
import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo
import dev.patrickgold.florisboard.ime.nlp.latin.TrialKeys
import dev.patrickgold.florisboard.ime.nlp.latin.TrialReasons
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * What the phone trial's typing log records, and where it records nothing (keyboards project, phase 11): its rules and
 * the shape of its lines, apart from Android so that the tests run them as they are. [TrialLog] puts them to work.
 *
 * Every line is one JSON object with the time (`t`, local, with its offset) and the event (`e`). What happened in a
 * field also has the app's package (`app`) and the field's input class and variation (`class`, `variation`):
 *
 *  - `word`, a word that ended. `typed`, the letters as typed; `wrote`, what the keyboard wrote for them; `end`, how it
 *    ended: `space`, `enter` for a line break, `sent` for an Enter that sends or submits and so corrects nothing,
 *    `emoji`, `pick` for a word or an emoji taken from the strip, at the place `slot`, or the mark that ended it.
 *    `lang`, the keyboard's language; `before`, up to [WORDS_BEFORE] words in front of it, a line break as "\n";
 *    `strip`, the first [STRIP_WORDS] words of the strip as it stood.
 *
 *    What the rules made of it, each only where it had something to say: `table`, the fix the list of misspellings has;
 *    `lead`, the word the corrector would write for one the word list lacks, with the `path` it came by, `conf`, how
 *    far it led all others in nats, and `bar`, how far it had to; `barred`, where Space never writes it unasked;
 *    `context`, whether words before were weighed; `asTyped`, what spoke for the word as it stands, and `readings`, the
 *    likeliest others with the same. `slip`, the word a listed one was most likely a slip of, with its `nats` and their
 *    `limit`, without both for a pair with an apostrophe, and `on`, whether that was enough.
 *
 *    `src` says what changed a word unasked: `own` (one of the user's words), `table`, `slip`, `pair`, `decision`,
 *    `rather` for another word than the contraction the letters also are (`im` to "in"), `case` and `apostrophe` for a
 *    change of nothing else, `accent` for the letters of a language that a plain keyboard lacks, `touch` and `spelling`
 *    for the corrector of the other languages, `conversion` where typing means choosing from the strip. `other` would
 *    be a rule this list does not know.
 *
 *    `held` is the word the rules had marked for Space where it was not written. Why not: `exact`, the field or the
 *    text before it lets no word be changed; `tookBack`, the user had taken the change back before; `stays`, the user
 *    has put this very word back, or typed it again after deleting the keyboard's, which `again` says as well; `sent`;
 *    `late`; or else the mark that ended it, before which nothing is changed. And `kept` names what the rules
 *    themselves leave: a word in `code`, in another `language`, a `token` spelled that way on purpose, a `name` in
 *    mid-sentence, one of the user's `own`, one that `waits` for the next word, one they have `meant` before.
 *
 *    What the hands did: `keys`, every key of the word, "⌫" for a backspace and the one that ended it last; `taps`, two
 *    numbers a key, how far right of and how far below the middle of the key it typed the tap landed, in hundredths of
 *    the way to the next key and to the next row, null where there was none; `ms`, how long after each key the strip
 *    had its words, null where the next key came first; `wait`, how long the space stood still for the answer, and
 *    `late` where it went on without it; `first`, for the first word after the keyboard started, how long after that
 *    its first key came;
 *  - `capital`, a capital written once the word stood (`i` to `I`): `typed`, `wrote`;
 *  - `undo`, a change taken back: `by` (`backspace`; `chip`, the strip's first word; `retyped`; `pick`, where the typed
 *    word was taken from the strip before Space could change it; `keyboard`, where the word went on as a name or an
 *    address), `kind` (`correction`, `capital`, `conversion`, `revision`, `snippet`, or `later` for a word the cursor
 *    came back to), `restored`, the word put back, and `removed`, the keyboard's;
 *  - `undo_kept`, a take-back that stood, and so counts: `restored`, `removed`;
 *  - `revision`, a word changed once the next one ended: `typed`, `wrote`, `next`, `before`; `src`, by what: `slip`,
 *    `mixup` (`then` for `than`), `pair`, `name` for the capital of a name of two words, or `decision` for a word the
 *    list lacks; and `nats` and `limit` where a sum decided;
 *  - `snippet`, a shortcut the user has set that was written out: `typed`, the shortcut;
 *  - `glide`, a word written by a swipe: `wrote`, `lang`;
 *  - `field`, the text before the cursor as the user left the field, its last [FIELD_TEXT] characters at most, where a
 *    word was recorded in it since: `reason` (`send`, `done`, `go`, `search`, `next` or `previous` for the field's
 *    action at Enter, `hidden` when the keyboard closed, `finish` when it left the field, `emptied` when the app
 *    emptied the field, as most do on sending) and `text`.
 *
 * And two that say what the others are to be read by, written before the first word of a day and when they change:
 *
 *  - `layout`, the keys: `keys`, each letter, mark and the space with its middle, in key widths; `space`, the boxes of
 *    the space bars, two on a split keyboard; `pitchX` and `pitchY`, from one key and one row to the next; `dp`, how
 *    wide the unit is, which is about twice as much on a phone held sideways;
 *  - `settings`, what the user has set.
 *
 * Long numbers, and long tokens of letters and digits such as passwords and booking codes, are never written down:
 * their digits read `#` and their letters `x` ([masked]). Each file starts with a header line ([header]).
 */
internal object TrialEvents {
    /** Words in front of a word, at most. */
    const val WORDS_BEFORE = 12

    /** Characters of a field's text, at most: its end, before the cursor. */
    const val FIELD_TEXT = 2000

    const val STRIP_WORDS = 5

    const val END_SPACE = "space"
    const val END_ENTER = "enter"
    const val END_SENT = "sent"
    const val END_EMOJI = "emoji"
    const val END_PICK = "pick"

    /** A change by a rule that says nothing of itself. No line is to say this. */
    private const val OTHER = "other"

    /** How a header line starts, and no event line. */
    const val HEADER_START = "{\"header\":"

    private const val FORMAT = 3

    /** A field's text this long may be the end of a longer one: the keyboard's content keeps 256 characters. */
    const val CACHED_TEXT = 200

    private val PASSWORDS = setOf(
        InputAttributes.Variation.PASSWORD,
        InputAttributes.Variation.VISIBLE_PASSWORD,
        InputAttributes.Variation.WEB_PASSWORD,
    )

    private val EMAIL_ADDRESSES = setOf(
        InputAttributes.Variation.EMAIL_ADDRESS,
        InputAttributes.Variation.WEB_EMAIL_ADDRESS,
    )

    /** What a field for a secret says it is for: nothing else tells it from others once it shows its text. */
    private val SECRET_HINT = Regex(
        "passw|passcode|passphrase|passkey|card number|security code|verification code|recovery|one[- ]time|" +
            "social security|\\b(?:pin|otp|cvv|cvc|2fa|ssn|iban)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** Four digits and more, also in groups as on a card. */
    private val LONG_NUMBER = Regex("""\d(?:[ -]?\d){3,}""")

    /** From this length on, letters and digits together are most likely a code. */
    private const val CODE_LENGTH = 8

    /** How far from the middle of its key a tap can be, in hundredths; one farther off was on another page of keys. */
    private const val FARTHEST_TAP = 120

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")

    /** Where an event happened: when ([time], in milliseconds since the epoch), in which app and kind of field. */
    class Here(val time: Long, val pkg: String?, val inputType: Int)

    /**
     * Whether nothing typed in a field of [inputType] and [imeOptions], in the app [pkg] and with [hint] in it, may be
     * recorded:
     *  - every kind of password field: a text, visible, web or number password, and one that only its hint gives away;
     *  - a field that asks for no learning ([ImeOptions.flagNoPersonalizedLearning]), as private browsing does,
     *    whatever the incognito setting makes of it;
     *  - an e-mail address, which is half of a login and in which nothing is corrected;
     *  - a field that holds no words: numbers, phone numbers and dates, where a PIN is often asked for without being
     *    marked as a password;
     *  - and every field in which the keyboard changes no word whatever is typed ([mayChangeUnasked]): a terminal or a
     *    code editor, which ask for passwords and keys unmarked, a user name, a person's name, a house's address, the
     *    recipients of a mail, a field of a web page that switched autocorrect off. Nothing is to be learned there
     *    about the corrections, and what is typed there is often a secret or somebody else's name;
     *  - so too a field whose app asks for no suggestions, unless the user overrules that ([ignoresAppBlock]).
     *
     * An address bar is recorded, as what is typed there is a search from the first space on.
     */
    fun excludes(
        inputType: Int,
        imeOptions: Int,
        pkg: String?,
        hint: CharSequence?,
        ignoresAppBlock: Boolean = false,
    ): Boolean {
        val attributes = InputAttributes.wrap(inputType)
        return attributes.type != InputAttributes.Type.TEXT || attributes.variation in PASSWORDS ||
            attributes.variation in EMAIL_ADDRESSES || ImeOptions.wrap(imeOptions).flagNoPersonalizedLearning ||
            !mayChangeUnasked(attributes, pkg, hint, textBefore = " ") ||
            attributes.flagTextNoSuggestions && !mayIgnoreNoSuggestionsFlag(ignoresAppBlock, attributes.variation) ||
            hint != null && SECRET_HINT.containsMatchIn(hint)
    }

    /** [text] with every long number and every code in it made unreadable, letter by letter, so that lengths stay. */
    fun masked(text: String): String {
        if (text.none { it.isDigit() }) return text
        val out = StringBuilder(text)
        for (number in LONG_NUMBER.findAll(text)) {
            for (i in number.range) if (text[i].isDigit()) out[i] = '#'
        }
        var start = 0
        while (start < text.length) {
            var end = start
            while (end < text.length && !text[end].isWhitespace()) end++
            val token = text.substring(start, end)
            if (token.length >= CODE_LENGTH && token.any { it.isDigit() } && token.any { it.isLetter() }) {
                for (i in start until end) if (text[i].isDigit()) out[i] = '#' else if (text[i].isLetter()) out[i] = 'x'
            }
            start = end + 1
        }
        return out.toString()
    }

    /**
     * The last [max] words of [text], the field in front of a word: split at spaces, with each line break kept as a
     * word of its own ("\n"), since a sentence starts after one.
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

    /** A word that ended, as the keyboard's thread hands it over: nothing of it is changed any more. */
    class WordEnd(
        val lang: String,
        val typed: String,
        val wrote: String,
        val end: String,
        /** The text in front of the word. */
        val before: String,
        /** One of the user's own words was written for it. */
        val isOwn: Boolean = false,
        /** It was chosen in a language that types through its strip. */
        val isConversion: Boolean = false,
        /** The user deleted what the keyboard had made of it and typed it again. */
        val isTypedAgain: Boolean = false,
        /** The user put it back at this very place, or typed it again there, so it stays. */
        val stays: Boolean = false,
        /** The user has taken the change it was marked for back before. */
        val isUndone: Boolean = false,
        val reasons: TrialReasons.Reasons? = null,
        val keys: TrialKeys.Word? = null,
        val layout: KeyProximityInfo.Layout? = null,
        val strip: List<SuggestionCandidate> = emptyList(),
        val slot: Int = -1,
        /** How long after the keyboard started its first key came, for the first word since. */
        val firstMs: Long? = null,
    )

    fun word(here: Here, zone: ZoneId, word: WordEnd): String = line(here, "word", zone) {
        val isReadable = masked(word.typed) == word.typed && masked(word.wrote) == word.wrote
        put("lang", word.lang)
        put("typed", masked(word.typed))
        put("wrote", masked(word.wrote))
        put("end", word.end)
        putWords("before", wordsBefore(masked(word.before)))
        if (word.end != END_PICK && word.wrote != word.typed) put("src", sourceOf(word))
        if (isReadable) {
            word.reasons?.let { putReasons(it, word) }
            val shown = stripWords(word.strip)
            putWords("strip", shown.map(::masked))
            // A suggestion can lose its place to a better one. Count only offers that reached the strip.
            word.reasons?.decided?.tapOnly?.let { offer ->
                shown.firstOrNull { isSame(it, offer) }?.let { put("tapOnly", masked(it)) }
            }
        }
        // The hint has let the field be recorded, so it is not asked again.
        val attributes = InputAttributes.wrap(here.inputType)
        if (!mayChangeUnasked(attributes, here.pkg, hint = null, word.before)) put("exact", true)
        if (word.isUndone || word.reasons?.isTakenBackBefore == true) put("tookBack", true)
        if (word.stays) put("stays", true)
        if (word.isTypedAgain) put("again", true)
        if (word.slot >= 0) put("slot", word.slot)
        word.keys?.let { keys ->
            if (isReadable) putKeys(word.typed, keys, word.layout)
            put("wait", keys.waited)
            if (keys.isLate) put("late", true)
        }
        word.firstMs?.let { put("first", it) }
    }

    /** What changed the word unasked. */
    private fun sourceOf(word: WordEnd): String {
        fun isWritten(other: String?) = other != null && isSame(other, word.wrote)
        val slip = word.reasons?.slip
        return when {
            word.isConversion -> "conversion"
            isSame(word.wrote, word.typed) -> "case"
            word.isOwn -> "own"
            isWritten(word.reasons?.table) -> "table"
            slip != null && slip.isTaken && isWritten(slip.word) ->
                if (slip.isPair) TrialReasons.PAIR else TrialReasons.SLIP
            else -> word.reasons?.ruleOf(word.wrote)
                ?: if (lettersOf(word.wrote) == lettersOf(word.typed)) TrialReasons.APOSTROPHE else OTHER
        }
    }

    /** Whether [a] and [b] are one word, whatever their capitals and the shape of their apostrophe. */
    private fun isSame(a: String, b: String) = a.replace('’', '\'').equals(b.replace('’', '\''), ignoreCase = true)

    private fun lettersOf(word: String) = word.filter { it.isLetterOrDigit() }.lowercase()

    private fun JsonObjectBuilder.putReasons(reasons: TrialReasons.Reasons, word: WordEnd) {
        reasons.table?.let { put("table", it) }
        reasons.decided?.let { decided ->
            if (decided.lead != null) {
                put("lead", decided.lead)
                put("path", decided.path?.name)
                put("conf", rounded(decided.confidence))
            }
            put("bar", rounded(decided.bar))
            if (decided.isBarred) put("barred", true)
            put("context", decided.hasContext)
            put("asTyped", rounded(decided.asTyped))
            putJsonArray("readings") {
                for (reading in decided.readings) {
                    addJsonArray {
                        add(reading.word)
                        add(rounded(reading.odds))
                    }
                }
            }
        }
        reasons.slip?.let { slip ->
            putJsonObject("slip") {
                put("to", slip.word)
                if (!slip.isPair) {
                    put("nats", rounded(slip.nats))
                    put("limit", rounded(slip.limit))
                }
                put("on", slip.isTaken)
            }
        }
        // A word marked in small letters may have been written in capitals ([LatinLanguageProvider.suggest]).
        reasons.marked?.takeIf { it != word.wrote && it.uppercase() != word.wrote.replace('’', '\'') }
            ?.let { put("held", it) }
        if (reasons.kept.isNotEmpty()) putWords("kept", reasons.kept.toList())
    }

    /**
     * The keys that made [typed] ([TrialKeys.startOf]) with the one that ended it, where each tap landed on its key and
     * how long the strip took to follow it. None where they do not make the word: it was begun elsewhere.
     */
    private fun JsonObjectBuilder.putKeys(typed: String, word: TrialKeys.Word, layout: KeyProximityInfo.Layout?) {
        val ofWord = if (word.hasEnd) word.keys.dropLast(1) else word.keys
        val from = TrialKeys.startOf(typed, ofWord)
        if (from < 0) return
        val keys = word.keys.substring(from)
        if (masked(keys) != keys) return
        put("keys", keys)
        if (layout != null) {
            putJsonArray("taps") {
                for (i in from until word.keys.length) {
                    val offset = offsetOf(word.keys[i], word.xs[i], word.ys[i], layout)
                    add(offset?.first)
                    add(offset?.second)
                }
            }
        }
        putJsonArray("ms") {
            for (i in from until word.keys.length) if (word.strip[i] >= 0) add(word.strip[i]) else add(JsonNull)
        }
    }

    /**
     * How far right of and how far below the middle of [char]'s key a tap at ([x], [y]) landed, in hundredths of the
     * way to the next key and to the next row. Null without a tap or a key.
     */
    fun offsetOf(char: Char, x: Float, y: Float, layout: KeyProximityInfo.Layout): Pair<Int, Int>? {
        val key = layout.indexOf(if (char == '\n') return null else char)
        if (key < 0 || x.isNaN() || y.isNaN()) return null
        val across = Math.round(100 * (x - layout.centreX(key)) / layout.pitchX)
        val down = Math.round(100 * (y - layout.centreY(key)) / layout.pitchY)
        val isFar = abs(down) > FARTHEST_TAP || abs(across) > FARTHEST_TAP && char != ' '
        return if (isFar) null else across to down
    }

    fun capital(here: Here, zone: ZoneId, typed: String, wrote: String): String = line(here, "capital", zone) {
        put("typed", typed)
        put("wrote", wrote)
    }

    fun undo(here: Here, zone: ZoneId, by: String, kind: String, restored: String, removed: String): String =
        line(here, "undo", zone) {
            put("by", by)
            put("kind", kind)
            put("restored", masked(restored))
            put("removed", masked(removed))
        }

    fun undoKept(here: Here, zone: ZoneId, restored: String, removed: String): String = line(here, "undo_kept", zone) {
        put("restored", masked(restored))
        put("removed", masked(removed))
    }

    /** The shortcut [typed] was written out. What it stands for is not told: the user knows it. */
    fun snippet(here: Here, zone: ZoneId, typed: String): String =
        line(here, "snippet", zone) { put("typed", masked(typed)) }

    /** [typed], after [before], was changed to [wrote] once [next] had ended, for [reason]. */
    fun revision(
        here: Here,
        zone: ZoneId,
        typed: String,
        wrote: String,
        next: String,
        before: String,
        reason: TrialReasons.Revised?,
    ): String = line(here, "revision", zone) {
        put("typed", typed)
        put("wrote", wrote)
        put("next", masked(next))
        putWords("before", wordsBefore(masked(before)))
        put("src", reason?.by ?: OTHER)
        if (reason != null && reason.nats.isFinite()) {
            put("nats", rounded(reason.nats))
            put("limit", rounded(reason.limit))
        }
    }

    fun glide(here: Here, zone: ZoneId, lang: String, wrote: String): String = line(here, "glide", zone) {
        put("lang", lang)
        put("wrote", wrote)
    }

    fun field(here: Here, zone: ZoneId, reason: String, text: String): String = line(here, "field", zone) {
        put("reason", reason)
        // The end of the text, without half a character at its start.
        val end = masked(text).takeLast(FIELD_TEXT)
        put("text", if (end.isNotEmpty() && end[0].isLowSurrogate()) end.substring(1) else end)
    }

    /** What a `layout` line says of the keys. */
    fun layout(layout: KeyProximityInfo.Layout): JsonObject = buildJsonObject {
        putJsonArray("keys") {
            for (i in 0 until layout.size) {
                addJsonArray {
                    add(String(Character.toChars(layout.codeAt(i))))
                    add(rounded(layout.centreX(i).toDouble()))
                    add(rounded(layout.centreY(i).toDouble()))
                }
            }
        }
        putJsonArray("space") {
            for (bar in layout.spaceBarBoxes) addJsonArray { for (side in bar) add(rounded(side.toDouble())) }
        }
        put("pitchX", rounded(layout.pitchX.toDouble()))
        put("pitchY", rounded(layout.pitchY.toDouble()))
        put("dp", rounded(layout.unitDp.toDouble()))
    }

    fun layoutLine(time: Long, zone: ZoneId, layout: JsonObject): String =
        lineOf(time, "layout", zone) { for ((name, value) in layout) put(name, value) }

    fun settingsLine(time: Long, zone: ZoneId, settings: Map<String, String>): String =
        lineOf(time, "settings", zone) { for ((name, value) in settings) put(name, value) }

    private inline fun line(here: Here, event: String, zone: ZoneId, fields: JsonObjectBuilder.() -> Unit): String {
        val attributes = InputAttributes.wrap(here.inputType)
        return lineOf(here.time, event, zone) {
            put("app", here.pkg)
            put("class", attributes.type.name)
            put("variation", attributes.variation.name)
            fields()
        }
    }

    private inline fun lineOf(
        time: Long,
        event: String,
        zone: ZoneId,
        fields: JsonObjectBuilder.() -> Unit,
    ): String = buildJsonObject {
        put("t", TIME.format(Instant.ofEpochMilli(time).atZone(zone)))
        put("e", event)
        fields()
    }.toString()

    private fun JsonObjectBuilder.putWords(key: String, words: List<String>) {
        putJsonArray(key) { for (word in words) add(word) }
    }

    private fun rounded(value: Double): Double? = if (value.isFinite()) Math.round(value * 100.0) / 100.0 else null
}

/**
 * What the typing log keeps of the field being typed in (keyboards project, phase 11): whether anything there forbids
 * recording it, and whether a word was recorded that its text would say the end of. Used on the main thread, but for
 * [close].
 */
internal class TrialField {
    @Volatile
    private var isClosed = false

    private var hasNewWords = false

    /**
     * The keyboard left the field. Not when the field restarts: an app may do that with text in it that was typed while
     * incognito was on, and a web page does it when "Show password" makes a field like any other of its password field.
     */
    fun finished() {
        isClosed = false
        hasNewWords = false
    }

    /** Nothing more of this field is recorded, its text included, until the keyboard leaves it: incognito was on. */
    fun close() {
        isClosed = true
    }

    /** Whether an event may be recorded now: the field is not one that [isExcluded], and has not been at any time. */
    fun allows(isExcluded: Boolean): Boolean {
        if (isExcluded) isClosed = true
        return !isClosed
    }

    fun wordRecorded() {
        hasNewWords = true
    }

    /**
     * Whether the field's text is to be recorded as it is left: once for the words typed since the last time, as one
     * field is often left several ways at once, sent, then emptied or started again.
     */
    fun takesText(): Boolean = hasNewWords.also { hasNewWords = false }
}
