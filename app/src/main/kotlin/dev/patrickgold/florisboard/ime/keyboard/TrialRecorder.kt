/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.keyboard

import android.content.Context
import android.os.Process
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.editor.wordTailLength
import dev.patrickgold.florisboard.ime.nlp.AutoCorrection
import dev.patrickgold.florisboard.ime.nlp.EmojiSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.RevisionTracker
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.TrialEvents
import dev.patrickgold.florisboard.ime.nlp.TrialField
import dev.patrickgold.florisboard.ime.nlp.TrialLog
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.latin.KeyProximityInfo
import dev.patrickgold.florisboard.ime.nlp.latin.TrialKeys
import dev.patrickgold.florisboard.ime.nlp.latin.TrialReasons
import dev.patrickgold.florisboard.ime.nlp.turnedDown
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager

/**
 * Tells the phone trial's typing log ([TrialLog]) what the keyboard does (keyboards project, phase 11): the words that
 * end, what is taken back of them, and the fields they stand in.
 *
 * Called on the main thread, where [KeyboardManager] decides these things, and always behind `BuildConfig.TRIAL_LOG`.
 * Each call only gathers what will have changed by the time the log's own thread gets to it.
 */
internal class TrialRecorder(private val context: Context) {
    private val prefs by FlorisPreferenceStore
    private val editorInstance by context.editorInstance()
    private val keyboardManager by context.keyboardManager()
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val field = TrialField()

    /** No word has ended since the keyboard's process started. */
    private var isFirstWord = true

    /** What was recorded as taken back and has not stood yet: an undo may also be one in a field of the keyboard's. */
    private val takenBack = ArrayDeque<TakenBack>()

    /**
     * Taken back at [here]. [with] is the change taken back before it, which decides for both: the last word of a name
     * for its first.
     */
    private class TakenBack(val change: AutoCorrection, val with: AutoCorrection?, val here: TrialEvents.Here)

    /**
     * Where an event may be recorded now, or null where the field or the user forbids it ([TrialEvents.excludes]).
     * [before] is the place of an earlier event of the same field, for one that may only come once the keyboard is
     * closed.
     */
    private fun here(before: TrialEvents.Here? = null): TrialEvents.Here? {
        val info = editorInstance.activeInfo
        // The keyboard is closed, and says nothing of the field any more. That must not count as a field of no text.
        if (info === FlorisEditorInfo.Unspecified) {
            if (before == null || !field.allows(keyboardManager.activeState.isIncognitoMode)) return null
            if (!TrialLog.isOn(context)) return null
            return TrialEvents.Here(System.currentTimeMillis(), before.pkg, before.inputType)
        }
        val isExcluded = keyboardManager.activeState.isIncognitoMode || TrialEvents.excludes(
            info.inputAttributes.raw,
            info.imeOptions.raw,
            info.packageName,
            info.hintText,
            prefs.suggestion.ignoreAppSuggestionBlock.get(),
        )
        if (!field.allows(isExcluded) || !TrialLog.isOn(context)) return null
        return TrialEvents.Here(System.currentTimeMillis(), info.packageName, info.inputAttributes.raw)
    }

    private fun language() = subtypeManager.activeSubtype.primaryLocale.languageTag()

    /**
     * The word composing in [content] ended with [endingChar], or with none at a space ([atSpace]) or an emoji, and
     * [candidate] is written for it. It [stays] where the user has put it back before, or [isTypedAgain].
     */
    fun wordEnded(
        content: EditorContent,
        candidate: SuggestionCandidate?,
        endingChar: Char?,
        atSpace: Boolean,
        stays: Boolean,
        isTypedAgain: Boolean,
    ) {
        val end = when {
            endingChar == '\n' -> TrialEvents.END_ENTER
            endingChar != null -> endingChar.toString()
            atSpace -> TrialEvents.END_SPACE
            else -> TrialEvents.END_EMOJI
        }
        val goesOn = endingChar != null && endingChar in RevisionTracker.WORD_GOES_ON
        val keys = TrialKeys.take(if (end == TrialEvents.END_EMOJI) null else endingChar ?: ' ', goesOn)
        word(content, content.composingText, candidate, end, keys, stays = stays, isTypedAgain = isTypedAgain)
    }

