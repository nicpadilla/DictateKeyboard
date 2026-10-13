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

import android.content.Context
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.LearnedSnapshot
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Types one benchmark case into the shipping [LatinLanguageProvider] the way the emulator runner taps it, and
 * returns what the field holds after Space (keyboards project, phase 3a).
 *
 * Same principle as [EvalKeyboard]: every decision is the shipping code's, and only the scaffolding around
 * it is written here.
 *
 *  - **Real:** [LatinLanguageProvider.suggest] and [LatinLanguageProvider.standaloneCapitalization], fed the
 *    shipped word list and context tables through [LatinLanguageProvider.Host]; the key geometry, captured by
 *    [KeyProximityInfo.update] from the benchmark's measured key map; the taps, recorded by [TouchTrace]; where
 *    a run of characters ends, [WordRun].
 *  - **Modelled:** the steps of `KeyboardManager.handleSpace` around them — read the standalone capital while
 *    the word still composes, take the first candidate eligible for auto-commit
 *    (`NlpManager.getAutoCommitCandidate`), write the capital only when nothing was taken — and the same
 *    `endOfWord()` where a separator ends a word before Space. Also the composing word itself, which the editor
 *    reads with ICU's word break iterator: `android.icu` is a stub on the JVM, so [lastWordStart] stands in for
 *    it on the shapes the cases type.
 *  - **Not modelled:** time. On a device the suggestion for the last letter is computed in the background, and
 *    a Space that arrives before it is ready finds nothing to take (the Space race). The replay always waits.
 *
 * Captures its layout into the global [KeyProximityInfo] and types through the global [TouchTrace], so it is
 * [AutoCloseable]: closing it leaves both as it found them.
 */
internal class DevSetReplay(private val keyMap: KeyMap, private val prefs: FlorisPreferenceModel) : AutoCloseable {

    /** One key of the key map: where the runner taps it and its visible box, in screen pixels. */
    class Key(val x: Float, val y: Float, val left: Float, val top: Float, val right: Float, val bottom: Float)

    /** The benchmark's measured key map (`benchmark/calibration/<keyboard>-keymap.json`), one map per page. */
    class KeyMap(val pages: Map<String, Map<String, Key>>) {
        /**
         * The key the runner taps for [ch]: a letter's own key, otherwise the first page that has it. Only a
         * letter's position reaches the decoder — a digit or a mark is recorded as chosen deliberately, or ends
         * the word — so the page a mark is taken from does not matter here.
         */
        fun keyFor(ch: Char): Key? {
            if (ch.isLetter()) return pages["alpha"]?.get(ch.lowercase())
            for (page in listOf("alpha", "symbols", "symbols2")) pages[page]?.get(ch.toString())?.let { return it }
            return null
        }

        companion object {
            fun parse(text: String): KeyMap {
                val layouts = Json.parseToJsonElement(text).jsonObject.getValue("layouts").jsonObject
                fun JsonObject.num(name: String) = getValue(name).jsonPrimitive.float
                return KeyMap(
                    layouts.mapValues { (_, page) ->
                        page.jsonObject.mapValues { (_, entry) ->
                            val key = entry.jsonObject
                            val box = key.getValue("box").jsonObject
                            Key(key.num("x"), key.num("y"), box.num("left"), box.num("top"), box.num("right"), box.num("bottom"))
                        }
                    },
                )
            }
        }
    }

    /** What one case left in the field, and the decisions that put it there. */
    class Result(
        /** The whole field after Space — what the runner's snapshot reads. */
        val text: String,
        /** The composing word Space ended. */
        val word: String,
        /** The correction Space took, or null. */
        val taken: String?,
        /** The standalone capital Space wrote instead (issue #333), or null. */
        val capital: String?,
        /** Corrections taken where a separator ended a word before Space, each as `typed→written`. */
        val earlier: List<String>,
        /** Whether the tap trace still described the word at Space, so the touch reader had taps to decode. */
        val hadTaps: Boolean,
    )

