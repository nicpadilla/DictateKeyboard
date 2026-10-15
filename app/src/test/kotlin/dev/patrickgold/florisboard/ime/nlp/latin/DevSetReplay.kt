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
import dev.patrickgold.florisboard.ime.core.DisplayLanguageNamesIn
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.LearnedSnapshot
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.keyboard.ComputingEvaluator
import dev.patrickgold.florisboard.ime.keyboard.KeyData
import dev.patrickgold.florisboard.ime.keyboard.Keyboard
import dev.patrickgold.florisboard.ime.keyboard.KeyboardMode
import dev.patrickgold.florisboard.ime.keyboard.KeyboardState
import dev.patrickgold.florisboard.ime.keyboard.LayoutArrangement
import dev.patrickgold.florisboard.ime.nlp.RevisionTracker
import dev.patrickgold.florisboard.ime.nlp.UndoneCorrections
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.mayTakeAtMark
import dev.patrickgold.florisboard.ime.nlp.revisionEdit
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.keyboard.AutoTextKeyData
import dev.patrickgold.florisboard.ime.text.keyboard.TextKey
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyboard
import dev.patrickgold.florisboard.lib.io.loadJsonAsset
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Types one benchmark case into the shipping [LatinLanguageProvider] the way the emulator runner taps it, and
 * returns what the field holds after Space (keyboards project, phase 3a).
 *
 * Same principle as [EvalKeyboard]: every decision is the shipping code's, and only the scaffolding around
 * it is written here.
 *
 *  - **Real:** [LatinLanguageProvider.suggest] and [LatinLanguageProvider.standaloneCapitalization], fed the
 *    shipped word list and context tables through [LatinLanguageProvider.Host]; the letters page, sized by
 *    [TextKey.compute], placed by [TextKeyboard.layout] and captured by [KeyProximityInfo.update]; the taps,
 *    recorded by [TouchTrace]; where a run of characters ends, [WordRun].
 *  - **Modelled:** the steps of `KeyboardManager.handleSpace` around them — read the standalone capital while
 *    the word still composes, take the first candidate eligible for auto-commit
 *    (`NlpManager.getAutoCommitCandidate`), write the capital only when nothing was taken — and the same
 *    `endOfWord()` where a separator ends a word before Space. Both skip a change the user took back
 *    ([undone], phase 4b). Also the composing word itself, which the editor reads with ICU's word break
 *    iterator: `android.icu` is a stub on the JVM, so [lastWordStart] stands in for it on the shapes the cases
 *    type.
 *  - **Not modelled:** time. On a device the suggestion for the last letter is computed in the background. Since
 *    phase 4b a Space that arrives before it is ready waits for it, up to 200 ms, and asks for it itself when the
 *    letter has not reached the editor yet; only a suggestion slower than that still loses the Space race. The
 *    replay always waits.
 *
 * Captures its layout into the global [KeyProximityInfo] and types through the global [TouchTrace], so it is
 * [AutoCloseable]: closing it empties both, as they are before a keyboard has been shown.
 */