    /** The word composing in [content] was ended by an Enter that corrects nothing. */
    fun wordSent(content: EditorContent) =
        word(content, content.composingText, candidate = null, TrialEvents.END_SENT, TrialKeys.take())

    /**
     * [candidate] was tapped in the strip, and is about to go over the word at the cursor, all of it with
     * [isWholeWord]. Nothing is recorded of a clip, which may hold a password, nor of a sum.
     */
    fun picked(candidate: SuggestionCandidate, isWholeWord: Boolean) {
        if (candidate !is WordSuggestionCandidate && candidate !is EmojiSuggestionCandidate) return
        val content = editorInstance.activeContent
        val untilCursor = editorInstance.textCompletionWouldReplace()
        val tail = if (isWholeWord && untilCursor.isNotEmpty()) wordTailLength(content.textAfterSelection) else 0
        val slot = nlpManager.activeCandidates.indexOf(candidate)
        val marked = nlpManager.activeCandidates.firstOrNull { it.isEligibleForAutoCommit }
        if (marked?.sourceProvider?.forcesSuggestionOn != true) {
            turnedDown(candidate.text.toString(), untilCursor, marked?.text?.toString())?.let {
                takenBack(it, by = "pick")
                takeBackStood(it)
            }
        }
        val keys = TrialKeys.take()
        word(content, untilCursor, candidate, TrialEvents.END_PICK, keys, content.textAfterSelection.take(tail), slot)
    }

    private fun word(
        content: EditorContent,
        untilCursor: String,
        candidate: SuggestionCandidate?,
        end: String,
        keys: TrialKeys.Word?,
        behindCursor: String = "",
        slot: Int = -1,
        stays: Boolean = false,
        isTypedAgain: Boolean = false,
    ) {
        val typed = untilCursor + behindCursor
        val firstMs = keys?.takeIf { isFirstWord }?.let { it.firstAt - Process.getStartUptimeMillis() }
        isFirstWord = false
        if (typed.isEmpty() && candidate == null) return
        val here = here() ?: return
        field.wordRecorded()
        val before = content.textBeforeSelection.removeSuffix(untilCursor)
        val reasons = TrialReasons.of(typed, before)
        val held = reasons?.marked?.takeIf { candidate == null }
        // Where nothing is marked, only a capital can be what the user has taken back: `I`, written once the word ended.
        val unwanted = (held ?: typed.replaceFirstChar { it.uppercaseChar() }).takeIf { candidate == null && it != typed }
        TrialLog.word(
            here,
            TrialEvents.WordEnd(
                lang = language(),
                typed = typed,
                wrote = candidate?.text?.toString() ?: typed,
                end = end,
                before = before,
                isOwn = candidate?.isLearned == true,
                isConversion = candidate?.sourceProvider?.forcesSuggestionOn == true,
                isTypedAgain = isTypedAgain,
                stays = stays,
                isUndone = unwanted != null && nlpManager.isUndoneCorrection(typed, unwanted),
                reasons = reasons,
                keys = keys,
                layout = KeyProximityInfo.snapshot(),
                strip = nlpManager.activeCandidates,
                slot = slot,
                firstMs = firstMs,
            ),
        )
    }

    fun glided(word: String) {
        TrialKeys.clear()
        val here = here() ?: return
        val lang = language()
        field.wordRecorded()
        TrialLog.event(here) { zone -> TrialEvents.glide(here, zone, lang, word) }
    }

    fun capitalWritten(typed: String, wrote: String) {
        val here = here() ?: return
        TrialLog.event(here) { zone -> TrialEvents.capital(here, zone, typed, wrote) }
    }

    /** [revised] was written for [typed], after [before], once [next] had ended. */
    fun revised(typed: String, revised: String, next: String, before: String) {
        val here = here() ?: return
        val reason = TrialReasons.ofRevision(typed, revised)
        TrialLog.event(here) { zone -> TrialEvents.revision(here, zone, typed, revised, next, before, reason) }
    }