    val subtype: Subtype = Subtype.DEFAULT

    val provider = LatinLanguageProvider(ShippedHost(prefs))

    init {
        KeyProximityInfo.update(layoutKeys())
        TouchTrace.reset()
    }

    override fun close() {
        TouchTrace.reset()
        KeyProximityInfo.reset()
    }

    /**
     * The keys the keyboard hands [KeyProximityInfo.update] for its letters page, in its order, at the key
     * map's boxes: the letters, then the space bar and the full stop of the bottom row. Not the comma: its
     * layout entry is a variation selector rather than key data, and `update` passes over anything that is
     * not key data.
     *
     * The first key's width is the unit every distance is measured in, as on the device, so a box is read the
     * way `calibrate.py` measured it: it names the first and the last pixel a key covers, so the key is
     * `right - left + 1` wide — 96 px against the emulator's 95.6. Read as 95, the squared distances from x to
     * s, m to l and z to a rose past the 4.3 at which the provider counts two keys as neighbours, and the
     * replay refused `almoxt`→`almost` and `onmy`→`only`, which the emulator took. The runner taps a box's
     * index midpoint, half a pixel up and left of its centre, about as far off as the device's own taps land.
     */
    private fun layoutKeys(): List<TextKey> {
        val alpha = keyMap.pages.getValue("alpha")
        val names = alpha.keys.filter { it.length == 1 && it[0].isLetter() } + listOf("space", ".")
        return names.map { name ->
            val box = alpha.getValue(name)
            val code = if (name == "space") ' '.code else name[0].code
            TextKey(TextKeyData(type = KeyType.CHARACTER, code = code, label = name)).apply {
                visibleBounds.left = box.left
                visibleBounds.top = box.top
                visibleBounds.right = box.right + 1
                visibleBounds.bottom = box.bottom + 1
            }
        }
    }

    /** Types [typed] after [prefix], one key at a time as the runner does, then presses Space. */
    fun type(prefix: String, typed: String): Result {
        TouchTrace.reset()
        var text = prefix
        val earlier = ArrayList<String>()
        for (ch in typed) {
            // Touch-down on a character key records where the finger landed (TextKeyboardLayout).
            keyMap.keyFor(ch)?.let { TouchTrace.pendingTap(it.x, it.y) }
            when {
                ch.isLetter() -> TouchTrace.commit(ch.toString())
                // A digit continues the word and is recorded as chosen deliberately (KeyboardManager.onInputKeyUp).
                ch.isDigit() -> {
                    TouchTrace.markPendingExact()
                    TouchTrace.commit(ch.toString())
                }
                else -> {
                    val word = composingWordOf(text)
                    if (word.isNotEmpty() && provider.continuesWord(word, ch)) {
                        TouchTrace.markPendingExact()
                        TouchTrace.commit(ch.toString())
                    } else {
                        // The mark ends the word: endOfWord() takes the correction the strip had marked.
                        autoCommitCandidate(text, word)?.let { fix ->
                            earlier.add("$word→$fix")
                            text = text.dropLast(word.length) + fix
                        }
                        TouchTrace.reset()
                    }
                }
            }
            text += ch
        }

        // handleSpace: the capital is read while the word still composes, then endOfWord() takes the marked
        // correction, and the capital is written only when it took none.
        val word = composingWordOf(text)
        val hadTaps = TouchTrace.pointsFor(word) != null
        val capital = if (prefs.correction.autoCapitalization.get() && word.isNotEmpty()) {
            provider.standaloneCapitalization(word, subtype)
        } else {
            null
        }
        val taken = autoCommitCandidate(text, word)
        TouchTrace.reset()
        val written = taken ?: capital ?: word
        return Result(
            text = text.dropLast(word.length) + written + " ",
            word = word,
            taken = taken,
            capital = capital.takeIf { taken == null },
            earlier = earlier,
            hadTaps = hadTaps,
        )
    }