internal class DevSetReplay(
    private val keyMap: KeyMap,
    private val prefs: FlorisPreferenceModel,
    /**
     * Scales every squared key distance the decoder measures. A case whose text moves when this is 0.98 or
     * 1.02 rather than 1 rests on a decision within 2 % of a threshold, where a small error in the geometry
     * could tip it.
     */
    private val distanceScale: Double = 1.0,
) : AutoCloseable {

    /** One key of the key map: where the runner taps it and its visible box, in screen pixels. */
    class Key(val x: Float, val y: Float, val left: Float, val top: Float, val right: Float, val bottom: Float) {
        // `calibrate.py` names the first and the last pixel a key covers, so its box spans one pixel more than
        // right − left, and its centre lies half a pixel past the point the runner taps.
        val centreX get() = (left + right + 1) / 2
        val centreY get() = (top + bottom + 1) / 2

        /** The space bar's entry is where its label sits, not a box. */
        val isBox get() = bottom > top
    }

    /** The benchmark's measured key map (`benchmark/calibration/<keyboard>-keymap.json`). */
    class KeyMap(
        val pages: Map<String, Map<String, Key>>,
        /** The keyboard window's left and right edge on screen, in pixels. */
        val imeLeft: Float,
        val imeRight: Float,
        /** The screen density the emulator ran at, in dots per inch. */
        val density: Int,
    ) {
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
                val root = Json.parseToJsonElement(text).jsonObject
                fun JsonObject.num(name: String) = getValue(name).jsonPrimitive.float
                val pages = root.getValue("layouts").jsonObject.mapValues { (_, page) ->
                    page.jsonObject.mapValues { (_, entry) ->
                        val key = entry.jsonObject
                        val box = key.getValue("box").jsonObject
                        Key(key.num("x"), key.num("y"), box.num("left"), box.num("top"), box.num("right"), box.num("bottom"))
                    }
                }
                val ime = root.getValue("ime_bounds").jsonObject
                // `wm density` prints the physical density and, when one is set, the override in force after it.
                val density = Regex("\\d+").findAll(root.getValue("device").jsonObject.getValue("density").jsonPrimitive.content)
                    .last().value.toInt()
                return KeyMap(pages, ime.num("left"), ime.num("right"), density)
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
        /**
         * Corrections taken where a separator ended a word before Space, each as `typed→written`. Unverified
         * against the device: the replay writes the fix over the word, without the space a committed candidate
         * may bring along, and no case so far has made the emulator do it.
         */
        val earlier: List<String>,
        /** Whether the tap trace still described the word at Space, so the touch reader had taps to decode. */
        val hadTaps: Boolean,
        /**
         * What the corrector put forward for the word at Space, taken or not, with the rule and the confidence
         * (keyboards project, phase 3); null when the word never reached the corrector.
         */
        val decision: AutoCommitGate.Decision? = null,
        /**
         * The word before this one, revised once this one ended (keyboards project, phase 6), as `typed→revised`; null
         * when none was.
         */
        val revised: String? = null,
        /** The strip's first word at Space (keyboards project, phase 6); null when the word never reached it. */
        val stripFirst: String? = null,
    )

    val subtype: Subtype = Subtype.DEFAULT

    val host = ShippedHost(prefs)

    /**
     * The provider every case is typed into. The replay moves its [LatinLanguageProvider.tuning] between passes:
     * the confidence gate open, to see every change the corrector would make, and each tuned number in turn
     * (keyboards project, phase 3).
     */
    val provider = LatinLanguageProvider(host)

    /**
     * The changes the user took back, which Space does not make again (`NlpManager`, phase 4b). Empty: no case
     * undoes anything, so it moves no result today. It is here so that the replay goes on deciding as the
     * keyboard does once a case or a phase does.
     */
    val undone = UndoneCorrections()

    private val lang = LatinLanguageProvider.normalizeLang(subtype.primaryLocale.language)

    /**
     * The letters page as laid out: the key width the decoder measures in (before [distanceScale]), the row
     * pitch, and the furthest any key's centre sits from the box the key map measured for it.
     */
    val keyWidthPx: Float
    val rowPitchPx: Float
    val worstMisfitPx: Float

    init {
        val page = deviceKeys()
        keyWidthPx = page.keyWidthPx
        rowPitchPx = page.rowPitchPx
        worstMisfitPx = page.worstMisfitPx
        KeyProximityInfo.update(page.keys)
        TouchTrace.reset()
    }

    private class LettersPage(val keys: List<TextKey>, val keyWidthPx: Float, val rowPitchPx: Float, val worstMisfitPx: Float)

    override fun close() {
        TouchTrace.reset()
        KeyProximityInfo.reset()
    }

    /**
     * The letters page as the emulator draws it, so the decoder measures the device's own key width and key
     * centres rather than the key map's whole-pixel boxes.
     *
     * The shipped rows are merged as `LayoutManager.mergeLayouts` merges them, each key is sized by the real
     * [TextKey.compute] and placed by the real [TextKeyboard.layout], on a keyboard as wide as the key map's and
     * with FlorisBoard's key margins for a phone held upright at the key map's density. They go to
     * [KeyProximityInfo.update] as the keyboard hands them over, so it leaves out what it leaves out on the
     * device: the comma, whose layout entry is a variation selector rather than key data.
     *
     * Nothing the replay can read sets the height of a row, so the row pitch and the keyboard's place on screen
     * are fitted to the key map; then every key it measured must sit within [MAX_MISFIT_PX] of its box, which is
     * the check that this is the keyboard the runner tapped. The runner taps the key map's points, a pixel or so
     * off the device's centres, and so does the replay.
     */
    private fun deviceKeys(): LettersPage {
        val keyboard = TextKeyboard(
            shippedLetterRows().map { row -> row.map(::TextKey).toTypedArray() }.toTypedArray(),
            KeyboardMode.CHARACTERS, null, null,
        )
        val evaluator = LettersPageEvaluator(keyboard)
        for (key in keyboard.keys()) key.compute(evaluator)

        val alpha = keyMap.pages.getValue("alpha")
        fun measured(key: TextKey) = nameOf(key)?.let(alpha::get)
        // The lowest box centre of each row, since a label can stretch a box down but never up.
        val rowCentres = keyboard.rows().asSequence().withIndex().mapNotNull { (r, row) ->
            row.mapNotNull { measured(it)?.takeIf(Key::isBox)?.centreY }.minOrNull()?.let { r.toDouble() to it.toDouble() }
        }.toList()
        val meanRow = rowCentres.map { it.first }.average()
        val meanY = rowCentres.map { it.second }.average()
        val pitch = (rowCentres.sumOf { (r, y) -> (r - meanRow) * (y - meanY) } /
            rowCentres.sumOf { (r, _) -> (r - meanRow) * (r - meanRow) }).toFloat()
        val firstRowY = (meanY - pitch * meanRow).toFloat()

        val width = keyMap.imeRight - keyMap.imeLeft
        val pxPerDp = keyMap.density / 160f
        val desired = TextKey(TextKeyData.UNSPECIFIED).apply {
            touchBounds.width = width / 10f
            touchBounds.height = pitch
            visibleBounds.applyFrom(touchBounds).deflateBy(KEY_MARGIN_H_DP * pxPerDp, KEY_MARGIN_V_DP * pxPerDp)
        }
        keyboard.layout(width, keyboard.rowCount * pitch, desired, true, 0f)
        val keys = keyboard.keys().asSequence().toList()
        for (key in keys) key.visibleBounds.translateBy(keyMap.imeLeft, firstRowY - pitch / 2)

        var worstMisfit = 0f
        for (key in keys) {
            val box = measured(key) ?: continue
            val dx = key.visibleBounds.center.x - box.centreX
            val dy = if (box.isBox) key.visibleBounds.center.y - box.centreY else 0f
            check(abs(dx) <= MAX_MISFIT_PX && abs(dy) <= MAX_MISFIT_PX) {
                "the ${nameOf(key)} key lands %.1f px, %.1f px from the key map's box: not the keyboard it measured"
                    .format(dx, dy)
            }
            worstMisfit = maxOf(worstMisfit, abs(dx), abs(dy))
        }

        // KeyProximityInfo measures in the width of the first key with key data and a width.
        val unit = keys.first { (it.data as? KeyData)?.code?.let { code -> code >= 32 } == true && it.visibleBounds.width > 0f }
        val keyWidth = unit.visibleBounds.width
        if (distanceScale != 1.0) {
            val centre = unit.visibleBounds.center.x
            val scaled = keyWidth / sqrt(distanceScale).toFloat()
            unit.visibleBounds.left = centre - scaled / 2
            unit.visibleBounds.right = centre + scaled / 2
        }
        return LettersPage(keys, keyWidth, pitch, worstMisfit)
    }

    /** The letters page's rows from the shipped layouts, merged as `LayoutManager.mergeLayouts` merges them. */
    private fun shippedLetterRows(): LayoutArrangement {
        fun layout(name: String): LayoutArrangement = loadJsonAsset<LayoutArrangement>(
            ShippedHost.assetFile("ime/keyboard/org.florisboard.layouts/layouts/$name.json").readText(),
        ).getOrThrow()
        // An English subtype types on QWERTY (`Subtype.DEFAULT`), and the letters page always takes the default
        // modifier rows (`LayoutManager.computeKeyboardAsync`); the digit row is off by default.
        //
        // A letter key asks ICU for its upper-case form, and `android.icu` is a stub on the JVM. Its size and its
        // place in the decoder's layout depend on its code alone, so a plain text key with the same code, type
        // and label stands in for it.
        val main = layout("characters/qwerty").map { row ->
            row.map { if (it is AutoTextKeyData) TextKeyData(it.type, it.code, it.label, it.groupId, it.popup) else it }
        }
        val mod = layout("charactersMod/default")
        val lastRow = mod.first().flatMap { if (it is TextKeyData && it.code == 0) main.last() else listOf(it) }
        return main.dropLast(1) + listOf(lastRow) + mod.drop(1)
    }

    /** The key map's name for [key], or null for a key it has no entry for. */
    private fun nameOf(key: TextKey): String? = when (val code = key.computedData.code) {
        KeyCode.SPACE -> "space"
        KeyCode.SHIFT -> "shift"
        KeyCode.DELETE -> "delete"
        KeyCode.ENTER -> "enter"
        KeyCode.VIEW_SYMBOLS -> "symbols"
        KeyCode.IME_UI_MODE_MEDIA -> "emoji"
        else -> if (code > ' '.code) Character.toString(code) else null
    }

    /**
     * Types [typed] after [prefix], one key at a time as the runner does, then presses Space.
     *
     * Each letter is tapped at its key's point in the key map, or, given [letterTaps], at the screen point
     * recorded for it, one per letter in order (keyboards project, phase 4a): an emulator run's noisy taps,
     * typed again with the letters the device read from them.
     *
     * This and [autoCommitCandidate] are the replay's copy of what `KeyboardManager` and `NlpManager` do with a
     * word, so a change there has to be made here too, or the replay goes on measuring the old keyboard: the
     * memory of undone corrections ([undone], phase 4b), what a mark inside a word may take (phase 4a), and
     * revising a word once the next one is typed (phase 6). Space waiting for a late suggestion (phase 4b) needs
     * nothing here: the replay's suggestion is never late.
     */
    fun type(prefix: String, typed: String, letterTaps: List<Pair<Float, Float>>? = null): Result =
        Stretch(prefix).word(typed, letterTaps)

    /**
     * Words typed one after another from [prefix] on, each ended with Space (keyboards project, phase 6): what a
     * revision needs, since it changes a word once the next one is finished. [type] is one word of a stretch of its
     * own.
     */
    fun stretch(prefix: String): Stretch = Stretch(prefix)

    inner class Stretch internal constructor(prefix: String) {
        /** The field: everything written so far. */
        var text: String = prefix
            private set

        /** What `KeyboardManager` keeps to revise a word one word back (phase 6): the very same bookkeeping. */
        private val tracker = RevisionTracker()

        /** Every revision made in this stretch, as `typed→revised`. */
        val revisions = ArrayList<String>()

        /**
         * Types [typed], which holds no space, as [type] describes, then presses Space; returns what the field holds
         * then and the decisions that put it there.
         */
        fun word(typed: String, letterTaps: List<Pair<Float, Float>>? = null): Result {
            require(' ' !in typed) { "the replay types one word and then Space; `$typed` holds a space of its own" }
            require(letterTaps == null || letterTaps.size == typed.count { it.isLetter() }) {
                "one recorded tap for each letter of `$typed`"
            }
            TouchTrace.reset()
            val earlier = ArrayList<String>()
            var revised: String? = null
            var letter = 0
            for (ch in typed) {
                // Touch-down on a character key records where the finger landed (TextKeyboardLayout).
                val tap = if (ch.isLetter() && letterTaps != null) {
                    letterTaps[letter++]
                } else {
                    keyMap.keyFor(ch)?.let { it.x to it.y }
                }
                tap?.let { (x, y) -> TouchTrace.pendingTap(x, y) }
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
                            // The mark ends the word: endOfWord() takes the correction the strip had marked, and
                            // keeps the word for a revision once the next one ends (phase 6).
                            val fullyTyped = TouchTrace.wasFullyTyped(word)
                            val fix = autoCommitCandidate(text, word, endingChar = ch)
                            finished(word, fullyTyped, fix, endingChar = ch)
                            fix?.let {
                                earlier.add("$word→$it")
                                text = text.dropLast(word.length) + it
                            }
                            TouchTrace.reset()
                        }
                    }
                }
                text += ch
                // …and once the mark stands, the word before it may be revised (phase 6).
                revise()?.let { revised = it }
            }

            // handleSpace: the capital is read while the word still composes, then endOfWord() takes the marked
            // correction, and the capital is written only when it took none; once the space stands, the word before
            // may be revised (phase 6).
            val word = composingWordOf(text)
            val hadTaps = TouchTrace.pointsFor(word) != null
            val handle = text.dropLast(word.length).let { it.endsWith('@') || it.endsWith('#') }
            val capital = if (prefs.correction.autoCapitalization.get() && word.isNotEmpty() && !handle) {
                provider.standaloneCapitalization(word, subtype)
                    ?.takeUnless { undone.contains(lang, word, it, withStored = prefs.wordLearningIsOn) }
            } else {
                null
            }
            val fullyTyped = TouchTrace.wasFullyTyped(word)
            val taken = autoCommitCandidate(text, word)
            val decision = lastDecision
            val stripFirst = lastStripFirst
            finished(word, fullyTyped, taken, endingChar = null)
            TouchTrace.reset()
            val written = taken ?: capital ?: word
            text = text.dropLast(word.length) + written + " "
            revise()?.let { revised = it }
            return Result(
                text = text,
                word = word,
                taken = taken,
                capital = capital.takeIf { taken == null },
                earlier = earlier,
                hadTaps = hadTaps,
                decision = decision,
                revised = revised,
                stripFirst = stripFirst,
            )
        }

        /**
         * `KeyboardManager.noteFinishedWord`: [word] just ended at [endingChar] (null for Space), and the revision of
         * the word before it that the provider worked out with its suggestions ([revisionAnswer]) is kept for writing
         * where [RevisionTracker.wordEnded] allows it.
         */
        private fun finished(word: String, fullyTyped: Boolean, taken: String?, endingChar: Char?) {
            val learning = prefs.wordLearningIsOn
            tracker.wordEnded(
                word = word,
                written = taken ?: word,
                start = text.length - word.length,
                asTyped = taken == null && fullyTyped,
                endingChar = endingChar,
                revision = revisionAnswer,
                isUndone = { undone.contains(lang, it.typed, it.revised, withStored = learning) },
            )
        }

        /**
         * `KeyboardManager.applyPendingRevision`: writes the revision kept, if the text still reads as it was judged
         * on, and returns it as `typed→revised`.
         */
        private fun revise(): String? {
            val revision = tracker.takePending() ?: return null
            val edit = revisionEdit(text, revision) ?: return null
            text = text.dropLast(edit.deleteBefore) + edit.revised + edit.tail
            tracker.revisionWritten(edit, revision.start)
            return "${edit.typed}→${edit.revised}".also { revisions.add(it) }
        }
    }

    /** The corrector's decision during the last [autoCommitCandidate], for the word it was asked about. */
    private var lastDecision: AutoCommitGate.Decision? = null

    /**
     * The revision the provider worked out with the last [autoCommitCandidate]'s suggestions (keyboards project, phase
     * 6), as `NlpManager` keeps it with the answer Space takes: of the word before the one asked about.
     */
    private var revisionAnswer: WordRevision? = null

    /** The strip's first word during the last [autoCommitCandidate] (keyboards project, phase 6). */
    private var lastStripFirst: String? = null

    /**
     * `NlpManager.getAutoCommitCandidate` for a suggestion that had time to finish: nothing unless word
     * suggestions and autocorrect are on and a word is composing, otherwise the first candidate the provider
     * marked eligible — unless the user took that change back ([undone]), or [endingChar] is a mark the word may
     * go on after and the candidate fits only a finished one (phase 4a, [mayTakeAtMark]). The editor content is
     * the one the editor reports for this text.
     */
    private fun autoCommitCandidate(text: String, word: String, endingChar: Char? = null): String? {
        // Cleared first: a word that never reaches the provider, such as none at all after an apostrophe, must
        // not be reported with the decision about the word before it.
        lastDecision = null
        revisionAnswer = null
        lastStripFirst = null
        if (!prefs.suggestion.enabled.get() || !prefs.suggestion.autoCorrect.get() || word.isEmpty()) return null
        val composing = EditorRange(text.length - word.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        provider.lastDecision = null
        val candidates = runBlocking {
            provider.suggest(subtype, content, provider.maxCandidates, allowPossiblyOffensive = true, isPrivateSession = true)
        }
        // `NlpManager.suggest`: the word before this one, revised once this one ends, worked out with the same content.
        revisionAnswer = runBlocking { provider.revisionBefore(subtype, content) }
        lastDecision = provider.lastDecision?.takeIf { it.word == word }
        lastStripFirst = candidates.firstOrNull()?.text?.toString()
        val candidate = candidates.firstOrNull { it.isEligibleForAutoCommit } ?: return null
        if (!mayTakeAtMark(candidate, word, endingChar)) return null
        return candidate.text.toString()
            .takeUnless { undone.contains(lang, word, it, withStored = prefs.wordLearningIsOn) }
    }

    /**
     * Just enough of the keyboard's [ComputingEvaluator] for [TextKey.compute] to size the letters page: lower
     * case, an ordinary text field, English. `KeyboardManager`'s own evaluator hides the language key while one
     * keyboard language is set up, and with the default utility key shows the emoji key; so does this one, and
     * the key map shows the same.
     */
    private class LettersPageEvaluator(override val keyboard: Keyboard) : ComputingEvaluator {
        override val version = -1
        override val editorInfo: FlorisEditorInfo get() = error("not needed to size the letters page")
        override val state: KeyboardState = KeyboardState.new()
        override val subtype = Subtype.DEFAULT
        override fun context(): Context? = null
        override fun displayLanguageNamesIn() = DisplayLanguageNamesIn.NATIVE_LOCALE
        override fun evaluateEnabled(data: KeyData) = true
        override fun evaluateVisible(data: KeyData) = data.code != KeyCode.LANGUAGE_SWITCH
        override fun isSlot(data: KeyData) = false
        override fun slotData(data: KeyData): KeyData? = null
    }

    companion object {
        /** FlorisBoard's key margins for a phone held upright (`ImeWindowConstraints`), at the default spacing. */
        private const val KEY_MARGIN_H_DP = 2f
        private const val KEY_MARGIN_V_DP = 5f

        /**
         * How far a laid-out key may sit from the key map's box. Measured on the emulator the worst is 1.7 px: a
         * box whose label stretched it down by three pixels. A wrong width, margin or row would move keys much
         * further than that.
         */
        private const val MAX_MISFIT_PX = 2f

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
    /**
     * How often anything asked for the app context. The provider reads it inside `runCatching` in several
     * places, so a read that went around this host would not fail the replay: it would come back empty, and
     * the replay would quietly measure a keyboard without that data. So the reads are counted, and the replay
     * expects none. Two are known, both off its default path: the subtype list behind multilingual typing
     * (`acceptedDictLangs`) and the learned word pairs behind next-word prediction (`nextWordPredictions`).
     */
    var contextReads = 0
        private set

    override val appContext: Context
        get() {
            contextReads++
            error("no Android application on the JVM: read it through LatinLanguageProvider.Host")
        }

    override fun assetText(path: String): String = assetFile(path).readText()

    override fun bundledDictLangs(): Set<String> =
        assetFile("ime/dict").listFiles().orEmpty()
            .filter { it.name.endsWith(".json") }
            .map { it.name.removeSuffix(".json") }
            .toSet()

    override fun isDownloaded(lang: String): Boolean = false

    override fun dictText(lang: String): String = assetText("ime/dict/$lang.json")

    override fun tableText(lang: String, kind: String): String? =
        runCatching { assetText("ime/dict/${lang}_$kind.txt") }.getOrNull()

    override fun userDictionary(): DictionaryManager? = null

    override suspend fun learnedSnapshot(lang: String): LearnedSnapshot =
        LearnedSnapshot(lang, emptyArray(), emptyArray(), DoubleArray(0))

    /** Whether the field holds an address (keyboards project, phase 7): the benchmark types into a plain text field. */
    var addressField = false

    override fun isAddressField(): Boolean = addressField

    companion object {
        /**
         * The shipped asset at [path]. Walks up from the working directory like [EvalKeyboard.dictFile], so it
         * also runs from the repository root or an IDE run configuration.
         */
        fun assetFile(path: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(5) {
                val current = dir ?: return@repeat
                for (candidate in listOf(File(current, "app/src/main/assets/$path"), File(current, "src/main/assets/$path"))) {
                    if (candidate.exists()) return candidate
                }
                dir = current.parentFile
            }
            error("could not locate the asset $path — run from the repository or the app module")
        }
    }
}