    /** The shortcut [trigger] was written out as the text it stands for. */
    fun snippetExpanded(trigger: String) {
        TrialKeys.clear()
        val here = here() ?: return
        field.wordRecorded()
        TrialLog.event(here) { zone -> TrialEvents.snippet(here, zone, trigger) }
    }

    /** And the backspace after it put it back, [restored] with what had ended it. */
    fun snippetTakenBack(restored: String) {
        val here = here() ?: return
        TrialLog.event(here) { zone ->
            TrialEvents.undo(here, zone, by = "backspace", kind = "snippet", restored.trimEnd(), removed = "")
        }
    }

    /**
     * What [by] took back; [kind] where that is not the kind of the change itself, and [with] the change it belongs to
     * and stands or falls with.
     */
    fun takenBack(
        correction: AutoCorrection,
        by: String,
        kind: String = correction.change.name.lowercase(),
        with: AutoCorrection? = null,
    ) {
        val here = here() ?: return
        if (takenBack.size == TAKEN_BACK) takenBack.removeFirst()
        takenBack.addLast(TakenBack(correction, with, here))
        TrialLog.event(here) { zone ->
            TrialEvents.undo(here, zone, by, kind, restored = correction.replaced, removed = correction.inserted)
        }
    }

    /** [correction], taken back, was not wanted: only where that was recorded, not one of the translate bar. */
    fun takeBackStood(correction: AutoCorrection) {
        fun AutoCorrection.isThat() = replaced == correction.replaced && inserted == correction.inserted
        val stood = takenBack.filter { it.change.isThat() || it.with?.isThat() == true }
        if (stood.isEmpty()) return
        takenBack.removeAll(stood)
        // An undo that still waits as the user leaves the field stands then, after the keyboard has closed.
        val here = here(before = stood.last().here) ?: return
        // The same change may have been taken back twice, by the backspace and by typing the word again.
        for (change in stood.map { it.change }.distinctBy { it.replaced to it.inserted }) {
            TrialLog.event(here) { zone -> TrialEvents.undoKept(here, zone, change.replaced, change.inserted) }
        }
    }

    /**
     * The user leaves the field, for [reason]: its text is recorded, as the content holds it, and asked of the editor
     * only where that may be the end of a longer one. The answer keeps the main thread waiting.
     */
    fun fieldLeft(reason: String) {
        val here = here() ?: return
        if (!field.takesText()) return
        val held = editorInstance.activeContent.textBeforeSelection
        val text = if (held.length >= TrialEvents.CACHED_TEXT) {
            editorInstance.textBeforeCursorFromEditor(TrialEvents.FIELD_TEXT)?.takeIf { it.isNotEmpty() } ?: held
        } else {
            held
        }
        recordText(here, reason, text)
    }

    /**
     * The app emptied the field, most often because it sent the text, and the content still holds it: known by the
     * cursor, which went to the start of a field that reads empty.
     */
    fun fieldEmptied() {
        val here = here() ?: return
        if (!editorInstance.readsEmpty() || !field.takesText()) return
        recordText(here, "emptied", editorInstance.activeContent.textBeforeSelection)
    }

    /** The field starts again as [next]. Where that is empty, the app has emptied it, as in [fieldEmptied]. */
    fun fieldRestarting(next: FlorisEditorInfo) {
        val cursor = next.initialSelection
        if (cursor.start != 0 || cursor.end != 0 || !next.getInitialTextAfterCursor(1).isNullOrEmpty()) return
        val here = here() ?: return
        if (field.takesText()) recordText(here, "emptied", editorInstance.activeContent.textBeforeSelection)
    }

    private fun recordText(here: TrialEvents.Here, reason: String, text: String) {
        if (text.isBlank()) return
        TrialLog.event(here, isLast = true) { zone -> TrialEvents.field(here, zone, reason, text) }
    }

    fun fieldFinished() {
        fieldLeft("finish")
        field.finished()
        takenBack.clear()
    }

    fun incognitoOn() = field.close()

    private companion object {
        /** Changes taken back at a time: an address may take several. */
        const val TAKEN_BACK = 8
    }
}