    /**
     * `NlpManager.getAutoCommitCandidate` for a suggestion that had time to finish: nothing unless word
     * suggestions and autocorrect are on and a word is composing, otherwise the first candidate the provider
     * marked eligible. The editor content is the one the editor reports for this text.
     */
    private fun autoCommitCandidate(text: String, word: String): String? {
        if (!prefs.suggestion.enabled.get() || !prefs.suggestion.autoCorrect.get() || word.isEmpty()) return null
        val composing = EditorRange(text.length - word.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        val candidates = runBlocking {
            provider.suggest(subtype, content, provider.maxCandidates, allowPossiblyOffensive = true, isPrivateSession = true)
        }
        return candidates.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
    }

    companion object {
        /**
         * The composing word the editor derives from the text before the cursor (`AbstractEditorInstance`):
         * the last word by Unicode's word rules, with an emoji search colon in front of it pulled in
         * (`SuggestionProvider.determineLocalComposing`), widened over an address by the provider's own
         * `determineLocalComposing` through [WordRun.runStart].
         */
        fun composingWordOf(text: String): String {
            val end = text.length
            val wordStart = lastWordStart(text)
            val base = wordStart?.let { if (it > 0 && text[it - 1] == ':') it - 1 else it }
            val start = WordRun.runStart(text, base ?: end)
            return when {
                base != null -> text.substring(minOf(start, base))
                start < end -> text.substring(start)
                else -> ""
            }
        }

        /**
         * Where ICU's last word segment starts when [text] ends in one, or null when it ends in a segment
         * that is not a word. A stand-in for the rules of UAX #29 the cases reach: letters, digits and `_`
         * stay together (WB9–WB13b); a full stop or an apostrophe between two letters joins them (WB6, WB7),
         * the colon not, as in ICU's own rules for English; a full stop, comma, semicolon or apostrophe
         * between two digits joins them (WB11, WB12); anything else ends the word.
         */
        fun lastWordStart(text: String): Int? {
            if (text.isEmpty() || !isWordChar(text.last())) return null
            var i = text.length
            while (i > 0) {
                val c = text[i - 1]
                if (isWordChar(c)) {
                    i--
                    continue
                }
                val before = text.getOrNull(i - 2) ?: break
                val after = text[i]
                val joins = (before.isLetter() && after.isLetter() && c in MID_LETTER) ||
                    (before.isDigit() && after.isDigit() && c in MID_NUM)
                if (!joins) break
                i--
            }
            return i
        }

        private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_'

        private const val MID_LETTER = ".'’"
        private const val MID_NUM = ".,;'’"
    }
}

/**
 * The provider's [LatinLanguageProvider.Host] on the JVM, set up the way the benchmark's keyboard was: the
 * shipped word lists and tables, nothing downloaded, an empty personal dictionary, and learning on with
 * nothing learned yet.
 */
internal class ShippedHost(override val prefs: FlorisPreferenceModel) : LatinLanguageProvider.Host {
    override val appContext: Context
        get() = error("no Android application on the JVM: the suggestion path must not need one")

    override fun bundledDictLangs(): Set<String> =
        EvalKeyboard.dictFile("en.json").parentFile?.listFiles().orEmpty()
            .filter { it.name.endsWith(".json") }
            .map { it.name.removeSuffix(".json") }
            .toSet()

    override fun isDownloaded(lang: String): Boolean = false

    override fun dictText(lang: String): String = EvalKeyboard.dictFile("$lang.json").readText()

    override fun tableText(lang: String, kind: String): String? =
        runCatching { EvalKeyboard.dictFile("${lang}_$kind.txt").readText() }.getOrNull()

    override fun userDictionary(): DictionaryManager? = null

    override suspend fun learnedSnapshot(lang: String): LearnedSnapshot =
        LearnedSnapshot(lang, emptyArray(), emptyArray(), DoubleArray(0))
}
