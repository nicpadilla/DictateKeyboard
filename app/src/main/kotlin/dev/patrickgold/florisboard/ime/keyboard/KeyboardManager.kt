/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.ime.keyboard

import android.content.Context
import android.icu.lang.UCharacter
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.dictate.field.FieldText
import dev.patrickgold.florisboard.dictate.snippet.SnippetTriggers
import dev.patrickgold.florisboard.dictate.symbols.CustomSymbolsStore
import dev.patrickgold.florisboard.dictate.translate.TranslateBarController
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.extensionManager
import dev.patrickgold.florisboard.ime.ImeUiMode
import dev.patrickgold.florisboard.ime.clipboard.provider.ItemType
import dev.patrickgold.florisboard.ime.core.DisplayLanguageNamesIn
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.core.SubtypePreset
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.editor.ImeOptions
import dev.patrickgold.florisboard.ime.editor.InputAttributes
import dev.patrickgold.florisboard.ime.editor.LineBreakSends
import dev.patrickgold.florisboard.ime.editor.LineSteps
import dev.patrickgold.florisboard.ime.editor.OperationUnit
import dev.patrickgold.florisboard.ime.editor.READ_BACK_SLACK
import dev.patrickgold.florisboard.ime.editor.WATCH_MS
import dev.patrickgold.florisboard.ime.editor.completionReplacementRange
import dev.patrickgold.florisboard.ime.editor.endsAsWritten
import dev.patrickgold.florisboard.ime.editor.enterOnlyBreaksLine
import dev.patrickgold.florisboard.ime.editor.isInFrontOfAnotherWord
import dev.patrickgold.florisboard.ime.editor.looksLikeCode
import dev.patrickgold.florisboard.ime.editor.mayChangeUnasked
import dev.patrickgold.florisboard.ime.editor.withCursorBehindWord
import dev.patrickgold.florisboard.ime.editor.wordTailLength
import dev.patrickgold.florisboard.ime.input.CapitalizationBehavior
import dev.patrickgold.florisboard.ime.input.InputEventDispatcher
import dev.patrickgold.florisboard.ime.input.InputKeyEventReceiver
import dev.patrickgold.florisboard.ime.input.InputShiftState
import dev.patrickgold.florisboard.ime.input.RepeatableKeyCodes
import dev.patrickgold.florisboard.ime.nlp.AutoCorrection
import dev.patrickgold.florisboard.ime.nlp.CompoundPrefix
import dev.patrickgold.florisboard.ime.nlp.BreakIteratorGroup
import dev.patrickgold.florisboard.ime.nlp.ClipboardSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.LearningTracker
import dev.patrickgold.florisboard.ime.nlp.NlpManager
import dev.patrickgold.florisboard.ime.nlp.PunctuationRule
import dev.patrickgold.florisboard.ime.nlp.RecentCorrections
import dev.patrickgold.florisboard.ime.nlp.RestoreSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.RevisionEdit
import dev.patrickgold.florisboard.ime.nlp.RevisionTracker
import dev.patrickgold.florisboard.ime.nlp.SilentChange
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordOrigin
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.beginsAddress
import dev.patrickgold.florisboard.ime.nlp.holdsNameTogether
import dev.patrickgold.florisboard.ime.nlp.mayCorrectAtEnter
import dev.patrickgold.florisboard.ime.nlp.nameBefore
import dev.patrickgold.florisboard.ime.nlp.revisionEdit
import dev.patrickgold.florisboard.ime.nlp.revisionStands
import dev.patrickgold.florisboard.ime.nlp.silentChangeOf
import dev.patrickgold.florisboard.ime.nlp.takenOutOf
import dev.patrickgold.florisboard.ime.nlp.turnedDown
import dev.patrickgold.florisboard.ime.nlp.latin.DictFold
import dev.patrickgold.florisboard.ime.nlp.latin.ManualEdit
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import dev.patrickgold.florisboard.ime.nlp.latin.WordLearningGate
import dev.patrickgold.florisboard.ime.nlp.latin.hasItsOwnCapital
import dev.patrickgold.florisboard.ime.nlp.math.MathSuggestionCandidate
import dev.patrickgold.florisboard.ime.popup.PopupMappingComponent
import dev.patrickgold.florisboard.ime.text.composing.Appender
import dev.patrickgold.florisboard.ime.text.composing.Composer
import dev.patrickgold.florisboard.ime.text.gestures.SwipeAction
import dev.patrickgold.florisboard.ime.text.key.KeyCode
import dev.patrickgold.florisboard.ime.text.key.KeyType
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.ime.text.key.UtilityKeyAction
import dev.patrickgold.florisboard.ime.text.keyboard.DevanagariBase
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyData
import dev.patrickgold.florisboard.ime.text.keyboard.TextKeyboardCache
import dev.patrickgold.florisboard.ime.window.ImeWindowMode
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.florisboard.lib.devtools.LogTopic
import dev.patrickgold.florisboard.lib.devtools.flogError
import dev.patrickgold.florisboard.lib.ext.ExtensionComponentName
import dev.patrickgold.florisboard.lib.lowercase
import dev.patrickgold.florisboard.lib.titlecase
import dev.patrickgold.florisboard.lib.uppercase
import dev.patrickgold.florisboard.lib.util.InputMethodUtils
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.florisboard.lib.android.AndroidKeyguardManager
import org.florisboard.lib.android.showLongToast
import org.florisboard.lib.android.showLongToastSync
import org.florisboard.lib.android.showShortToastSync
import org.florisboard.lib.android.systemService
import org.florisboard.lib.kotlin.collectIn
import org.florisboard.lib.kotlin.collectLatestIn

/** How much of an expanded snippet must still stand before the cursor for the backspace undo (issue #283). */
private const val TAIL_MATCH_LENGTH = 120

/**
 * The Enter actions that send the field as it stands (keyboards phase 8): its last word then stood, as the next word
 * shows of any other ([LearningTracker.sent]). Not Next or Previous, which only move to another field.
 */
private val SENDING_ACTIONS = setOf(
    ImeOptions.Action.SEND, ImeOptions.Action.DONE, ImeOptions.Action.GO, ImeOptions.Action.SEARCH,
)

/**
 * Whether a keystroke belongs to an open in-keyboard search rather than to the app's text field.
 *
 * Stated as what a search *takes*, not as the one thing it refuses. The rule used to name the single
 * type it accepted — `CHARACTER` — and hand everything else to the editor, which is how every digit
 * typed into the emoji, GIF or sticker search ended up in the message being written instead of in the
 * search box: the number row declares its keys as `"type": "numeric"` in the layout files, so they
 * were never characters (issue #317).
 *
 * Text-producing types only. A shift, a backspace or a layout switch has work of its own to do and
 * must reach the keyboard, and an empty string is a key that writes nothing at all.
 */
internal fun keyProducesSearchText(type: KeyType, text: String): Boolean =
    (type == KeyType.CHARACTER || type == KeyType.NUMERIC) && text.isNotEmpty()

/**
 * Whether suggestions are looked for in a field: where its words may be composed, or for what needs no composing. Never
 * in a password field, not even for the word that often comes next: that one shows on the strip which word was typed.
 */
internal fun mayLookForSuggestions(
    keyVariation: KeyVariation,
    isComposingEnabled: Boolean,
    isSuggestionOn: Boolean,
): Boolean = keyVariation != KeyVariation.PASSWORD && (isComposingEnabled || isSuggestionOn)

/**
 * Whether the Shift pressed for one letter at [pressedAt] still waits for it, the cursor of [content] being there: for
 * a capital, or for the small letter somebody wants where a sentence begins.
 */
internal fun isShiftUnused(state: InputShiftState, pressedAt: EditorRange, content: EditorContent): Boolean =
    isShiftUnused(state, isAtSamePlace = pressedAt.isValid && content.selection == pressedAt)

internal fun isShiftUnused(state: InputShiftState, isAtSamePlace: Boolean): Boolean =
    (state == InputShiftState.SHIFTED_MANUAL || state == InputShiftState.UNSHIFTED) && isAtSamePlace

/**
 * An undo held back until the next key shows whether the word it put back stays (keyboards phase 4b).
 *
 * A backspace right after a correction takes it back — and is also where a thumb lands by accident, on its way to
 * the space before a word it meant to finish, or held down to clear a whole word. Counted at once, one such
 * backspace taught the keyboard the typo and switched the correction off for good. So it counts only once the word
 * has stood: another delete straight after drops it; typing on, finishing the word or leaving the field confirms it.
 *
 * Where the cursor stands right behind the restored word, with nothing that ended it in between (`isWordOpen`, as in
 * the translate bar), typing on may be going on with that very word: `wor`, on its way to `world`. A letter drops the
 * undo there, and so does a word picked from the strip, which is written over it.
 */
internal class PendingUndo<T : Any> {
    private var held: T? = null
    private var isWordOpen = false

    /** Holds [undo] for the next key, and hands back the one held before it, which this one has now confirmed. */
    fun hold(undo: T, isWordOpen: Boolean = false): T? = release().also {
        held = undo
        this.isWordOpen = isWordOpen
    }

    /** The next key, [code]: a delete, or a letter of the same word, drops what is held; any other key confirms it. */
    fun onKey(code: Int): T? {
        val isDropped = code in DELETES || isWordOpen && goesOnWithWord(code)
        return release().takeUnless { isDropped }
    }

    /** Text was deleted without a key of its own, as the swipe over Backspace does. */
    fun onDelete() {
        release()
    }

    /** A word was picked from the strip: over the restored one where that is still open, and behind it elsewhere. */
    fun onPick(): T? {
        val isReplaced = isWordOpen
        return release().takeUnless { isReplaced }
    }

    /** Typed on some other way, or the field let go of: what is held has stood, and comes back confirmed. */
    fun release(): T? = held.also {
        held = null
        isWordOpen = false
    }

    /** By the rule [FieldText.wordRange] finds a word with, so that both mean the same word. */
    private fun goesOnWithWord(code: Int): Boolean =
        code > 0 && FieldText("a").insert(String(Character.toChars(code))).wordRange().first == 0

    private companion object {
        val DELETES = setOf(KeyCode.DELETE, KeyCode.DELETE_WORD, KeyCode.CLIPBOARD_CUT)
    }
}

class KeyboardManager(context: Context) : InputKeyEventReceiver {
    private val prefs by FlorisPreferenceStore
    private val appContext by context.appContext()
    private val clipboardManager by context.clipboardManager()
    private val editorInstance by context.editorInstance()
    private val extensionManager by context.extensionManager()
    private val nlpManager by context.nlpManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    val layoutManager = LayoutManager(context)
    private val keyboardCache = TextKeyboardCache()

    val resources = KeyboardManagerResources()
    val activeState = ObservableKeyboardState.new()
    var smartbarVisibleDynamicActionsCount by mutableIntStateOf(0)
    private var lastToastReference = WeakReference<Toast>(null)

    /**
     * Holds the live query of the in-keyboard emoji search (issue #110), or `null` when no search is
     * active. While non-null, the search panel sits above the Smartbar (see [TextInputLayout]) and the
     * user's own keyboard layout is used to type the query — character/space/delete keystrokes are
     * intercepted in [onInputKeyUp] and folded into this query instead of being committed to the editor.
     */
    val emojiSearchQuery = MutableStateFlow<String?>(null)

    // GIF search (KLIPY). [gifSearchQuery] is non-null while the user is TYPING a query (keyboard shown,
    // keystrokes folded into it instead of the editor; a search bar shows above the keyboard). Pressing
    // Enter submits: [gifSearchQuery] clears and [gifSearchSubmit] holds the committed query, which makes
    // the full-panel GifPanel show a large results grid. [gifSearchSubmit] null = the panel's home view.
    val gifSearchQuery = MutableStateFlow<String?>(null)
    val gifSearchSubmit = MutableStateFlow<String?>(null)

    /**
     * The Devanagari consonant sitting directly in front of the cursor, or [DevanagariBase.NONE] (#315).
     *
     * A [MutableStateFlow] drops equal values, and [DevanagariBase.of] is a single character test, so for
     * every non-Indic language this never changes and costs no extra key recomputation per keystroke.
     */
    private val pendingDevanagariBase = MutableStateFlow(DevanagariBase.NONE)

    /**
     * The live query of the sticker search (issue #317), or `null` when no search is running.
     *
     * Shaped like the emoji search rather than the GIF one, because the difference between them is
     * where the answer comes from: KLIPY has to be asked, so a query is submitted; sticker names are
     * already in memory, so the results can narrow on every keystroke and there is nothing to submit.
     */
    val stickerSearchQuery = MutableStateFlow<String?>(null)

    /**
     * The live query of the clipboard search (issue #333), or `null` when no search is running.
     *
     * Same shape as the sticker one, and for the same reason: the clips are already in memory, so the
     * list narrows on every keystroke and there is nothing to submit. The clipboard panel replaces the
     * keyboard, which is why searching it has to look like this at all — the query needs keys to type
     * it with, so the search sits above the Smartbar and hands the layout below back to the user.
     */
    val clipboardSearchQuery = MutableStateFlow<String?>(null)

    /**
     * What is typed into the translate bar (issue #424), or `null` while the bar is closed. Filled from
     * the keys like the searches above, but its result is not a list to pick from: [translateBar] keeps
     * the translation of it standing in the app's text field.
     */
    val translateQuery = MutableStateFlow<String?>(null)

    /** Where in [translateQuery] the next character lands; the bar's field has a real cursor. */
    val fieldCursor = MutableStateFlow(0)

    /**
     * Whether the translate bar's field has the keys. A tap into the app's own field takes them back
     * without closing the bar, as in Gboard; a tap on the bar's field returns them. While it is false the
     * keyboard types into the app as if the bar were not there.
     */
    val translateFocused = MutableStateFlow(true)

    /**
     * A marked stretch of the translate bar's text, or `null`. Made by swiping over Backspace, like the
     * app's own field: released, the delete swipe removes it; a key typed over it replaces it.
     */
    val fieldSelection = MutableStateFlow<IntRange?>(null)
    val translateBar by lazy {
        TranslateBarController(appContext, translateQuery, fieldCursor, translateFocused, fieldSelection)
    }

    /** Whether keystrokes currently belong to the translate bar. */
    val translateTakesKeys: Boolean
        get() = translateQuery.value != null && translateFocused.value

    /** Whether keystrokes currently belong to one of the keyboard's own fields (issue #424). */
    val fieldTakesKeys: Boolean
        get() = activeInternalField() != null

    /** The keyboard's own fields (issue #424): the ones the keys can type into instead of the app. */
    enum class InternalField { TRANSLATE, EMOJI_SEARCH, GIF_SEARCH, STICKER_SEARCH, CLIPBOARD_SEARCH }

    /** The field that has the keys right now, or `null` when they go to the app. */
    fun activeInternalField(): InternalField? = when {
        translateTakesKeys -> InternalField.TRANSLATE
        emojiSearchQuery.value != null -> InternalField.EMOJI_SEARCH
        gifSearchQuery.value != null -> InternalField.GIF_SEARCH
        stickerSearchQuery.value != null -> InternalField.STICKER_SEARCH
        clipboardSearchQuery.value != null -> InternalField.CLIPBOARD_SEARCH
        else -> null
    }

    private fun queryOf(field: InternalField): MutableStateFlow<String?> = when (field) {
        InternalField.TRANSLATE -> translateQuery
        InternalField.EMOJI_SEARCH -> emojiSearchQuery
        InternalField.GIF_SEARCH -> gifSearchQuery
        InternalField.STICKER_SEARCH -> stickerSearchQuery
        InternalField.CLIPBOARD_SEARCH -> clipboardSearchQuery
    }

    /**
     * The field's text with its cursor and marked stretch. The cursor and the stretch are shared by all
     * five fields ([fieldCursor], [fieldSelection]): only one is ever open, and opening one resets both.
     */
    fun fieldText(field: InternalField): FieldText? {
        val text = queryOf(field).value ?: return null
        val selection = fieldSelection.value?.takeIf { it.first in 0..text.length && it.last in it.first..text.length }
        return FieldText(text, fieldCursor.value.coerceIn(0, text.length), selection)
    }

    private fun activeFieldText() = activeInternalField()?.let { field -> fieldText(field)?.let { field to it } }

    fun setFieldText(field: InternalField, value: FieldText) {
        fieldSelection.value = value.selection
        queryOf(field).value = value.text
        fieldCursor.value = value.cursor
    }

    /** A tap on a field's text: the cursor goes where the finger was. */
    fun placeFieldCursor(offset: Int) {
        glideSession++
        val field = activeInternalField() ?: return
        val current = fieldText(field) ?: return
        barTyping.cursorMoved()
        setFieldText(field, FieldText(current.text, offset.coerceIn(0, current.text.length)))
        reevaluateInputShiftState()
    }

    /** A field opening with nothing typed yet: empty, the cursor at its start, the shift of a new field. */
    private fun startField(query: MutableStateFlow<String?>) {
        glideSession++
        fieldSelection.value = null
        fieldCursor.value = 0
        query.value = ""
        reevaluateInputShiftState()
    }

    /**
     * What the strip's current field candidates were computed for, [field] as it read and [word] as the word they
     * answer, since they arrive a moment after the keystroke.
     */
    private class FieldCandidatesFor(val field: FieldText, val word: String)

    @Volatile private var fieldCandidatesFor: FieldCandidatesFor? = null

    /** A glide's alternatives stand in the strip until the field changes again (issue #127, in a field). */
    @Volatile private var heldFieldText: Pair<InternalField, FieldText>? = null

    /**
     * What the keys do in the translate bar besides writing there, as this class does it for the app's field. The
     * searches have none of it: they match emoji names, file names and clip text literally, where a "correction" would
     * search for something else.
     */
    private val barTyping = BarTyping(object : BarTyping.Help {
        override fun contentOf(field: FieldText) = runBlocking { contentOfField(field) }

        override fun continuesWord(word: String, next: Char) = nlpManager.continuesWord(word, next)

        override val composer get() = this@KeyboardManager.composer

        override fun answerAtWordEnd(content: EditorContent, endingChar: Char?): BarTyping.Answer {
            val corrected = nlpManager.getAutoCommitCandidateInBar(content, endingChar)?.text?.toString()
            return BarTyping.Answer(corrected, nlpManager.otherReadingsAtWordEnd(), nlpManager.revisionAtWordEnd())
        }

        override fun capitalOf(word: String, before: String): String? =
            if (prefs.correction.autoCapitalization.get() && mayChangeUnasked(before)) {
                nlpManager.standaloneCapitalization(word, before)
            } else {
                null
            }

        override fun revisionBeforePicked(content: EditorContent) =
            nlpManager.revisionBeforePicked(content, isInBar = true)

        override fun isUndoneRevision(revision: WordRevision) = nlpManager.isUndoneRevision(revision)

        override fun notePicked(typed: String, picked: String, compound: CompoundPrefix?) =
            notePickedOver(typed, picked, compound)

        override fun hold(undo: AutoCorrection, isWordOpen: Boolean) {
            pendingUndo.hold(undo, isWordOpen)?.let(::confirmUndo)
        }

        override fun confirm(undo: AutoCorrection) {
            pendingUndo.release()?.let(::confirmUndo)
            confirmUndo(undo)
        }

        override val convertsInput get() = nlpManager.providerForcesSuggestionOn(subtypeManager.activeSubtype)
        override val writesSpaces get() = subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace
        override val punctuation get() = nlpManager.getActivePunctuationRule()
        override val tightensSpaces get() = prefs.correction.tightenPunctuationSpacing.get()
        override val deletesGlidesWhole get() = prefs.glide.immediateBackspaceDeletesWord.get()
    })

    /** Every open field closed — before a panel takes the keyboard, a new app field, or a hidden window. */
    fun closeInternalFields(finishTranslate: Boolean = true) {
        closeTranslate(finishTranslate)
        closeEmojiSearch(returnToMedia = false)
        closeGifSearch(returnToPanel = false)
        closeStickerSearch(returnToPanel = false)
        closeClipboardSearch(returnToPanel = false)
    }

    /**
     * Suggestions for the field that has the keys (issue #424), computed from its own text the way the
     * app's are from the app's, and shown in the strip in their place. The app's go on being computed
     * underneath and come back the moment no field has the keys.
     */
    private suspend fun updateFieldSuggestions(state: Pair<InternalField, FieldText>?, session: Long) {
        if (session != nlpManager.privacyChanges.value || state != activeFieldText()) return
        if (state == null) {
            fieldCandidatesFor = null
            heldFieldText = null
            if (nlpManager.isFieldMode) {
                nlpManager.showFieldCandidates(null, session = session)
                resetSuggestions(editorInstance.activeContent)
            }
            return
        }
        val field = state.second
        if (state == heldFieldText) return
        heldFieldText = null
        if (field.selection != null) {
            fieldCandidatesFor = FieldCandidatesFor(field, word = "")
            nlpManager.showFieldCandidates(emptyList(), session = session)
            return
        }
        val content = withContext(Dispatchers.Default) { contentOfField(field) }
        val candidates = if (state.first == InternalField.TRANSLATE) {
            val restored = barTyping.offersBack(content)
            val texts = restored.map { it.text.toString() }
            val words = withContext(Dispatchers.Default) { nlpManager.suggestInBar(content) }
            restored + words.filter { it.text.toString() !in texts }
        } else {
            withContext(Dispatchers.Default) { nlpManager.suggestionsFor(subtypeManager.activeSubtype, content) }
        }
        if (state != activeFieldText() || state == heldFieldText || session != nlpManager.privacyChanges.value) return
        fieldCandidatesFor = FieldCandidatesFor(field, (content.withCursorBehindWord() ?: content).composingText)
        // The copied text is offered in the translate bar (issue #433), by the app field's own rule: copy,
        // open the bar, paste is how translating something starts. Not in the searches, whose results
        // are already on screen — and the clipboard search lists the clip itself.
        val clipSpot = if (state.first == InternalField.TRANSLATE) {
            NlpManager.FieldClipSpot(isBlank = field.text.isBlank(), isAtWordBoundary = content.currentWordText.isEmpty())
        } else {
            null
        }
        nlpManager.showFieldCandidates(candidates, clipSpot, session)
    }

    /** [field] as an editor would report it, with the word at its cursor as the one being typed. */
    private suspend fun contentOfField(field: FieldText): EditorContent {
        val composing = nlpManager.determineLocalComposing(
            field.text.substring(0, field.cursor), BreakIteratorGroup(), field.cursor,
        )
        return EditorContent(
            text = field.text,
            offset = 0,
            localSelection = EditorRange(field.cursor, field.cursor),
            localComposing = composing,
            localCurrentWord = composing,
        )
    }

    /** A candidate tapped while a field has the keys: it goes into that field, never into the app. */
    private fun commitIntoField(field: InternalField, candidate: SuggestionCandidate) {
        val current = fieldText(field) ?: return
        val next = if (candidate is ClipboardSuggestionCandidate) {
            // The clip offered in the translate bar (issue #433): written at the cursor like a paste, and
            // retired the way the app's chip is once taken — before the strip is rebuilt for the new text.
            runBlocking { candidate.sourceProvider?.notifySuggestionAccepted(subtypeManager.activeSubtype, candidate) }
            current.insert(textForField(field, candidate.clipboardItem.stringRepresentation()))
        } else if (field == InternalField.TRANSLATE) {
            barTyping.pick(current, candidate.text.toString(), isWord = candidate is WordSuggestionCandidate)
        } else {
            val picked = candidate.text.toString()
            val word = fieldCandidatesFor?.takeIf { it.field == current }?.word.orEmpty()
            // Wanted after all, if it was a correction once taken back, as in the app's field ([commitCandidate]).
            if (candidate is WordSuggestionCandidate) nlpManager.forgetUndoneCorrection(word, picked)
            current.replaceAnswered(word, picked)
        }
        setFieldText(field, next)
        reevaluateInputShiftState()
    }

    /**
     * The copied text written into the field that has the keys (issue #433) — by the Paste key or action,
     * or the field's own long-press menu. Paste used to fall through to the app while a field had the
     * keys: into the text the translate bar keeps its translation in, which took the field away from the
     * bar, and with no other way in there was no getting a copied text into the bar at all.
     */
    fun pasteIntoField() {
        val field = activeInternalField() ?: return
        val text = pastableText() ?: return
        val current = fieldText(field) ?: return
        setFieldText(field, current.insert(textForField(field, text)))
        reevaluateInputShiftState()
    }

    /** Whether there is a copied text for [pasteIntoField] to write. */
    fun canPasteIntoField(): Boolean = pastableText() != null

    /** The clip as text, if it is text and may be pasted — not on a locked device, like the Paste action. */
    private fun pastableText(): String? {
        val keyguard = appContext.systemService(AndroidKeyguardManager::class)
        if (keyguard.isDeviceLocked || keyguard.isKeyguardLocked) return null
        val clip = clipboardManager.primaryClip?.takeIf { it.type == ItemType.TEXT } ?: return null
        return clip.stringRepresentation().takeIf { it.isNotBlank() }
    }

    /**
     * [text] as [field] can hold it: line breaks only in the translate bar, and only where the app's field
     * takes them ([translateKeepsLineBreaks]). Everywhere else a break becomes a space, as a one-line text
     * field does with a pasted paragraph.
     */
    private fun textForField(field: InternalField, text: String): String =
        if (field == InternalField.TRANSLATE && translateKeepsLineBreaks()) {
            text.replace("\r\n", "\n")
        } else {
            text.replace(Regex("""\s*\R\s*"""), " ")
        }

    /**
     * Whether Enter in the translate bar breaks the line in the bar's own text (issue #433) rather than
     * finishing the translation and doing the app's Enter.
     *
     * Where the app's Enter would itself only break the line — a multi-line field without an Enter action,
     * as a chat's message field usually is — the break is part of what is being written. It goes into the
     * bar and is translated with it, and every line stays open to editing until the message is sent.
     * Where Enter is an action (send, search, go), finishing and running it is the only way the bar can do
     * that, so it stays [TranslateBarController.submit]; Shift+Enter still breaks the line there, as
     * [performTranslateEnter] lets it do in the app.
     */
    private fun translateKeepsLineBreaks(): Boolean {
        val info = editorInstance.activeInfo
        if (!info.inputAttributes.flagTextMultiLine) return false
        if (info.imeOptions.flagNoEnterAction) return true
        return when (info.imeOptions.action) {
            ImeOptions.Action.DONE,
            ImeOptions.Action.GO,
            ImeOptions.Action.NEXT,
            ImeOptions.Action.PREVIOUS,
            ImeOptions.Action.SEARCH,
            ImeOptions.Action.SEND -> inputEventDispatcher.isPressed(KeyCode.SHIFT)
            else -> true
        }
    }

    private val activeEvaluatorGuard = Mutex(locked = false)
    private var activeEvaluatorVersion = AtomicInteger(0)
    val activeEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)
    val activeSmartbarEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)
    val lastCharactersEvaluator: StateFlow<ComputingEvaluator>
        field = MutableStateFlow<ComputingEvaluator>(DefaultComputingEvaluator)

    val inputEventDispatcher = InputEventDispatcher.new(
        repeatableKeyCodes = RepeatableKeyCodes.toIntArray(),
    ).also { it.keyEventReceiver = this }

    init {
        scope.launch(Dispatchers.Main.immediate) {
            resources.anyChangedVersion.collectIn(scope) {
                updateActiveEvaluators {
                    keyboardCache.clear()
                }
            }
            prefs.keyboard.numberRow.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators {
                    keyboardCache.clear(KeyboardMode.CHARACTERS)
                }
            }
            // The user's own symbol pages (issue #342) also give the letters their long-press symbols,
            // so a change to them leaves every cached keyboard stale, not only the two symbol pages.
            scope.launch {
                combine(prefs.keyboard.customSymbolsEnabled.asFlow(), CustomSymbolsStore.symbols) { _, _ -> }
                    .collectLatest {
                        updateActiveEvaluators {
                            keyboardCache.clear()
                        }
                    }
            }
            // Splitting the keyboard is the one window mode that reaches into the arrangement itself: it
            // needs a second space bar so that each half has one (issue #362), so the keyboard on screen
            // has to be rebuilt when it is toggled. The window config is a pref, so the toggle arrives
            // here like any other pref change — guarded, because that same pref also carries every resize
            // drag and one-handed nudge, which change no key at all. The two arrangements live side by
            // side in the cache, so nothing has to be thrown away here.
            prefs.keyboard.windowConfig.asFlow().collectLatestIn(scope) {
                val isSplit = isSplitLayoutActive()
                if (isSplit != lastSplitLayoutState) {
                    lastSplitLayoutState = isSplit
                    updateActiveEvaluators()
                }
            }
            prefs.keyboard.hintedNumberRowEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.hintedSymbolsEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.utilityKeyEnabled.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.keyboard.utilityKeyAction.asFlow().collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            activeState.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            subtypeManager.subtypesFlow.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            subtypeManager.activeSubtypeFlow.collectLatestIn(scope) {
                reevaluateInputShiftState()
                updateActiveEvaluators()
                editorInstance.refreshComposing()
                resetSuggestions(editorInstance.activeContent)
            }
            clipboardManager.primaryClipFlow.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            // Read the text, cursor and any swipe alternatives after the key has updated all three.
            // Only the dictionary lookup should run concurrently with the next key.
            scope.launch(Dispatchers.Main) {
                combine(
                    listOf<Flow<Any?>>(
                        translateQuery, fieldCursor, translateFocused, fieldSelection,
                        emojiSearchQuery, gifSearchQuery, stickerSearchQuery, clipboardSearchQuery,
                    ),
                ) {
                    activeFieldText()
                }.distinctUntilChanged().combine(nlpManager.privacyChanges) { state, session ->
                    state to session
                }.collectLatest { (state, session) ->
                    updateFieldSuggestions(state, session)
                }
            }
            // Wait until the key has finished recording any correction to offer for undo. The
            // suggestion provider still does the search on its worker thread.
            scope.launch(Dispatchers.Main) {
                editorInstance.typingContentFlow.collect { content ->
                    resetSuggestions(content)
                    pendingDevanagariBase.value = DevanagariBase.of(content.textBeforeSelection)
                }
            }
            pendingDevanagariBase.collectLatestIn(scope) {
                updateActiveEvaluators()
            }
            prefs.devtools.enabled.asFlow().collectLatestIn(scope) {
                reevaluateDebugFlags()
            }
            prefs.devtools.showDragAndDropHelpers.asFlow().collectLatestIn(scope) {
                reevaluateDebugFlags()
            }
        }
    }

    /**
     * The split state the on-screen keyboard was last built for, so that a window config change that is
     * only a resize or a one-handed nudge does not rebuild every key for nothing.
     */
    private var lastSplitLayoutState: Boolean = false

    /**
     * Whether the keyboard is currently split into two halves (issue #362). Read from the window
     * controller, because the split is a window mode and not a setting of its own; false while there is
     * no keyboard window to ask.
     */
    private fun isSplitLayoutActive(): Boolean {
        val config = FlorisImeService.windowControllerOrNull()?.activeWindowConfig?.value ?: return false
        return config.mode == ImeWindowMode.FIXED && config.fixedMode == ImeWindowMode.Fixed.THUMBS
    }

    fun updateActiveEvaluators(action: () -> Unit = { }) = scope.launch {
        activeEvaluatorGuard.withLock {
            action()
            val editorInfo = editorInstance.activeInfo
            val state = activeState.snapshot()
            val subtype = subtypeManager.activeSubtype
            val mode = state.keyboardMode
            // We need to reset the snapshot input shift state for non-character layouts, because the shift mechanic
            // only makes sense for the character layouts.
            if (mode != KeyboardMode.CHARACTERS) {
                state.inputShiftState = InputShiftState.UNSHIFTED
            }
            val isSplit = isSplitLayoutActive()
            val computedKeyboard = keyboardCache.getOrElseAsync(mode, subtype, isSplit) {
                layoutManager.computeKeyboardAsync(
                    keyboardMode = mode,
                    subtype = subtype,
                    isSplit = isSplit,
                ).await()
            }
            val computingEvaluator = ComputingEvaluatorImpl(
                version = activeEvaluatorVersion.getAndAdd(1),
                keyboard = computedKeyboard,
                editorInfo = editorInfo,
                state = state,
                subtype = subtype,
            )
            for (key in computedKeyboard.keys()) {
                key.compute(computingEvaluator)
                key.computeLabelsAndDrawables(computingEvaluator)
            }
            activeEvaluator.value = computingEvaluator
            activeSmartbarEvaluator.value = computingEvaluator.asSmartbarQuickActionsEvaluator()
            if (computedKeyboard.mode == KeyboardMode.CHARACTERS) {
                lastCharactersEvaluator.value = computingEvaluator
            }
        }
    }

    /**
     * Sets the shift for the place the cursor is at. When it is the app that reports its cursor ([isReport]), a Shift
     * pressed at that very place is left alone: the report is that of an earlier key, come late.
     */
    fun reevaluateInputShiftState(isReport: Boolean = false) {
        if (isReport && isShiftWaiting()) return
        if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            // Its letter is typed, or the cursor somewhere else: the next text at the same place is another one.
            shiftPressedAt = EditorRange.Unspecified
            shiftPressedIn = null
            // While the translate bar takes the keys, the sentence being typed is the bar's, not the
            // app field's — which ends in the last translation and would capitalise mid-sentence.
            // A field of the keyboard's own (issue #424) capitalises like a fresh app field: its first letter
            // and the first after a sentence end, and nothing else — the searches used to keep the shift
            // on after the first letter and type in capitals.
            val typedInField = activeInternalField()?.let(::fieldText)?.let { it.text.substring(0, it.cursor) }
            val startsSentence = typedInField?.let(TranslateBarController::startsSentence)
                ?: (editorInstance.activeCursorCapsMode != InputAttributes.CapsMode.NONE)
            val shift = prefs.correction.autoCapitalization.get()
                && subtypeManager.activeSubtype.primaryLocale.supportsCapitalization
                && startsSentence
            activeState.inputShiftState = when {
                shift -> InputShiftState.SHIFTED_AUTOMATIC
                else -> InputShiftState.UNSHIFTED
            }
        }
    }

    fun resetSuggestions(content: EditorContent) {
        val isSuggestionOn = nlpManager.isSuggestionOn()
        if (!mayLookForSuggestions(activeState.keyVariation, activeState.isComposingEnabled, isSuggestionOn)) {
            nlpManager.clearSuggestions()
            return
        }
        nlpManager.suggest(subtypeManager.activeSubtype, content)
    }

    /**
     * @return If the language switch should be shown.
     */
    fun shouldShowLanguageSwitch(): Boolean {
        return subtypeManager.subtypes.size > 1
    }

    fun executeSwipeAction(swipeAction: SwipeAction) {
        val keyData = when (swipeAction) {
            SwipeAction.CYCLE_TO_PREVIOUS_KEYBOARD_MODE -> when (activeState.keyboardMode) {
                KeyboardMode.CHARACTERS -> TextKeyData.VIEW_NUMERIC_ADVANCED
                KeyboardMode.NUMERIC_ADVANCED -> TextKeyData.VIEW_SYMBOLS2
                KeyboardMode.SYMBOLS2 -> TextKeyData.VIEW_SYMBOLS
                else -> TextKeyData.VIEW_CHARACTERS
            }
            SwipeAction.CYCLE_TO_NEXT_KEYBOARD_MODE -> when (activeState.keyboardMode) {
                KeyboardMode.CHARACTERS -> TextKeyData.VIEW_SYMBOLS
                KeyboardMode.SYMBOLS -> TextKeyData.VIEW_SYMBOLS2
                KeyboardMode.SYMBOLS2 -> TextKeyData.VIEW_NUMERIC_ADVANCED
                else -> TextKeyData.VIEW_CHARACTERS
            }
            SwipeAction.DELETE_WORD -> TextKeyData.DELETE_WORD
            SwipeAction.HIDE_KEYBOARD -> TextKeyData.IME_HIDE_UI
            SwipeAction.INSERT_SPACE -> TextKeyData.SPACE
            SwipeAction.MOVE_CURSOR_DOWN -> TextKeyData.ARROW_DOWN
            SwipeAction.MOVE_CURSOR_UP -> TextKeyData.ARROW_UP
            SwipeAction.MOVE_CURSOR_LEFT -> TextKeyData.ARROW_LEFT
            SwipeAction.MOVE_CURSOR_RIGHT -> TextKeyData.ARROW_RIGHT
            SwipeAction.MOVE_CURSOR_START_OF_LINE -> TextKeyData.MOVE_START_OF_LINE
            SwipeAction.MOVE_CURSOR_END_OF_LINE -> TextKeyData.MOVE_END_OF_LINE
            SwipeAction.MOVE_CURSOR_START_OF_PAGE -> TextKeyData.MOVE_START_OF_PAGE
            SwipeAction.MOVE_CURSOR_END_OF_PAGE -> TextKeyData.MOVE_END_OF_PAGE
            SwipeAction.SHIFT -> TextKeyData.SHIFT
            SwipeAction.REDO -> TextKeyData.REDO
            SwipeAction.UNDO -> TextKeyData.UNDO
            SwipeAction.SHOW_INPUT_METHOD_PICKER -> TextKeyData.SYSTEM_INPUT_METHOD_PICKER
            SwipeAction.SHOW_SUBTYPE_PICKER -> TextKeyData.SHOW_SUBTYPE_PICKER
            SwipeAction.SWITCH_TO_CLIPBOARD_CONTEXT -> TextKeyData.IME_UI_MODE_CLIPBOARD
            SwipeAction.SWITCH_TO_EDITING_CONTEXT -> TextKeyData.IME_UI_MODE_EDITING
            SwipeAction.SWITCH_TO_MEDIA_CONTEXT -> TextKeyData.IME_UI_MODE_MEDIA
            SwipeAction.SWITCH_TO_PREV_SUBTYPE -> TextKeyData.IME_PREV_SUBTYPE
            SwipeAction.SWITCH_TO_NEXT_SUBTYPE -> TextKeyData.IME_NEXT_SUBTYPE
            SwipeAction.SWITCH_TO_PREV_KEYBOARD -> TextKeyData.SYSTEM_PREV_INPUT_METHOD
            SwipeAction.TOGGLE_SMARTBAR_VISIBILITY -> TextKeyData.TOGGLE_SMARTBAR_VISIBILITY
            SwipeAction.TOGGLE_COMPACT_LAYOUT -> TextKeyData.TOGGLE_COMPACT_LAYOUT
            else -> null
        }
        if (keyData != null) {
            // The one place a completed swipe becomes an input event, and therefore the one place its
            // feedback belongs (issue #325). Seven call sites detect swipes; none of them used to ask for
            // a tick, so "Gesture swipe sounds/vibration" was wired to nothing on the keyboard while its
            // summary string said as much. Sitting inside this branch is what keeps the rule honest: the
            // actions that map to no key data — NO_ACTION, and the "precisely" ones handled during the
            // move, where gestureMovingSwipe already ticks per step — stay silent by construction rather
            // than by a second list that could drift. Passing keyData buys the right sound for free:
            // DELETE_WORD gets the delete effect, INSERT_SPACE the spacebar one.
            FlorisImeService.inputFeedbackController()?.gestureSwipe(keyData)
            inputEventDispatcher.sendDownUp(keyData)
        }
    }

    /**
     * Applies the correction the strip had marked, and remembers what it overwrote so the next
     * backspace can take it back (issue #295).
     *
     * Separate from [commitCandidate] because only the *silent* swap earns an undo: a tap on the strip
     * is a choice, and a backspace after one is meant for the text, not for the choice.
     *
     * [promiseSpace] is false where a mark, an emoji or a line break ends the word: it is written right behind the
     * word, as behind one typed right. Only a word taken from the strip promises a space.
     */
    private fun commitAutoCorrection(candidate: SuggestionCandidate, promiseSpace: Boolean, fullyTyped: Boolean): Boolean {
        // Read before the commit — afterwards the editor holds the corrected word and the typed one is
        // gone for good.
        val content = editorInstance.activeContent
        val replaced = editorInstance.textCompletionWouldReplace()
        val inserted = candidate.text.toString()
        // A shape-based language does not correct what was typed, it converts it into the character picked
        // from its list — and its strip is that list (keyboards phase 4b). A change of case alone ("monday" to
        // "Monday", from the word list) is a capital, as it is from [applyStandaloneCapitalization].
        val change = when {
            candidate.sourceProvider?.forcesSuggestionOn == true -> SilentChange.CONVERSION
            else -> silentChangeOf(replaced, inserted)
        }
        val correction = if (replaced.isNotEmpty() && replaced != inserted) {
            AutoCorrection(
                inserted = inserted, replaced = replaced, change = change, start = wordStartOf(content),
                compound = compoundAtCursor(content, replaced, fullyTyped),
            )
        } else {
            null
        }
        // A correction goes into the field carrying the word it replaced, which a text field offers back
        // under "Replace" (keyboards phase 4b).
        val committed = commitCandidate(
            candidate,
            byUser = false,
            correctionOf = correction?.takeIf { it.change == SilentChange.CORRECTION }?.replaced,
            promiseSpace = promiseSpace,
        )
        if (!committed) return false
        if (!promiseSpace) editorInstance.phantomSpace.setInactive()
        pendingAutoCorrection = correction
        lastWordCorrection = pendingAutoCorrection
        if (correction != null && change != SilentChange.CONVERSION) {
            recentCorrections.noted(
                correction,
                textBefore = content.textBeforeSelection.removeSuffix(replaced),
                atEndOfText = content.textAfterSelection.isEmpty(),
                others = nlpManager.otherReadingsAtWordEnd(),
            )
            // A word corrected in the middle of the text moves what was changed further on, by the space written ahead
            // of the next word as well.
            noteMovedAlong(content.selection.end)
        }
        return true
    }

    /**
     * Where in the editor the word [content] would have a completion replace begins, or -1 where the editor's
     * place in its text is not known (keyboards phase 4b) — by the same rule [EditorInstance.commitCompletion]
     * replaces it by.
     */
    private fun wordStartOf(content: EditorContent): Int {
        if (content.offset < 0) return -1
        val range = completionReplacementRange(content.composing, content.currentWord)
        return if (range.isValid) range.start else -1
    }

    /**
     * What is kept to learn from the words that end: the last word genuinely typed, for the pair it forms with the
     * next one (issue #318), and the last word that ended, with that pair, until the next word ends and shows whether
     * it was kept (keyboards phase 8). One class with the development replay, so that it learns by these
     * rules.
     */
    private val learning = LearningTracker()
    private val manualEdit = ManualEdit()

    /** What a word that stood teaches once the next one ended (keyboards phase 8): its pair. */
    private fun learnKept(kept: LearningTracker.Kept) = nlpManager.learnWordPair(kept.pairBefore, kept.word)

    /**
     * Everything that has to happen when a word ends: apply the correction the strip had marked, or —
     * when there is none — offer the word to the vocabulary, and drop the tap evidence either way.
     *
     * One function because there are four ways to end a word (space, hardware space, punctuation, a line break) and
     * they were each doing the same two steps by hand. Adding a third step in three places is how they
     * start disagreeing.
     *
     * A word that was auto-corrected is deliberately *not* offered: what is in the editor now is a
     * dictionary word, and what was typed has just been judged a mistake.
     *
     * Returns the correction that was applied, or null when the word stood as typed — the hardware-space
     * path needs to know, and asking [NlpManager] a second time after the commit would be a different
     * question.
     *
     * [endingChar] is the mark that ends the word, the first one where a key writes several, or null for a space: at an
     * apostrophe or a hyphen the word goes on, and what fits only a finished word is left for its end (keyboards phase
     * 4a). A line break counts as a mark ([endWordAtEnter]). [atSpace] tells the space from an emoji, which ends a word
     * as one does.
     */
    private fun endOfWord(endingChar: Char? = null, atSpace: Boolean = endingChar == null): SuggestionCandidate? {
        // Read while the word still composes, for the revision one word back (keyboards phase 6).
        val content = editorInstance.activeContent
        val word = content.composingText
        val wordStart = wordStartOf(content)
        val fullyTyped = TouchTrace.wasFullyTyped(word)
        // Taken back at this place, or deleted after it was changed and typed again as before, which says the same: the
        // word stays. The answer is asked for all the same, as the revision of the word before comes with it.
        val stays = staysAsTyped(content)
        val typedAgain = if (endingChar == null || endingChar !in RevisionTracker.WORD_GOES_ON) {
            recentCorrections.wordEnded(word, wordStart)
        } else {
            null
        }
        val candidate = nlpManager.getAutoCommitCandidate(endingChar).takeUnless { stays }
        noteFinishedWord(word, wordStart, fullyTyped, candidate, endingChar)
        val joining = revisions.pending?.joinsNext == true
        if (candidate == null && fullyTyped && !joining && nlpManager.mayLearnWords()) {
            manualEdit.finished(word, wordStart)?.let { nlpManager.noteStripChoice(it, word, manual = true) }
            if (atSpace && revisions.pending == null && !stays && typedAgain == null) manualEdit.spaced(word, wordStart)
        } else {
            manualEdit.reset()
        }
        noteWordEndForLearning(content, wordStart)
        val goesOn = endingChar != null && endingChar in RevisionTracker.WORD_GOES_ON
        if (candidate != null) {
            // Committing clears the composing trace. Keep its taps for the next word's check first.
            if (fullyTyped && !goesOn) TouchTrace.wordEnded(candidate.text.toString())
            val committed = commitAutoCorrection(candidate, promiseSpace = atSpace, fullyTyped = fullyTyped)
            learning.chainBroken()
            if (!committed) return null
        } else if (typedAgain != null) {
            lastWordCorrection = null
            learning.chainBroken()
            confirmUndo(typedAgain)
        } else {
            lastWordCorrection = null
            // The second fragment disappears with the space. It cannot teach a spelling or a word pair.
            if (joining) learning.letGo() else offerFinishedWordForLearning(endingChar)
        }
        // Word boundary (issue #242). Its taps are kept until the next word ends, which may still show it to be a slip.
        // At an apostrophe or a hyphen the word goes on, and the finished one is still the word before it.
        if (goesOn) TouchTrace.wordContinues(word, endingChar) else if (candidate == null) TouchTrace.wordEnded()
        return candidate
    }

    /**
     * A word ended in [content], at [start]: the word before it teaches its pair if the user kept it — it still stands
     * right before this one as typed, and is not about to be revised (keyboards phase 6) — and this word is held for
     * the next word end to judge. Read while the word still composes (keyboards phase 8).
     */
    private fun noteWordEndForLearning(content: EditorContent, start: Int) {
        val word = content.composingText
        learning.wordEnded(
            word = word,
            start = start,
            textBefore = content.textBeforeSelection.removeSuffix(word),
            revisingBefore = revisions.pending != null,
        )?.let(::learnKept)
    }

    /**
     * Keeps the word that just ended for a revision once the next one ends, and takes the revision this one allows of
     * the word before it (keyboards phase 6): Gboard's way with "a while lot", for a slip that spelled another word.
     * Whether it may be made — both words as typed, at a real end, at their own places, not taken back before — is
     * [RevisionTracker.wordEnded]'s to say. It is written once the space or mark that ends this word stands
     * ([applyPendingRevision]).
     *
     * At Enter, [breakLine] checks that the editor kept the line and its break before changing an earlier word.
     */
    private fun noteFinishedWord(
        word: String,
        start: Int,
        fullyTyped: Boolean,
        candidate: SuggestionCandidate?,
        endingChar: Char?,
    ) {
        revisions.wordEnded(
            word = word,
            written = candidate?.text?.toString() ?: word,
            start = start,
            asTyped = candidate == null && fullyTyped,
            endingChar = endingChar,
            revision = nlpManager.revisionAtWordEnd(),
            correctedFromKeys = candidate != null && fullyTyped,
            isUndone = nlpManager::isUndoneRevision,
        )
    }

    /**
     * Writes the revision the word that just ended allowed ([noteFinishedWord], keyboards phase 6), now that the space
     * or mark that ended it stands: the word before it changes in place, marked as a silent correction, and the cursor
     * and the word just finished stay as they are.
     *
     * Read from the editor first, and written only while its text still reads as the revision was judged on
     * ([revisionEdit]) and the cached content holds that text too, which the edit then keeps in step
     * ([EditorInstance.reviseTextBeforeCursor]). A field that does not then read as revised gets no revision again
     * ([RevisionTracker.fieldRefused]), and none is offered back.
     *
     * [isNextPicked]: it was a pick that ended the word, and in the middle of a text nothing was written behind it.
     */
    private fun applyPendingRevision(isNextPicked: Boolean = false, afterEnter: Boolean = false) {
        val revision = revisions.takePending() ?: return
        val before = editorInstance.textBeforeCursorFromEditor(
            revision.typed.length + revision.between.length + revision.next.length + READ_BACK_SLACK,
        ) ?: return
        val content = editorInstance.activeContent
        if (afterEnter && (!content.selection.isCursorMode || !revision.endedAtLineBreak(before, cursorOf(content)))) return
        val edit = revisionEdit(before, revision, isNextPicked) ?: return
        val textBefore = content.textBeforeSelection
        if (!textBefore.endsAsWritten(before)) return
        if (!editorInstance.reviseTextBeforeCursor(before, edit, revision.start)) {
            revisions.fieldRefused()
            return
        }
        // The editor reports this edit too, after the mark's own, when it moved the cursor.
        if (edit.revised.length != edit.typed.length) editorInstance.autoSpace.expectOneMoreUpdate()
        revisions.revisionWritten(edit, revision.start)
        recentCorrections.noted(
            revisionAsCorrection(edit, revision.start),
            textBefore = textBefore.dropLast(edit.deleteBefore),
            atEndOfText = false, // the word after it stands behind it
            textBehind = edit.tail.length,
        )
        isRevisionAtLastKey = true
        // The capital Space may have written behind it moved with it.
        shiftCorrectionsAfter(revision.start, edit.typed.length, edit.revised.length - edit.typed.length)
    }

    /** A revision in the terms of the word it changed, once there is no difference any more to a word just typed. */
    private fun revisionAsCorrection(edit: RevisionEdit, start: Int) = AutoCorrection(
        inserted = edit.revised,
        replaced = edit.typed,
        change = silentChangeOf(edit.typed, edit.revised),
        start = start,
    )

    /**
     * Moves the corrections kept for the backspace and the strip ([pendingAutoCorrection], [lastWordCorrection],
     * [recentCorrections]) by [delta] when they lie after the word at [start], [length] long, that an edit behind the
     * cursor just changed (keyboards phase 6).
     */
    private fun shiftCorrectionsAfter(start: Int, length: Int, delta: Int) {
        if (delta == 0 || start < 0) return
        fun AutoCorrection.moved() = copy(start = RevisionTracker.shifted(this.start, start + length, delta))
        pendingAutoCorrection = pendingAutoCorrection?.moved()
        lastWordCorrection = lastWordCorrection?.moved()
        recentCorrections.moved(start + length, delta)
    }

    /**
     * Hands the word that just ended to [NlpManager], along with the evidence that only exists at this
     * instant: whether every one of its characters came from a key press, and where the fingers landed.
     *
     * Both are read here rather than inside the provider because the provider runs a coroutine later, by
     * which time the separator has been committed and the trace has been reset for the next word.
     */
    private fun offerFinishedWordForLearning(endingChar: Char? = null) {
        val content = editorInstance.activeContent
        val word = content.composingText
        // The word, by [LearningTracker.stood]'s rules (issue #318). The pair it forms with the last one typed is held
        // until the next word ends with this one still standing (keyboards phase 8): a word undone, deleted or
        // revised there pairs with nothing.
        val stood = learning.stood(
            word = word,
            textBefore = content.textBeforeSelection.removeSuffix(word),
            wasTyped = TouchTrace.wasFullyTyped(word),
            mayLearn = nlpManager.mayLearnWords(),
            endingChar = endingChar,
        ) ?: return
        nlpManager.learnFinishedWord(
            word = stood.word,
            origin = stood.origin,
            tapPoints = TouchTrace.pointsFor(stood.word),
        )
    }

    /**
     * Writes [candidate] into the editor.
     *
     * @param byUser true when a finger landed on the strip, false when the corrector is applying a
     *  candidate of its own accord (see [commitAutoCorrection]).
     * @param correctionOf the word [candidate] silently corrects, to be marked with it in the field, or null.
     * @param promiseSpace false where something else than a space follows at once ([EditorInstance.commitCompletion]).
     * @return false if the editor refused the word replacement.
     */
    fun commitCandidate(
        candidate: SuggestionCandidate,
        byUser: Boolean = true,
        correctionOf: String? = null,
        promiseSpace: Boolean = true,
    ): Boolean {
        if (byUser) glideSession++
        // The typed word the strip offers back after a correction is not a word to write in a second time:
        // a tap on it takes the correction back, as a backspace right after it would (keyboards phase 4b).
        if (candidate is RestoreSuggestionCandidate) {
            restoreFromStrip(candidate)
            return true
        }
        // Writing on from the strip: an undo still waiting for the next key has stood (keyboards phase 4b).
        pendingUndo.onPick()?.let(::confirmUndo)
        activeInternalField()?.let { field ->
            commitIntoField(field, candidate)
            return true
        }
        pendingExpansion = null // this write does not come through onInputKeyUp (issue #283)
        // A tap on the strip replaces whatever the previous correction left behind, so there is nothing
        // left to take back. [commitAutoCorrection] re-arms it immediately afterwards for its own case.
        pendingAutoCorrection = null
        lastWordCorrection = null
        // Nor a revision (keyboards phase 6). A word is noted once it stands ([notePickedWord]). The silent correction
        // at a word's end comes through here too, after [noteFinishedWord] has judged that word.
        if (byUser) manualEdit.reset()
        if (byUser) isRevisionAtLastKey = false
        if (byUser && candidate !is WordSuggestionCandidate) revisions.letGo()
        noteWriting()
        val content = editorInstance.activeContent
        // A tap replaces the whole word. Space inside a word is splitting it.
        val replacesWholeWord = byUser && !content.isInFrontOfAnotherWord()
        val pickedOver = if (byUser && candidate is WordSuggestionCandidate) {
            editorInstance.textCompletionWouldReplace()
        } else ""
        if (candidate !is ClipboardSuggestionCandidate && candidate !is MathSuggestionCandidate &&
            !editorInstance.commitCompletion(
                candidate, wholeWord = replacesWholeWord, correctionOf = correctionOf, promiseSpace = promiseSpace,
            )
        ) {
            // An editor can decline the replacement. Don't mark a correction or learn a pick it never wrote.
            revisions.letGo()
            learning.chainBroken()
            TouchTrace.reset()
            return false
        }
        scope.launch {
            candidate.sourceProvider?.notifySuggestionAccepted(subtypeManager.activeSubtype, candidate)
        }
        // Tapping one of your own words counts as using it (issue #375). Restricted to words the
        // keyboard already holds — [SuggestionCandidate.isLearned] is set by the provider that found
        // them — because a tap on an ordinary dictionary word says nothing about personal vocabulary,
        // and counting those would fill the store with `the` and `and`.
        //
        // [byUser] is why this is a parameter rather than a line at the top of this function: the
        // auto-correction path commits through here too, and a silent swap is not a choice. Counting it
        // would also contradict the rule one screen up, where a word that *was* auto-corrected is
        // deliberately not offered for learning — the same event must not walk in through the other door.
        if (byUser && candidate is WordSuggestionCandidate) {
            if (candidate.isLearned) {
                nlpManager.learnPickedWord(candidate.text.toString())
            }
            // …and the *pair* it forms with the word in front of it (issue #334, his §3.3), for any word
            // taken from the strip rather than only for the user's own vocabulary: a pair is a statement
            // about this sentence, not about who owns the word.
            //
            // Use the content from before the commit. The composing word is gone now.
            val picked = candidate.text.toString()
            pickedOver.takeIf { it.isNotEmpty() }?.let { word ->
                notePickedOver(word, picked, compoundAtCursor(content, word, TouchTrace.wasFullyTyped(word)))
            }
            val textBefore = content.textBeforeSelection.removeSuffix(content.composingText)
            val previous = textBefore.trimEnd().takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
            // The pair is held until the next word ends with the picked one still standing, as a typed word's is
            // (keyboards phase 8). A picked word is a finished word, so the *next* one pairs with it. Without this the
            // chain broke at every tap: the last typed word was still the one before the pick, the anchor guard in
            // [offerFinishedWordForLearning] then failed against text that no longer ends in it, and the pair was
            // silently dropped rather than recorded wrongly. And it ends the word before it, whose taps and pair are
            // learned if that one still stands as typed.
            learning.picked(picked, wordStartOf(content), textBefore, previous, nlpManager.mayLearnWords())?.let(::learnKept)
        }
        // The composing word is being replaced wholesale, so its tap evidence no longer describes what is
        // in the editor (issue #242).
        TouchTrace.reset()
        when (candidate) {
            is ClipboardSuggestionCandidate -> typing { editorInstance.commitClipboardItem(candidate.clipboardItem) }
            // Written behind the cursor verbatim, not over the current word (issue #329). What stands
            // in front of it is the sum the user typed, and "150 * 4" must keep every character of
            // itself — commitCompletion would treat the trailing token as something to replace. The
            // completion brings its own "=" when none was typed yet (issue #440).
            is MathSuggestionCandidate -> typeText(candidate.completion)
            else -> {
                if (byUser) {
                    val isWithTail = replacesWholeWord && content.currentWordText.isNotEmpty()
                    val tail = if (isWithTail) wordTailLength(content.textAfterSelection) else 0
                    noteMovedAlong(content.selection.end + tail)
                    if (candidate is WordSuggestionCandidate) notePickedWord(candidate.text.toString())
                }
            }
        }
        return true
    }

    private fun compoundAtCursor(content: EditorContent, word: String, fullyTyped: Boolean): CompoundPrefix? =
        learning.prefixForUndo(
            word, wordStartOf(content), content.textBeforeSelection, fullyTyped && nlpManager.mayLearnWords(),
        )

    /** What a tap on [picked] in the strip says about [typed], the word it is written over. */
    private fun notePickedOver(typed: String, picked: String, compound: CompoundPrefix?) {
        // Picking the very correction that was once taken back says it was wanted after all, so it is no
        // longer kept from Space (keyboards phase 4b).
        if (compound != null) {
            nlpManager.forgetUndoneCorrection(compound.text + typed, compound.text + picked, compound.mayLearn)
        } else {
            nlpManager.forgetUndoneCorrection(typed, picked)
            if (activeInternalField() == null) nlpManager.noteStripChoice(typed, picked)
        }
        // And picking the typed word while Space would have changed it says that spelling was meant: the same
        // as taking the change back afterwards.
        val marked = nlpManager.activeCandidates.firstOrNull { it.isEligibleForAutoCommit }
        if (marked?.sourceProvider?.forcesSuggestionOn != true) {
            turnedDown(picked, typed, marked?.text?.toString())?.let { confirmUndo(it.copy(compound = compound)) }
        }
    }

    /**
     * The word [picked] from the strip now stands in front of the cursor, as finished as one a Space has ended. It may
     * be one of a name of two words: the first, whose capital comes with the next word, or the last, and then that of
     * the word before it is written now ("new" and a tap on `York`). Nothing else is revised around a picked word
     * ([RevisionTracker.wordEnded]), so without a capital of its own nothing is asked for.
     */
    private fun notePickedWord(picked: String) {
        val content = editorInstance.activeContent
        val text = content.textBeforeSelection.trimEnd(' ')
        if (!text.endsAsWritten(picked)) {
            revisions.letGo()
            return
        }
        val word = EditorRange(text.length - picked.length, text.length)
        val start = if (content.offset >= 0) content.offset + word.start else -1
        val revision = if (picked.first().isUpperCase()) {
            nlpManager.revisionBeforePicked(
                EditorContent(text, content.offset, EditorRange.cursor(text.length), word, word),
            )
        } else {
            null
        }
        revisions.wordEnded(
            word = picked,
            written = picked,
            start = start,
            asTyped = false,
            endingChar = null,
            revision = revision,
            isUndone = nlpManager::isUndoneRevision,
        )
        applyPendingRevision(isNextPicked = true)
    }

    /**
     * The word as it was typed, for the strip to offer first, or nothing: while the correction that replaced it is
     * still the last thing written (keyboards phase 4b), and again whenever the cursor comes back to a word the
     * keyboard changed in this field ([recentCorrections]). There the words it could have become instead come with it:
     * whoever goes back to a wrong word wants the right one, which need not be the typed one. A tap on one of those is
     * a pick like any other.
     *
     * Asked by [NlpManager] whenever it puts the strip together, so it needs no clearing of its own: it lapses by
     * the test the tap itself applies.
     */
    fun restoreCandidates(): List<SuggestionCandidate> {
        // A word revised one word back is offered back the same way, until the next word begins (keyboards phase 6),
        // and before the correction of the word after it, which a backspace takes back as well. The capital of a
        // name's first word is not: a capital is not worth a slot ([lastCorrectionToRestore]).
        val revised = revisionToRestore()?.edit?.takeUnless { it.isCapitalAlone }
        val typed = listOfNotNull(revised?.typed, lastCorrectionToRestore()?.replaced)
        if (typed.isNotEmpty()) return typed.distinct().map(::RestoreSuggestionCandidate)
        val found = recentCorrectionToRestore() ?: return emptyList()
        return listOf(RestoreSuggestionCandidate(found.entry.correction.replaced)) + found.others
    }

    /**
     * The correction the last word ended in, while the next word has not begun and the cursor stands right after it.
     * Only a correction: a capital is not worth a slot of the strip after every `I`, and a shape-based language's strip
     * is its list of characters.
     */
    private fun lastCorrectionToRestore(): AutoCorrection? = lastWordCorrection?.takeIf {
        it.change == SilentChange.CORRECTION && editorInstance.activeContent.currentWordText.isEmpty() &&
            boundaryAfter(it) != null
    }

    /**
     * The change of the keyboard's own whose word the cursor stands at, or which is selected. Not while that word was
     * just typed by hand: `the` written where `teh` was once corrected is what the user wants there.
     */
    private fun recentCorrectionToRestore(): RecentCorrections.Found? {
        if (recentCorrections.isEmpty) return null
        val content = editorInstance.activeContent
        if (TouchTrace.wasFullyTyped(content.currentWordText)) return null
        return recentCorrections.find(
            textBefore = content.textBeforeSelection,
            selected = content.selectedText,
            textAfter = content.textAfterSelection,
            start = cursorOf(content),
        )
    }

    /**
     * The tap on the first of [restoreCandidates]: takes back the change whose typed word it shows. Only that very
     * one: a strip that has not caught up with the text must not put back some other word.
     *
     * The last correction goes exactly as at a backspace right after it, and is counted the same way (keyboards phase
     * 4b), a revision and an earlier change as a clear statement ([takeBackRevision], [takeBackRecent]).
     */
    private fun restoreFromStrip(candidate: RestoreSuggestionCandidate) {
        val typed = candidate.text.toString()
        if (translateTakesKeys) {
            fieldText(InternalField.TRANSLATE)?.let { current ->
                setFieldText(InternalField.TRANSLATE, barTyping.takeBackFromStrip(current, typed))
            }
            reevaluateInputShiftState()
            return
        }
        val revision = revisionToRestore()?.takeIf { it.edit.typed == typed }
        val last = lastCorrectionToRestore()?.takeIf { it.replaced == typed }
        val recent = recentCorrectionToRestore()?.takeIf { it.entry.correction.replaced == typed }
        // Nothing of the kind stands there any more, and the backspace still has the last correction to take back.
        if (revision == null && last == null && recent == null) return
        pendingExpansion = null // this write does not come through onInputKeyUp (issue #283)
        pendingAutoCorrection = null
        isRevisionAtLastKey = false // the backspace after this tap takes back no other change
        when {
            revision != null -> takeBackRevision(revision, byBackspace = false)
            last != null -> takeBackWithFirstOfName(last)
            recent != null -> takeBackRecent(recent)
        }
    }

    // A swipe can finish after a key and its backspace, a tap back to the same cursor, or a
    // search closing and reopening empty. In all three cases the text alone looks unchanged.
    internal var glideSession = 0L
        private set(value) {
            field = value
            nlpManager.showGlidePreview(null)
        }

    fun commitGesture(word: String): Boolean {
        // Writing on with a glide: an undo still waiting for the next key has stood (keyboards phase 4b).
        pendingUndo.release()?.let(::confirmUndo)
        // Same as above: a glide never passes through onInputKeyUp (issues #283, #295).
        pendingExpansion = null
        pendingAutoCorrection = null
        lastWordCorrection = null
        revisions.letGo() // a glided word is no typed word to revise (keyboards phase 6)
        noteWriting()
        // A glide produces a whole word at once, so there are no per-character taps to reason about (#242).
        TouchTrace.reset()
        val text = fixCase(word)
        // A glide never passes through onInputKeyDown, so the emoji/GIF search interception there never
        // sees it — swiping a word while searching used to drop it into the app's text field instead of
        // the search box. Route it to the query the same way a typed character goes.
        if (appendToActiveSearch(text)) return true
        var committed = false
        typing { committed = editorInstance.commitGesture(text) }
        // The next swipe can finish before the editor reports the first word. A single Shift is
        // already spent, but a held Shift or Caps Lock still applies to the next word.
        if (committed && activeState.inputShiftState != InputShiftState.CAPS_LOCK &&
            !inputEventDispatcher.isPressed(KeyCode.SHIFT)
        ) {
            activeState.inputShiftState = InputShiftState.UNSHIFTED
        }
        return committed
    }

    /**
     * Appends [text] to whichever search is currently taking the keyboard's input, returning `true` when
     * one was. Words are separated by a space, so two glides in a row read as two terms.
     */
    private fun appendToActiveSearch(text: String): Boolean {
        val field = activeInternalField() ?: return false
        val current = fieldText(field) ?: return false
        val before = current.text.substring(0, current.cursor)
        setFieldText(
            field,
            when {
                field == InternalField.TRANSLATE -> barTyping.glide(current, text)
                before.isEmpty() || before.last().isWhitespace() -> current.insert(text)
                else -> current.insert(" $text")
            },
        )
        reevaluateInputShiftState()
        // The glide's alternatives belong in the strip. The field changing under them must not
        // replace them with suggestions for the word they are alternatives to.
        heldFieldText = activeFieldText()
        return true
    }

    /**
     * Changes a word to the current case.
     * eg if [KeyboardState.isUppercase] is true, abc -> ABC
     *    if [caps]     is true, abc -> Abc
     *    otherwise            , abc -> abc
     * A word with a capital of its own keeps it where only the first letter would be raised: `iPhone`, not `IPhone`.
     */
    fun fixCase(word: String): String {
        return when(activeState.inputShiftState) {
            InputShiftState.CAPS_LOCK -> {
                word.uppercase(subtypeManager.activeSubtype.primaryLocale)
            }
            InputShiftState.SHIFTED_MANUAL, InputShiftState.SHIFTED_AUTOMATIC -> {
                if (hasItsOwnCapital(word)) word else word.titlecase(subtypeManager.activeSubtype.primaryLocale)
            }
            else -> word
        }
    }

    /**
     * Handles [KeyCode] arrow and move events, behaves differently depending on text selection.
     */
    fun handleArrow(code: Int, count: Int = 1) {
        // While one of the keyboard's own fields has the keys, the cursor that moves is its own (#424).
        if (fieldTakesKeys) {
            moveFieldCursor(code, count)
            return
        }
        handleEditorArrow(code, count)
    }

    private fun handleEditorArrow(code: Int, count: Int) = editorInstance.apply {
        val isShiftPressed = activeState.isManualSelectionMode || inputEventDispatcher.isPressed(KeyCode.SHIFT)
        val content = activeContent
        val selection = content.selection
        when (code) {
            KeyCode.ARROW_LEFT -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_RIGHT -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_UP -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_UP, meta(shift = isShiftPressed), count)
            }
            KeyCode.ARROW_DOWN -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, meta(shift = isShiftPressed), count)
            }
            KeyCode.MOVE_START_OF_PAGE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_UP, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_END_OF_PAGE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_DOWN, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_START_OF_LINE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = true
                    activeState.isManualSelectionModeEnd = false
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_LEFT, meta(alt = true, shift = isShiftPressed), count)
            }
            KeyCode.MOVE_END_OF_LINE -> {
                if (!selection.isSelectionMode && activeState.isManualSelectionMode) {
                    activeState.isManualSelectionModeStart = false
                    activeState.isManualSelectionModeEnd = true
                }
                sendDownUpKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, meta(alt = true, shift = isShiftPressed), count)
            }
        }
    }

    /**
     * Handles a [KeyCode.CLIPBOARD_SELECT] event.
     */
    private fun handleClipboardSelect() {
        val activeSelection = editorInstance.activeContent.selection
        activeState.isManualSelectionMode = if (activeSelection.isSelectionMode) {
            if (activeState.isManualSelectionMode && activeState.isManualSelectionModeStart) {
                editorInstance.setSelection(activeSelection.start, activeSelection.start)
            } else {
                editorInstance.setSelection(activeSelection.end, activeSelection.end)
            }
            false
        } else {
            !activeState.isManualSelectionMode
        }
    }

    /**
     * A snippet that has just been expanded, kept for exactly one keystroke so the next backspace can
     * put the shortcut back (issue #283). [inserted] is what stands in the editor now, [replaced] what
     * the user had typed — both including the boundary character that triggered the expansion.
     */
    private data class SnippetExpansion(val inserted: String, val replaced: String)

    private var pendingExpansion: SnippetExpansion? = null

    /**
     * An auto-correction that has just been applied, kept for exactly one keystroke so the next
     * backspace can put the typed word back (issue #295).
     */
    private var pendingAutoCorrection: AutoCorrection? = null

    /**
     * The silent correction the last finished word ended in, until another word finishes (issue #428):
     * a punctuation mark typed behind it swallows the space the correction was confirmed with.
     *
     * Deliberately not [pendingAutoCorrection], whose one keystroke is too short for this. `?` and `!`
     * sit on the symbol layer, and the tap that brings the layer up is a keystroke too — the undo is
     * right to let go there, but the space in front of the cursor is still the correction's.
     *
     * Proves itself against the editor ([boundaryAfter]) before it is used, so it only has to be let go
     * where a word ends some other way — [endOfWord] without a correction, a candidate, a glide — or
     * where the correction itself is taken back.
     *
     * Volatile because the strip reads it too, off the main thread ([restoreCandidates], keyboards phase 4b).
     * Let go of, with [pendingAutoCorrection], when a field starts or ends and when the cursor leaves it
     * ([onAppSelectionChanged]).
     */
    @Volatile
    private var lastWordCorrection: AutoCorrection? = null

    /** A correction taken back, waiting for the next key before it counts (keyboards phase 4b). */
    private val pendingUndo = PendingUndo<AutoCorrection>()

    /**
     * The words kept for revising one word back, and the revision written last, which the strip offers back until the
     * next word begins (keyboards phase 6).
     */
    private val revisions = RevisionTracker()

    /** Whether the key before wrote a revision, which the backspace right after it takes back ([undoRevision]). */
    private var isRevisionAtLastKey = false

    /**
     * The changes made in this field, for as long as the keyboard stays on it: each can be taken back when the cursor
     * comes to its word again.
     */
    private val recentCorrections = RecentCorrections()

    /**
     * The revision written last, while it can be taken back by itself ([RevisionTracker.toRestore]). Not the capital of
     * a name's first word that goes with the change of its last one ([takeBackWithFirstOfName]).
     */
    private fun revisionToRestore(): RevisionTracker.Written? {
        val content = editorInstance.activeContent
        return revisions.toRestore(
            textBeforeCursor = content.textBeforeSelection,
            cursor = cursorOf(content),
            isSelectionMode = content.selection.isSelectionMode,
            isComposingWord = content.currentWordText.isNotEmpty(),
        )?.takeUnless { written -> lastWordCorrection?.let(written::goesWith) == true }
    }

    /**
     * Puts back the word a revision replaced (keyboards phase 6), read from the editor and written so that the cached
     * content keeps up ([EditorInstance.replaceBeforeCursorChecked]); true when it did.
     *
     * From the strip's chip it is counted as an undo at once, not on the next key as after a backspace
     * ([byBackspace], [PendingUndo]): the tap says the typed word was meant, and a backspace after it edits the text at
     * the cursor, a word further on, so it must not take that back. The same revision is not made again.
     */
    private fun takeBackRevision(written: RevisionTracker.Written, byBackspace: Boolean): Boolean {
        val edit = written.edit
        if (!putBack(edit)) return false
        revisions.takenBack(written)
        val correction = revisionAsCorrection(edit, written.start)
        if (byBackspace) holdUndo(correction) else noteTakenBack(correction)
        return true
    }

    /**
     * Takes back the revision the key before wrote, for the backspace right after it; true when it did. As after any
     * change of the keyboard's own that is spent on the undo, and only the next one deletes. A capital the same Space
     * put in behind the revised word stays.
     *
     * Not where that key corrected the word behind it as well ("hone frpm" to "home from"): the word at the cursor is
     * the one the eye is on, and the backspace takes that one back ([undoAutoCorrection]). The strip still offers the
     * other.
     */
    private fun undoRevision(): Boolean {
        if (pendingAutoCorrection?.change == SilentChange.CORRECTION) return false
        val written = revisionToRestore().takeIf { isRevisionAtLastKey } ?: return false
        isRevisionAtLastKey = false
        if (!takeBackRevision(written, byBackspace = true)) return false
        // A space the keyboard wrote behind a mark is still its own; see [takeBack].
        if (written.edit.typed.length != written.edit.revised.length) editorInstance.autoSpace.expectOneMoreUpdate()
        pendingAutoCorrection = null
        return true
    }

    /** Writes the typed word of [edit] over the revised one; true when the editor then reads so. */
    private fun putBack(edit: RevisionEdit): Boolean {
        val before = editorInstance.textBeforeCursorFromEditor(edit.restoreDeleteBefore + READ_BACK_SLACK)
        if (before == null || !revisionStands(before, edit)) return false
        val isBack =
            editorInstance.replaceBeforeCursorChecked(before, edit.restoreDeleteBefore, edit.typed + edit.tail)
        if (!isBack) revisions.fieldRefused()
        return isBack
    }

    /**
     * Puts back the word an earlier change replaced, from the strip's chip, over the whole of the changed word wherever
     * in it the cursor stands, which ends up behind it. Read from the editor and written so that the cached content
     * keeps up, as every edit away from the word being typed is.
     *
     * Counted as an undo at once, for the reason [takeBackRevision] gives. The next word is no pair of this one and
     * revises nothing before it, and the space rules start anew: the cursor is at another place than the last word.
     */
    private fun takeBackRecent(found: RecentCorrections.Found) {
        val correction = found.entry.correction
        val isWritten = if (found.isSelected) {
            editorInstance.replaceSelectedChecked(correction.inserted, correction.replaced)
        } else {
            editorInstance.replaceWordAtCursorChecked(correction.inserted, found.behindCursor, correction.replaced)
        }
        if (!isWritten) return
        lastWordCorrection = null
        editorInstance.autoSpace.setInactive()
        editorInstance.phantomSpace.setInactive()
        revisions.letGo()
        learning.chainBroken()
        TouchTrace.reset()
        noteTakenBack(correction)
    }

    /**
     * A change taken back from the strip after the text had gone on: the words after it moved, it is not offered again,
     * and the tap counts as an undo at once.
     */
    private fun noteTakenBack(correction: AutoCorrection) {
        forgetRecent(correction)
        // Writing on from the strip: an undo still waiting for its next key has stood (keyboards phase 4b).
        pendingUndo.release()?.let(::confirmUndo)
        confirmUndo(correction)
    }

    /**
     * The word [correction] replaced stands again: nothing is left to take back there, and what follows it moved. Where
     * it was the user who took it back ([byUser]), it is not changed again there either, but for the letters of a
     * shape-based language, which the next Space must still turn into its characters.
     */
    private fun forgetRecent(
        correction: AutoCorrection,
        byUser: Boolean = true,
        lastOfName: AutoCorrection? = null,
    ) {
        if (byUser && correction.change != SilentChange.CONVERSION) {
            recentCorrections.takenBack(correction, lastOfName)
        } else {
            recentCorrections.forget(correction)
        }
        shiftCorrectionsAfter(
            correction.start, correction.inserted.length, correction.replaced.length - correction.inserted.length,
        )
    }

    /**
     * Expands a typed snippet trigger (issue #283): if the word right before the cursor is a shortcut
     * of a `[snippet]` prompt, it is replaced by that snippet plus [boundary] — the space, punctuation
     * mark or line break that ended the word. Returns true when that happened, in which case the caller
     * is done: the boundary character has already been written.
     *
     * Writing the boundary here rather than letting the normal path append it afterwards is deliberate.
     * The replacement goes straight to the InputConnection, so the cached editor content is one step
     * behind for a moment, and `commitChar`'s auto-space logic would decide on stale text.
     */
    /**
     * The snippet trigger standing before the cursor, or null when there is none — the question
     * [expandSnippet] asks before it acts, split out so [handleEnter] can ask it *without* acting.
     *
     * Never in a password field, and never while something is selected (the selection is what the user
     * means to replace, not the word before it).
     */
    private fun pendingSnippetTrigger(): String? {
        if (SnippetTriggers.isEmpty) return null
        if (activeState.keyVariation == KeyVariation.PASSWORD) return null
        val content = editorInstance.activeContent
        if (content.selection.isSelectionMode) return null
        val token = SnippetTriggers.triggerCandidate(content.textBeforeSelection) ?: return null
        return token.takeIf { SnippetTriggers.bodyFor(it) != null }
    }

    private fun expandSnippet(boundary: String): Boolean {
        val token = pendingSnippetTrigger() ?: return false
        val body = SnippetTriggers.bodyFor(token) ?: return false

        val inserted = body + boundary
        val replaced = token + boundary
        TouchTrace.reset() // the word is gone, and with it its tap evidence (issue #242)
        editorInstance.autoSpace.setInactive()
        editorInstance.phantomSpace.setInactive()
        editorInstance.replaceTextBeforeCursor(token.length, inserted)
        pendingExpansion = SnippetExpansion(inserted = inserted, replaced = replaced)
        return true
    }

    /** What stands between [correction]'s word and the cursor, or null where it does not stand right before it. */
    private fun boundaryAfter(correction: AutoCorrection): String? {
        val content = editorInstance.activeContent
        if (content.selection.isSelectionMode) return null
        return correction.boundaryBefore(content.textBeforeSelection, cursorOf(content))
    }

    /** Where in the editor the cursor stands, or -1 where the editor's place in its text is not known. */
    private fun cursorOf(content: EditorContent): Int = if (content.offset >= 0) content.selection.start else -1

    /**
     * Puts back the word the previous keystroke auto-corrected away, if the editor still ends in what
     * the correction wrote. Returns true when the backspace was spent on that instead of deleting.
     *
     * The boundary that triggered the correction — the space or punctuation mark typed after it — is
     * kept: the point is to take back a word that was changed for you, not to undo your own keystroke.
     * A second backspace then deletes normally, because this only ever fires once.
     */
    private fun undoAutoCorrection(): Boolean {
        val correction = pendingAutoCorrection ?: return false
        pendingAutoCorrection = null
        isRevisionAtLastKey = false
        return takeBackWithFirstOfName(correction)
    }

    /**
     * Takes back [correction], and with it what the same Space made of the word before it where the two are one name:
     * both capitals of "New York" were written at once, so they go at once. What that says about the name is counted
     * with its last word, without whose capital the first one gets none.
     */
    private fun takeBackWithFirstOfName(correction: AutoCorrection): Boolean {
        val goesWith = revisions.written?.goesWith(correction) == true
        if (!takeBack(correction)) return false
        revisions.lastTakenBack(correction)
        val firstOfName = revisions.written?.takeIf { goesWith } ?: return true
        if (putBack(firstOfName.edit)) {
            revisions.takenBack(firstOfName)
            forgetRecent(revisionAsCorrection(firstOfName.edit, firstOfName.start), lastOfName = correction)
        }
        return true
    }

    /**
     * Puts back the word [correction] replaced, if the editor still ends in what it wrote; true when it did.
     * Shared by the backspace ([undoAutoCorrection]) and the strip's restore ([restoreFromStrip]), which take a
     * correction back in exactly the same way (keyboards phase 4b).
     */
    private fun takeBack(correction: AutoCorrection): Boolean {
        lastWordCorrection = null
        val boundary = boundaryAfter(correction) ?: return false
        if (!writeTypedWord(correction, boundary)) return false
        // A space the keyboard wrote behind the mark is still its own, and still goes when another mark follows; the
        // editor reports this edit too, when it moved the cursor.
        if (correction.replaced.length != correction.inserted.length) editorInstance.autoSpace.expectOneMoreUpdate()
        // The restored word is the user's own spelling again; nothing about the taps that produced it
        // still describes what is in the editor (issue #242).
        TouchTrace.reset()
        holdUndo(correction)
        return true
    }

    /**
     * The word [correction] replaced was put back at a key press. What that says about the word is counted only once it
     * has stood: the next key decides ([PendingUndo], keyboards phase 4b).
     */
    private fun holdUndo(correction: AutoCorrection) {
        forgetRecent(correction)
        pendingUndo.hold(correction)?.let(::confirmUndo)
        learning.chainBroken()
    }

    /** Restore the original spelling only while the editor confirms the correction and its boundary. */
    private fun writeTypedWord(correction: AutoCorrection, boundary: String): Boolean {
        val written = correction.inserted + boundary
        val typed = correction.replaced + boundary
        val before = editorInstance.textBeforeCursorFromEditor(written.length + READ_BACK_SLACK) ?: return false
        if (!before.endsAsWritten(written)) return false
        return editorInstance.replaceBeforeCursorChecked(before, written.length, typed)
    }

    /**
     * Puts back the word the full stop or colon just before [next] corrected, when [next] shows that it ended no word
     * ([holdsNameTogether]): `Anna.` becomes `anna.` again as the `s` of `anna.schmidt` is typed. Before that letter is
     * written, and only while [correction], made at the last key, stands right before the cursor.
     *
     * No undo of the user's: nobody said the correction was wrong for the word where it ends one, so nothing is
     * remembered or learned from it, and the backspace after it deletes.
     */
    private fun putBackInsideName(correction: AutoCorrection?, next: String) {
        if (correction == null || correction.change == SilentChange.CONVERSION) return
        val boundary = boundaryAfter(correction) ?: return
        if (!holdsNameTogether(boundary, next) || !writeTypedWord(correction, boundary)) return
        lastWordCorrection = null
        forgetRecent(correction, byUser = false)
        learning.chainBroken()
    }

    /**
     * Puts back what was corrected further up in the name before the cursor, when [next] shows it to be an address
     * ([beginsAddress]): a hyphen ends a word like any other mark, so `cornel-` had become `colonel-` before anything
     * told that `cornel-holton@web.de` would follow. Before [next] is written, and no undo of the user's, as in
     * [putBackInsideName].
     */
    private fun putBackInsideAddress(next: String) {
        if (recentCorrections.isEmpty) return
        val content = editorInstance.activeContent
        if (content.selection.isSelectionMode) return
        val name = nameBefore(content.textBeforeSelection)
        if (!beginsAddress(name, next)) return
        val start = cursorOf(content) - name.length
        val corrections = recentCorrections.within(name, start).ifEmpty { return }
        val before = editorInstance.textBeforeCursorFromEditor(name.length + READ_BACK_SLACK) ?: return
        if (!before.endsWith(name)) return
        if (!editorInstance.replaceBeforeCursorChecked(before, name.length, corrections.takenOutOf(name, start))) return
        lastWordCorrection = null
        corrections.forEach { forgetRecent(it, byUser = false) }
        learning.chainBroken()
    }

    /**
     * What ended a corrected word is written: all of it belongs to the one key, an emoji as well as a mark and the
     * space the keyboard put behind it, so that a backspace still takes the correction back ([AutoCorrection.ending]).
     */
    private fun noteEnding() {
        val textBefore = editorInstance.activeContent.textBeforeSelection
        fun AutoCorrection.withEnding() = copy(ending = textBefore.substringAfterLast(inserted, ""))
        pendingAutoCorrection = pendingAutoCorrection?.withEnding()
        lastWordCorrection = lastWordCorrection?.withEnding()
        // Two edits were made at this key, the word and the mark, and the editor reports both.
        editorInstance.autoSpace.expectOneMoreUpdate()
    }

    /** Counts a correction that was taken back and whose restored word then stood (keyboards phase 4b). */
    private fun confirmUndo(correction: AutoCorrection) {
        // Taking a correction back is the plainest thing a user can say about a word: *that spelling
        // was intended* (issue #318). It counts double, and it bypasses the slip reasoning, which would
        // otherwise reject it for certain — a word restored from a correction is one cheap edit from a
        // dictionary word by construction, which is exactly what that reasoning treats as a typo.
        val restored = correction.typedForUndo.trim()
        val allowLearning = correction.compound?.mayLearn != false
        if (allowLearning && restored.isNotEmpty()) {
            nlpManager.learnFinishedWord(
                word = restored,
                origin = WordOrigin.TYPED,
                tapPoints = null,
                weight = WordLearningGate.REJECTION_WEIGHT,
                trustedByUser = true,
            )
        }
        // That counting only protects the word sightings later, and never in a field that asks for no learning,
        // so the same change came straight back the next time the word was typed. Remembered now, and not made
        // again (keyboards phase 4b) — except a shape-based conversion, which the next Space must still make.
        if (correction.change != SilentChange.CONVERSION) {
            nlpManager.noteUndoneCorrection(correction.typedForUndo, correction.correctedForUndo, allowLearning)
        }
    }

    /**
     * Lets go of what the keyboard remembers about the last correction (keyboards phase 4b): it belongs to the text
     * it was made in. An undo still waiting for its next key has stood — the field moved on without a delete — and
     * counts.
     */
    private fun letGoOfCorrections() {
        pendingUndo.release()?.let(::confirmUndo)
        pendingAutoCorrection = null
        lastWordCorrection = null
        // And of the words kept for a revision, the field's refusal of one included (keyboards phase 6), and of the
        // taps waiting to be judged (keyboards phase 8).
        manualEdit.reset()
        revisions.fieldChanged()
        TouchTrace.forget()
        learning.letGo()
    }

    /**
     * The keyboard starts on a field, a new one or, with [isRestart], the same one again.
     *
     * The same one with its text still in it keeps what can be taken back there: a browser or a messenger may start its
     * field anew at any moment, and between the space and the backspace the undo was lost for no reason to be seen.
     * Android calls it a restart also where a page or a Compose screen has moved on to another field of its own. One of
     * another kind is told by its attributes; for the rest, nothing acts here unless the text around the cursor and its
     * place prove it.
     */
    fun onEditorInputStarted(isRestart: Boolean) {
        nlpManager.editorChanged(restarting = isRestart)
        glideSession++
        val info = editorInstance.activeInfo
        val isSameKind = info.inputAttributes == startedOn
        startedOn = info.inputAttributes
        fieldsStarted++
        if (!isRestart) {
            letGoOfCorrections()
            // Another field after an Enter is the next line of a checklist: the text still stands on the one before.
            lineBreakSends.movedOn()
            if (!lineSteps.mayLeadTo(info.packageName, SystemClock.uptimeMillis())) recentCorrections.clear()
            return
        }
        val isEmptied = info.initialSelection.end <= 0 && editorInstance.readsEmpty()
        if (isEmptied || !isSameKind) letGoOfCorrections() else learning.letGo()
        if (!isSameKind) recentCorrections.clear() else if (isEmptied) recentCorrections.emptied()
        noteFieldAfterLineBreak()
    }

    /** What the field the keyboard last started on said of itself, to know a restart that is another field. */
    private var startedOn: InputAttributes? = null

    /** How often the keyboard started on a field, to tell whether another one followed the field it left. */
    private var fieldsStarted = 0

    /** Whether the next field may be the next line of the same list, whose changes are then kept. */
    private val lineSteps = LineSteps()

    /** The apps whose field was seen to send on a line break without saying so. */
    private val lineBreakSends = LineBreakSends()

    private fun noteLineStep() = lineSteps.stepped(editorInstance.activeInfo.packageName, SystemClock.uptimeMillis())

    /** Types the line break of an Enter, and has [lineBreakSends] watch what the app makes of it. */
    private fun breakLine() {
        typing { editorInstance.performEnter() }
        applyPendingRevision(afterEnter = true)
        lineBreakSends.lineBroken(editorInstance.activeInfo.packageName, SystemClock.uptimeMillis())
    }

    /** The field reports itself anew, which right after a line break may mean that the app has sent the text. */
    private fun noteFieldAfterLineBreak() {
        lineBreakSends.fieldChanged(
            app = editorInstance.activeInfo.packageName,
            now = SystemClock.uptimeMillis(),
            readsEmpty = editorInstance::readsEmpty,
        )
    }

    /**
     * The keyboard lets go of a field. What was taken back there where nothing may be learned goes with it —
     * after an undo still waiting has been counted, which may be one of those.
     */
    fun onEditorInputFinished() {
        letGoOfCorrections()
        letGoOfRecentCorrections()
        nlpManager.endFieldUndos()
        nlpManager.editorChanged(restarting = false)
    }

    /**
     * The changes made in the field go with it, but for the moment it takes a list to move on to its next line; if none
     * follows, they go then.
     */
    private fun letGoOfRecentCorrections() {
        if (!lineSteps.mayLeadOn(SystemClock.uptimeMillis())) {
            recentCorrections.clear()
            return
        }
        val startedBefore = fieldsStarted
        scope.launch(Dispatchers.Main) {
            delay(WATCH_MS)
            if (fieldsStarted == startedBefore) recentCorrections.clear()
        }
    }

    /**
     * Text is about to be written. Where the field holds none and the user has not deleted it, what was changed there
     * before is gone with its text: the app has sent it without a word, or it stands on the line above, in a field of
     * its own.
     */
    private fun noteWriting() {
        if (recentCorrections.isEmpty) return
        recentCorrections.writing(
            isFieldEmpty = editorInstance.activeContent.text.isEmpty() && editorInstance.readsEmpty(),
        )
    }

    /**
     * The text from [from] back to [to] was deleted by a key or a swipe of the keyboard's; see [RecentCorrections]. A
     * swipe presses no key, so an undo that waits for the next one is let go of here ([PendingUndo]).
     */
    fun onTextDeleted(from: Int, to: Int) {
        pendingUndo.onDelete()
        recentCorrections.deleted(from, to, leavesEmpty = editorInstance.activeContent.text.isEmpty())
    }

    /**
     * Runs [write], which types at the cursor or over the selection. What was selected is deleted by it, and the
     * changed words behind it move along with the text.
     */
    private inline fun typing(write: () -> Unit) {
        val selection = editorInstance.activeContent.selection
        if (selection.isSelectionMode) recentCorrections.deleted(selection.end, selection.start, leavesEmpty = false)
        write()
        noteMovedAlong(selection.start)
    }

    /** Records the tap behind [text], which is about to be typed and goes on with the word before the cursor. */
    private fun recordTap(text: String) {
        TouchTrace.goOnFrom(editorInstance.activeContent.composingText)
        TouchTrace.commit(text)
    }

    /** Writes [text] at the cursor: a space, a sign, an emoji or the text of a quick action. For the main thread. */
    fun typeText(text: String) = typing { editorInstance.commitText(text) }

    /** The text from [end] on, where the last edit ended before it was made, begins at the cursor now. */
    private fun noteMovedAlong(end: Int) {
        val cursor = cursorOf(editorInstance.activeContent)
        if (cursor >= 0) recentCorrections.moved(end, cursor - end)
    }

    /**
     * Whether the word being typed in [content] is one the keyboard changed there and the user has put back, or deleted
     * and typed again, so that Space will leave it ([endOfWord]) and the strip marks nothing in its place.
     */
    fun staysAsTyped(content: EditorContent, isInBar: Boolean = false): Boolean =
        if (isInBar) {
            barTyping.staysAsTyped(content)
        } else {
            recentCorrections.staysAsTyped(content.composingText, wordStartOf(content))
        }

    /**
     * Lets go of a correction once the app's cursor has left it behind (keyboards phase 4b): moved back in front of
     * the corrected word, or a selection opened. The app reports the keyboard's own writes too, and some of them
     * late, so only a cursor that stood at or after the word before the move counts. A move further on is not
     * seen here, only answered: nothing acts on a correction that is not right before the cursor ([boundaryAfter]).
     */
    private fun letGoOfCorrectionsLeftBehind(oldStart: Int, newStart: Int, newEnd: Int) {
        fun leftBehind(start: Int?): Boolean =
            start != null && start >= 0 && oldStart >= start && (newStart != newEnd || newStart < start)
        if (leftBehind(pendingAutoCorrection?.start)) pendingAutoCorrection = null
        if (leftBehind(lastWordCorrection?.start)) lastWordCorrection = null
        // The same for a revision and for the word that may be revised next (keyboards phase 6).
        if (newStart != newEnd || newStart < oldStart - 1) manualEdit.reset()
        revisions.leftBehind(oldStart, newStart, newEnd)
    }

    /**
     * Undoes the snippet expansion of the previous keystroke, if the editor still ends exactly in what
     * was inserted. Returns true when the backspace was consumed by putting the shortcut back.
     */
    private fun undoSnippetExpansion(): Boolean {
        val expansion = pendingExpansion ?: return false
        pendingExpansion = null
        val content = editorInstance.activeContent
        if (content.selection.isSelectionMode) return false
        // Only the last stretch is compared: the cached text before the cursor is capped, so a snippet
        // longer than that would never match in full. Deleting past the cache is fine, that goes to the
        // editor itself.
        if (!content.textBeforeSelection.endsWith(expansion.inserted.takeLast(TAIL_MATCH_LENGTH))) return false
        editorInstance.replaceTextBeforeCursor(expansion.inserted.length, expansion.replaced)
        return true
    }

    private fun revertPreviouslyAcceptedCandidate() {
        editorInstance.phantomSpace.candidateForRevert?.let { candidateForRevert ->
            candidateForRevert.sourceProvider?.let { sourceProvider ->
                scope.launch {
                    sourceProvider.notifySuggestionReverted(
                        subtype = subtypeManager.activeSubtype,
                        candidate = candidateForRevert,
                    )
                }
            }
        }
    }

    /**
     * Takes back what the keyboard changed on its own at the key before, for the backspace that comes straight after;
     * true when there was something, and the backspace then deletes nothing. A second one deletes normally.
     */
    private fun takeBackLastChange(): Boolean {
        // After a snippet expanded it puts the shortcut back (issue #283).
        if (undoSnippetExpansion()) {
            TouchTrace.reset()
            return true
        }
        // And after an auto-correction the typed word (issue #295), which is the fastest way out of a correction you
        // did not want. So it is after a revision of the word before, where the word at the cursor was not corrected.
        return undoRevision() || undoAutoCorrection()
    }

    /**
     * Handles a [KeyCode.DELETE] event.
     */
    private fun handleBackwardDelete(unit: OperationUnit) {
        if (inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            return handleForwardDelete(unit)
        }
        activeState.batchEdit {
            it.isManualSelectionMode = false
            it.isManualSelectionModeStart = false
            it.isManualSelectionModeEnd = false
        }
        revertPreviouslyAcceptedCandidate()
        if (takeBackLastChange()) return
        // Keep the tap evidence aligned with the word: a single-character backspace drops the last tap,
        // anything coarser (a whole word) invalidates the trace entirely (issue #242).
        val content = editorInstance.activeContent
        val mayResume = unit == OperationUnit.CHARACTERS && nlpManager.mayLearnWords() &&
            !content.selection.isSelectionMode && activeState.keyVariation != KeyVariation.PASSWORD
        val resumed = if (mayResume && content.composingText.isEmpty()) {
            manualEdit.removeSpace(content.textBeforeSelection, content.selection.start)
        } else null
        if (mayResume && TouchTrace.wasFullyTyped(content.composingText)) {
            manualEdit.deleting(content.composingText, wordStartOf(content))
        } else {
            manualEdit.reset()
        }
        if (unit == OperationUnit.CHARACTERS) {
            TouchTrace.pop()
        } else {
            TouchTrace.reset()
            // Not a retraction of the word for learning purposes (issue #318). There used to be an
            // "unlearn what you just deleted" hook here, and the device test showed it was theatre: it
            // only fires for KeyCode.DELETE_WORD, which is neither the default swipe action nor the one
            // that works — "delete words precisely" deletes by *selecting* and never reaches this path,
            // so the hook was unreachable in practice while looking like a feature. Taking a word back is
            // the long-press on its suggestion and the Learned words screen, both of which are deliberate.
            // Deleting a word right after typing it is usually editing this text, not a statement about
            // your vocabulary — and promotion needs three sightings, so there is room to change your mind.
            learning.chainBroken()
        }
        editorInstance.deleteBackwards(unit)
        if (resumed != null) TouchTrace.resumeWord(resumed)
    }

    /**
     * Handles a [KeyCode.FORWARD_DELETE] event.
     */
    private fun handleForwardDelete(unit: OperationUnit) {
        activeState.batchEdit {
            it.isManualSelectionMode = false
            it.isManualSelectionModeStart = false
            it.isManualSelectionModeEnd = false
        }
        revertPreviouslyAcceptedCandidate()
        editorInstance.deleteForwards(unit)
    }

    /**
     * Handles a [KeyCode.ENTER] event.
     */
    private fun handleEnter() {
        val info = editorInstance.activeInfo
        val isShiftPressed = inputEventDispatcher.isPressed(KeyCode.SHIFT)
        // "Enter as a key press" (a second terminal user, e-mail 2026-12-15): where Enter would type a line
        // break, it presses the key instead, as the long-press ↵ does. A field's own action (send, search, go)
        // is untouched, and Shift held still types the line break. No snippet expands, for the reason the
        // long-press variant gives: this Enter runs the line, and would run an expansion unread.
        val asKeyPress = prefs.keyboard.enterSendsKeyPress.get() && !isShiftPressed
        endWordAtEnter(
            onlyBreaksLine = enterOnlyBreaksLine(info.inputAttributes, info.imeOptions, isShiftPressed, asKeyPress),
        )
        if (editorInstance.tryPerformEnterCommitRaw()) {
            return
        }
        if (info.imeOptions.flagNoEnterAction || info.inputAttributes.flagTextMultiLine && isShiftPressed) {
            if (asKeyPress) {
                pressEnterKey()
                return
            }
            if (expandSnippet("\n")) return
            breakLine()
        } else {
            when (val action = info.imeOptions.action) {
                ImeOptions.Action.DONE,
                ImeOptions.Action.GO,
                ImeOptions.Action.NEXT,
                ImeOptions.Action.PREVIOUS,
                ImeOptions.Action.SEARCH,
                ImeOptions.Action.SEND -> {
                    // v3 (phase 8): a field sent, finished or searched keeps its last word as sent, and no next word
                    // will come to show that it stood: its pair is learned now.
                    if (action in SENDING_ACTIONS) {
                        learning.sent(editorInstance.activeContent.textBeforeSelection)?.let(::learnKept)
                    }
                    // Deliberately no snippet expansion here (issue #283): this Enter submits the field,
                    // so expanding would insert the block and send it in the same keystroke, unread.
                    editorInstance.performEnterAction(action)
                }
                else -> {
                    if (asKeyPress) {
                        pressEnterKey()
                        return
                    }
                    if (expandSnippet("\n")) return
                    breakLine()
                }
            }
        }
    }

    /**
     * Ends the word before an Enter, and corrects it where the Enter [onlyBreaksLine]: in a note, a list or a message
     * of several lines, where the change stands on the screen and one backspace takes it back. Anywhere else the word
     * would be rewritten in the instant it is sent, and it is only offered for learning ([offerWordEndedByEnter]).
     *
     * So it is in an app that turned out to send on a line break ([lineBreakSends]), for a word the user did not just
     * type or in a field that does not answer ([mayCorrectAtEnter]), for a snippet's trigger, which Enter expands, and
     * in a shape-based language, whose Enter writes the letters as they stand.
     */
    private fun endWordAtEnter(onlyBreaksLine: Boolean) {
        if (!onlyBreaksLine || lineBreakSends.sendsIn(editorInstance.activeInfo.packageName) ||
            !mayCorrectAtEnter(
                word = editorInstance.activeContent.composingText,
                fieldAnswers = { editorInstance.textBeforeCursorFromEditor(1) != null },
            ) ||
            pendingSnippetTrigger() != null || nlpManager.providerForcesSuggestionOn(subtypeManager.activeSubtype)
        ) {
            offerWordEndedByEnter()
            return
        }
        val standaloneCapitalization = pendingStandaloneCapitalization()
        if (endOfWord('\n') == null) applyStandaloneCapitalization(standaloneCapitalization)
    }

    /**
     * The long-press entry of Enter while "Enter as a key press" is on: the line break that a plain Enter no
     * longer types. The entry always offers the other Enter, so a multi-line prompt in a terminal stays
     * possible with the switch on, as a submitting one is with it off.
     */
    private fun handleEnterLineBreak() {
        val info = editorInstance.activeInfo
        endWordAtEnter(
            onlyBreaksLine = enterOnlyBreaksLine(
                info.inputAttributes, info.imeOptions, asksForBreak = true, asKeyPress = false,
            ),
        )
        if (editorInstance.tryPerformEnterCommitRaw()) return
        if (expandSnippet("\n")) return
        breakLine()
    }

    /**
     * Handles a [KeyCode.ENTER_KEY_PRESS] event: Enter as a key press, never as a typed line break or the
     * field's IME action (see [EditorInstance.performEnterKeyPress]). The word before it is offered for
     * learning as [handleEnter] does; no snippet expands, since this Enter is meant to run the line.
     */
    private fun handleEnterKeyPress() {
        offerWordEndedByEnter()
        pressEnterKey()
    }

    /**
     * Offers the word an Enter of any kind ends for learning. Enter ends a word too, and in a chat app it is the
     * *usual* way to end the last one (issue #375): a word typed on its own line was never counted, never paired with
     * its predecessor and therefore never learned, however often it was typed. Reported as "six sightings, still 1×".
     *
     * Unless it is a snippet's trigger: `expandSnippet` runs before `endOfWord` on the space path, so a trigger never
     * reaches the vocabulary there either (issue #283). A shortcut somebody invented is not a word they typed.
     */
    private fun offerWordEndedByEnter() {
        revisions.takePending()
        if (pendingSnippetTrigger() == null) {
            // A word end for the pairs too, of the word before and of this one (keyboards phase 8).
            val content = editorInstance.activeContent
            noteWordEndForLearning(content, wordStartOf(content))
            offerFinishedWordForLearning()
        }
        TouchTrace.reset() // word boundary (issue #242)
    }

    /** Presses Enter as a key. It may send the text or run the line, so the last word is learned as [handleEnter]'s is. */
    private fun pressEnterKey() {
        learning.sent(editorInstance.activeContent.textBeforeSelection)?.let(::learnKept)
        editorInstance.performEnterKeyPress()
    }

    /**
     * Handles a [KeyCode.LANGUAGE_SWITCH] event. Also handles if the language switch should cycle
     * FlorisBoard internal or system-wide.
     */
    private fun handleLanguageSwitch() {
        when (prefs.keyboard.utilityKeyAction.get()) {
            UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS,
            UtilityKeyAction.SWITCH_LANGUAGE -> subtypeManager.switchToNextSubtype()
            // The utility key is explicitly configured to jump to the next keyboard app, so honour that.
            UtilityKeyAction.SWITCH_KEYBOARD_APP -> FlorisImeService.switchToNextInputMethod()
            // Remaining cases (utility key set to emojis / disabled) can only reach here via the Smartbar
            // "Switch language" quick action — which should switch language regardless of the utility-key
            // setting. Cycle the configured layouts when there is more than one, and only fall back to the
            // next keyboard app when there is nothing to cycle (issue #200).
            else -> if (subtypeManager.subtypes.size >= 2) {
                subtypeManager.switchToNextSubtype()
            } else {
                FlorisImeService.switchToNextInputMethod()
            }
        }
    }

    /** The cursor's place when Shift was last pressed for one letter, or the field of the keyboard's own as it read. */
    private var shiftPressedAt = EditorRange.Unspecified
    private var shiftPressedIn: FieldText? = null

    /**
     * Whether the Shift pressed for one letter still waits for it. While a field of the keyboard's own has the keys it
     * is that one's letter, whatever the app reports: the translation just written there, for one.
     */
    private fun isShiftWaiting(): Boolean {
        val field = activeInternalField()?.let(::fieldText)
            ?: return isShiftUnused(activeState.inputShiftState, shiftPressedAt, editorInstance.activeContent)
        return isShiftUnused(activeState.inputShiftState, isAtSamePlace = field == shiftPressedIn)
    }

    /**
     * Handles a [KeyCode.SHIFT] down event.
     */
    private fun handleShiftDown(data: KeyData) {
        // Gboard-style: when text is selected, Shift cycles the selection's capitalization
        // (Title case → UPPERCASE → lowercase → …) and keeps it selected, instead of toggling the shift state.
        if (cycleSelectionCapitalization()) return
        val prefs = prefs.keyboard.capitalizationBehavior
        when (prefs.get()) {
            CapitalizationBehavior.CAPSLOCK_BY_DOUBLE_TAP -> {
                if (inputEventDispatcher.isConsecutiveDown(data)) {
                    activeState.inputShiftState = InputShiftState.CAPS_LOCK
                } else {
                    if (activeState.inputShiftState == InputShiftState.UNSHIFTED) {
                        activeState.inputShiftState = InputShiftState.SHIFTED_MANUAL
                    } else {
                        activeState.inputShiftState = InputShiftState.UNSHIFTED
                    }
                }
            }
            CapitalizationBehavior.CAPSLOCK_BY_CYCLE -> {
                activeState.inputShiftState = when (activeState.inputShiftState) {
                    InputShiftState.UNSHIFTED -> InputShiftState.SHIFTED_MANUAL
                    InputShiftState.SHIFTED_MANUAL -> InputShiftState.CAPS_LOCK
                    InputShiftState.SHIFTED_AUTOMATIC -> InputShiftState.UNSHIFTED
                    InputShiftState.CAPS_LOCK -> InputShiftState.UNSHIFTED
                }
            }
        }
        shiftPressedAt = editorInstance.activeContent.selection
        shiftPressedIn = activeInternalField()?.let(::fieldText)
    }

    /**
     * Handles a [KeyCode.SHIFT] up event.
     */
    private fun handleShiftUp(data: KeyData) {
        if (activeState.inputShiftState != InputShiftState.CAPS_LOCK && !inputEventDispatcher.isAnyPressed() &&
            !inputEventDispatcher.isUninterruptedEventSequence(data)) {
            activeState.inputShiftState = InputShiftState.UNSHIFTED
        }
    }

    /**
     * Gboard-style Shift-on-selection: if there is a non-empty text selection, cycle its capitalization
     * (Title case → UPPERCASE → lowercase → …), keep it selected, and report that Shift was consumed. Handy
     * for fixing a name/word the dictation mis-cased without repositioning the cursor.
     */
    private fun cycleSelectionCapitalization(): Boolean {
        val content = editorInstance.activeContent
        val selection = content.selection
        if (selection.isNotValid || !selection.isSelectionMode) return false
        val selected = content.selectedText
        if (selected.isEmpty() || selected.none { it.isLetter() }) return false
        val locale = subtypeManager.activeSubtype.primaryLocale
        val next = nextCapitalization(selected, locale)
        if (next != selected) {
            val start = selection.start
            editorInstance.commitTextRaw(next)
            editorInstance.setSelection(start, start + next.length)
        }
        return true
    }

    /** Next state in the Title → UPPER → lower cycle for [text] (falls back to Title for mixed input). */
    private fun nextCapitalization(text: String, locale: FlorisLocale): String {
        val lower = text.lowercase(locale)
        val upper = text.uppercase(locale)
        val title = titlecaseWords(text, locale)
        return when {
            text == upper && upper != lower -> lower
            text == title && title != upper -> upper
            text == lower -> title
            else -> title
        }
    }

    /** Capitalizes the first letter of every whitespace-separated word and lowercases the rest. */
    private fun titlecaseWords(text: String, locale: FlorisLocale): String {
        val sb = StringBuilder(text.length)
        var atWordStart = true
        for (ch in text) {
            when {
                ch.isLetter() -> {
                    sb.append(if (atWordStart) ch.toString().uppercase(locale) else ch.toString().lowercase(locale))
                    atWordStart = false
                }
                ch.isWhitespace() -> { sb.append(ch); atWordStart = true }
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Handles a [KeyCode.CAPS_LOCK] event.
     */
    private fun handleCapsLock() {
        activeState.inputShiftState = InputShiftState.CAPS_LOCK
    }

    /**
     * Handles a [KeyCode.SHIFT] cancel event.
     */
    private fun handleShiftCancel() {
        activeState.inputShiftState = InputShiftState.UNSHIFTED
    }

    /**
     * Handles a hardware [KeyEvent.KEYCODE_SPACE] event. Same as [handleSpace],
     * but skips handling changing to characters keyboard and double space periods.
     */
    private fun handleHardwareKeyboardSpace() {
        val standaloneCapitalization = pendingStandaloneCapitalization()
        val candidate = endOfWord()
        if (candidate == null) {
            applyStandaloneCapitalization(standaloneCapitalization)
        }
        // Skip handling changing to characters keyboard and double space periods
        // TODO: this is whether we commit space after selecting candidate. Should be determined by SuggestionProvider
        if (!subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace &&
                candidate != null) { /* Do nothing */ } else {
            typeText(KeyCode.SPACE.toChar().toString())
        }
        applyPendingRevision() // keyboards phase 6
    }

    /**
     * The word that just ended together with the capital form its language insists on, or null when
     * there is nothing to do (issue #333).
     *
     * Split from [applyStandaloneCapitalization] because the two have to happen on either side of
     * [endOfWord]: the word is only readable while it is still composing, and rewriting it is only
     * safe once the correction path has declined it.
     */
    private fun pendingStandaloneCapitalization(): Pair<String, String>? {
        if (!prefs.correction.autoCapitalization.get()) return null
        if (activeState.keyVariation == KeyVariation.PASSWORD) return null
        val content = editorInstance.activeContent
        if (content.selection.isSelectionMode) return null
        val word = content.composingText
        if (word.isEmpty()) return null
        // Not a handle or a hashtag, `@i` or `#monday`, which are written as they are (keyboards phase 4a).
        val before = content.textBeforeSelection.removeSuffix(word)
        if (before.endsWith('@') || before.endsWith('#')) return null
        val capitalized = nlpManager.standaloneCapitalization(word, before) ?: return null
        if (staysAsTyped(content)) return null
        // A silent change like any other: not in a field that asked for none, and not in code, where `i` is a name.
        if (!editorInstance.activeInfo.mayChangeUnasked(before)) return null
        return word to capitalized
    }

    /**
     * Writes the capital form over the word it belongs to, and arms the same one-keystroke undo every
     * other silent correction gets (issue #295): a backspace right after puts the typed spelling back,
     * which is the escape hatch for the rare place where the lowercase form was meant.
     *
     * Only reached at a space or a line break. A word ended by a full stop is deliberately left alone — "i.e."
     * would otherwise become "I.e." with no way to notice in time, and the pronoun is followed by a
     * space almost every time it is written, because a verb follows it.
     */
    private fun applyStandaloneCapitalization(pending: Pair<String, String>?) {
        val (word, capitalized) = pending ?: return
        // The editor has to still end in the word that was read before the boundary; if anything moved
        // in between, the safe thing is to leave the text exactly as the user left it.
        val content = editorInstance.activeContent
        if (!content.textBeforeSelection.endsWith(word)) return
        val start = if (content.offset >= 0 && content.selection.isValid) content.selection.start - word.length else -1
        // Read from the editor and written so that the cached content keeps up (keyboards phase 6): `i` to `I` moves
        // no cursor, and the cache would keep `i` for every word read after it, a revision's among them.
        val before = editorInstance.textBeforeCursorFromEditor(word.length + READ_BACK_SLACK) ?: return
        if (!before.endsAsWritten(word)) return
        if (!editorInstance.replaceBeforeCursorChecked(before, word.length, capitalized)) return
        pendingAutoCorrection = AutoCorrection(
            inserted = capitalized,
            replaced = word,
            change = SilentChange.CAPITAL,
            start = start,
        )
        lastWordCorrection = pendingAutoCorrection
    }

    /** Space on a layer of signs brings the letters back, for the next word. */
    private fun showLettersAfterSpace() {
        if (prefs.keyboard.spaceBarSwitchesToCharacters.get()) {
            when (activeState.keyboardMode) {
                KeyboardMode.NUMERIC_ADVANCED,
                KeyboardMode.SYMBOLS,
                KeyboardMode.SYMBOLS2 -> {
                    activeState.keyboardMode = KeyboardMode.CHARACTERS
                }
                else -> { /* Do nothing */ }
            }
        }
    }

    /**
     * Handles a [KeyCode.SPACE] event. Also handles the auto-correction of two space taps if
     * enabled by the user.
     */
    private fun handleSpace(data: KeyData) {
        // Before the auto-commit candidate: otherwise autocorrect replaces the shortcut with a "better"
        // word and there is nothing left to recognise (issue #283).
        if (expandSnippet(KeyCode.SPACE.toChar().toString())) return
        // Read while the word is still composing; applied below, once the correction path has had its
        // say and declined (issue #333).
        val standaloneCapitalization = pendingStandaloneCapitalization()
        val candidate = endOfWord()
        if (candidate == null) {
            applyStandaloneCapitalization(standaloneCapitalization)
        }
        showLettersAfterSpace()
        if (prefs.correction.doubleSpacePeriod.get()) {
            if (inputEventDispatcher.isConsecutiveUp(data)) {
                // Both halves from the active language's punctuation rule (issue #333): the set that
                // says a sentence is already finished, and the character that finishes one.
                val terminators = nlpManager.getActivePunctuationRule().symbolsTerminatingSentence
                val text = editorInstance.run { activeContent.getTextBeforeCursor(2) }
                if (DoubleSpace.triggersOn(text, terminators) &&
                    // Two spaces in code are two spaces.
                    editorInstance.activeInfo.mayActOnDoubleSpace(editorInstance.activeContent.textBeforeSelection)
                ) {
                    val replacement = DoubleSpace.replacementFor(prefs.correction.doubleSpaceAction.get(), terminators)
                    revisions.secondSpace(replacement, editorInstance.activeContent.selection.end)
                    editorInstance.deleteBackwards(OperationUnit.CHARACTERS)
                    typeText(replacement)
                    applyPendingRevision()
                    return
                }
            }
        }
        // TODO: this is whether we commit space after selecting candidate. Should be determined by SuggestionProvider
        if (!subtypeManager.activeSubtype.primaryLocale.supportsAutoSpace &&
                candidate != null) { /* Do nothing */ } else {
            typeText(KeyCode.SPACE.toChar().toString())
        }
        // The word before the one this Space ended, revised now that the space stands (keyboards phase 6).
        applyPendingRevision()
    }

    /**
     * Handles a [KeyCode.TOGGLE_NUMBER_ROW] event: folds the digit row away or brings it back
     * (issue #333).
     *
     * Writes to whichever level currently decides, because that is the only version of this button
     * that always does something. The row is a global preference that a subtype may overrule in either
     * direction (issue #315, see LayoutManager) — so with an overruling subtype active, flipping the
     * global setting would leave the keyboard looking exactly as it did, and the button would appear
     * broken. Clearing the subtype's choice instead would work, but silently throws away a decision the
     * user made per language; changing that same decision does not.
     */
    private suspend fun handleToggleNumberRow() {
        val subtype = subtypeManager.activeSubtype
        val override = subtype.numberRow
        if (override != null) {
            subtypeManager.modifySubtypeWithSameId(subtype.copy(numberRow = !override))
        } else {
            prefs.keyboard.numberRow.set(!prefs.keyboard.numberRow.get())
        }
    }

    /** Clear both the app and the translate bar before either can show results from the old session. */
    internal fun setIncognitoMode(enabled: Boolean) {
        if (enabled == activeState.isIncognitoMode) return
        // Finish the old field's undo under its original privacy rules.
        letGoOfCorrections()
        recentCorrections.clear()
        barTyping.forget()
        fieldCandidatesFor = null
        heldFieldText = null
        nlpManager.endFieldUndos()
        activeState.isIncognitoMode = enabled
        nlpManager.privacyChanged()
    }

    private suspend fun handleToggleIncognitoMode() {
        prefs.suggestion.forceIncognitoModeFromDynamic.set(!prefs.suggestion.forceIncognitoModeFromDynamic.get())
        val newState = !activeState.isIncognitoMode
        setIncognitoMode(newState)
        resetSuggestions(editorInstance.activeContent)
        lastToastReference.get()?.cancel()
        lastToastReference = WeakReference(
            if (newState) {
                appContext.showLongToast(
                    R.string.incognito_mode__toast_after_enabled,
                    "app_name" to appContext.getString(R.string.floris_app_name),
                )
            } else {
                appContext.showLongToast(
                    R.string.incognito_mode__toast_after_disabled,
                    "app_name" to appContext.getString(R.string.floris_app_name),
                )
            }
        )
    }

    /**
     * Handles a [KeyCode.KANA_SWITCHER] event
     */
    private fun handleKanaSwitch() {
        activeState.batchEdit {
            it.isKanaKata = !it.isKanaKata
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_HIRA] event
     */
    private fun handleKanaHira() {
        activeState.batchEdit {
            it.isKanaKata = false
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_KATA] event
     */
    private fun handleKanaKata() {
        activeState.batchEdit {
            it.isKanaKata = true
            it.isCharHalfWidth = false
        }
    }

    /**
     * Handles a [KeyCode.KANA_HALF_KATA] event
     */
    private fun handleKanaHalfKata() {
        activeState.batchEdit {
            it.isKanaKata = true
            it.isCharHalfWidth = true
        }
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthSwitch() {
        activeState.isCharHalfWidth = !activeState.isCharHalfWidth
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthFull() {
        activeState.isCharHalfWidth = false
    }

    /**
     * Handles a [KeyCode.CHAR_WIDTH_SWITCHER] event
     */
    private fun handleCharWidthHalf() {
        activeState.isCharHalfWidth = true
    }

    /**
     * Opens the in-keyboard emoji search (issue #110): switches to the text keyboard so the user can type
     * a query using their own selected layout, while the search panel is shown above the Smartbar.
     */
    fun activateEmojiSearch() {
        closeTranslate()
        activeState.imeUiMode = ImeUiMode.TEXT
        startField(emojiSearchQuery)
    }

    /**
     * Opens or closes the translate bar (issue #424), which sits above the Smartbar like a search and
     * leaves the layout below for typing. Only one thing can take the keys at a time, so any open search
     * is closed first — the order in [onInputKeyUp] would otherwise decide silently which one gets them.
     */
    fun toggleTranslate() {
        glideSession++
        if (translateQuery.value != null) {
            closeTranslate()
            return
        }
        closeEmojiSearch(returnToMedia = false)
        closeGifSearch(returnToPanel = false)
        closeStickerSearch(returnToPanel = false)
        closeClipboardSearch(returnToPanel = false)
        activeState.imeUiMode = ImeUiMode.TEXT
        translateBar.open()
        reevaluateInputShiftState()
    }

    /** Closes the translate bar; [finish] = false when the field it wrote into is already gone. */
    fun closeTranslate(finish: Boolean = true) {
        if (translateQuery.value == null) return
        translateBar.close(finish)
        barTyping.forget()
        reevaluateInputShiftState()
    }

    /** What the active language makes of the letters before the cursor and the next one: `ㅎ`, `ㅏ`, `ㄴ` are `한`. */
    private val composer: Composer
        get() = resources.composers.value[subtypeManager.activeSubtype.composer] ?: Appender

    /**
     * Folds a keystroke into the keyboard's own field that has the keys (issue #424) instead of letting
     * it reach the app. Returns `true` when the key was consumed.
     *
     * One handler for all five fields, so the cursor, a marked stretch, the Backspace swipe and the
     * space-bar glide behave the same in each. Paste and Select all act on the field too (issue #433).
     * They differ in three keys:
     * - **Enter** — the translate bar breaks the line in its own text where the app's Enter would only
     *   break the line, and elsewhere finishes its translation and then does the app's own Enter (in a
     *   search field that searches); the GIF search runs its search; the other searches swallow it,
     *   because their results are already filtered and a newline would land in the app.
     * - **Backspace on an empty field** — a search closes, a common "back out" gesture; the translate bar
     *   lets it through to the app, where the last translation stands.
     * - **Space** autocorrects only in the translate bar: the searches match emoji names, file names and
     *   clip text literally, where a correction would search for something else.
     */
    private fun handleFieldKey(data: KeyData): Boolean {
        val field = activeInternalField() ?: return false
        val current = fieldText(field) ?: return false
        val translating = field == InternalField.TRANSLATE
        if ((data.code == KeyCode.DELETE || data.code == KeyCode.DELETE_WORD) && current.selection != null) {
            deleteFieldSelection()
            reevaluateInputShiftState()
            return true
        }
        when (data.code) {
            KeyCode.SPACE -> {
                setFieldText(
                    field,
                    if (translating) barTyping.space(current, doubleSpaceInBar(data, current)) else current.insert(" "),
                )
                if (translating) showLettersAfterSpace()
            }
            // The key-press variant is for the app's field; in one of ours it is simply Enter.
            KeyCode.ENTER, KeyCode.ENTER_KEY_PRESS -> {
                when {
                    field == InternalField.TRANSLATE && translateKeepsLineBreaks() -> {
                        setFieldText(field, barTyping.breakLine(current))
                        reevaluateInputShiftState()
                    }
                    field == InternalField.TRANSLATE -> {
                        translateBar.submit { performTranslateEnter() }
                        reevaluateInputShiftState()
                    }
                    field == InternalField.GIF_SEARCH -> submitGifSearch(current.text)
                    else -> Unit
                }
                return true
            }
            KeyCode.CLIPBOARD_PASTE -> {
                pasteIntoField()
                return true
            }
            KeyCode.CLIPBOARD_SELECT_ALL -> {
                // A toggle, as it is in the app (issue #152): everything marked, or nothing.
                barTyping.cursorMoved()
                setFieldText(field, if (current.selection != null) FieldText(current.text, current.cursor) else current.selectAll())
                return true
            }
            KeyCode.UNDO, KeyCode.REDO -> {
                // Both act on the app's text, where the bar's translation stands, so the keys go back to the
                // app first, as after a tap into it; a tap on the bar starts a new translation (issue #433).
                if (translating) translateBar.unfocus()
                return false
            }
            KeyCode.DELETE, KeyCode.DELETE_WORD -> {
                if (current.text.isEmpty()) {
                    if (translating) return false
                    closeSearch(field)
                    return true
                }
                if (translating) {
                    setFieldText(field, barTyping.delete(current, byWord = data.code == KeyCode.DELETE_WORD))
                    reevaluateInputShiftState()
                    return true
                }
                if (current.cursor == 0) return true
                val from = if (data.code == KeyCode.DELETE) {
                    current.text.offsetByCodePoints(current.cursor, -1)
                } else {
                    current.text.substring(0, current.cursor).trimEnd().dropLastWhile { !it.isWhitespace() }.length
                }
                setFieldText(field, FieldText(current.text.removeRange(from, current.cursor), from))
            }
            else -> {
                val text = data.asString(isForDisplay = false)
                if (!keyProducesSearchText(data.type, text)) {
                    barTyping.otherKey()
                    return false
                }
                setFieldText(field, if (translating) barTyping.type(current, text) else current.compose(text, composer))
            }
        }
        reevaluateInputShiftState()
        return true
    }

    /** What two taps of Space write in the translate bar, which reads [current], if [data] is the second of them. */
    private fun doubleSpaceInBar(data: KeyData, current: FieldText): String? {
        if (!prefs.correction.doubleSpacePeriod.get() || !inputEventDispatcher.isConsecutiveUp(data)) return null
        if (looksLikeCode(current.text.substring(0, current.cursor))) return null
        val terminators = nlpManager.getActivePunctuationRule().symbolsTerminatingSentence
        return DoubleSpace.replacementFor(prefs.correction.doubleSpaceAction.get(), terminators)
    }

    /** Leaves a search for the panel it was opened from — what a Backspace on an empty one means. */
    private fun closeSearch(field: InternalField) {
        when (field) {
            InternalField.EMOJI_SEARCH -> closeEmojiSearch()
            InternalField.GIF_SEARCH -> closeGifSearch()
            InternalField.STICKER_SEARCH -> closeStickerSearch()
            InternalField.CLIPBOARD_SEARCH -> closeClipboardSearch()
            InternalField.TRANSLATE -> closeTranslate()
        }
    }

    private fun deleteFieldSelection() {
        val field = activeInternalField() ?: return
        val current = fieldText(field) ?: return
        val range = current.selection ?: return
        if (field == InternalField.TRANSLATE) {
            pendingUndo.onDelete()
            setFieldText(field, barTyping.delete(current))
        } else {
            setFieldText(field, FieldText(current.text.removeRange(range.first, range.last), range.first))
        }
    }

    /**
     * The Backspace swipe while one of the keyboard's own fields has the keys: marks [units] characters
     * or words before the cursor ([forward]: after it, with Shift held), the way the same swipe marks
     * them in the app's field.
     */
    fun selectInField(units: Int, words: Boolean, forward: Boolean) {
        val field = activeInternalField() ?: return
        val current = fieldText(field) ?: return
        if (units <= 0) {
            fieldSelection.value = null
            return
        }
        var edge = current.cursor
        repeat(units) {
            edge = if (forward) nextFieldBoundary(current.text, edge, words) else previousFieldBoundary(current.text, edge, words)
        }
        fieldSelection.value = if (edge == current.cursor) null else minOf(edge, current.cursor)..maxOf(edge, current.cursor)
    }

    /** Releasing a delete swipe: what it marked goes. */
    fun finishFieldSwipeDelete() {
        if (fieldSelection.value != null) deleteFieldSelection()
        reevaluateInputShiftState()
    }

    private fun previousFieldBoundary(text: String, from: Int, words: Boolean): Int {
        if (from <= 0) return 0
        if (!words) return text.offsetByCodePoints(from, -1)
        var i = from
        while (i > 0 && text[i - 1].isWhitespace()) i--
        while (i > 0 && !text[i - 1].isWhitespace()) i--
        return i
    }

    private fun nextFieldBoundary(text: String, from: Int, words: Boolean): Int {
        if (from >= text.length) return text.length
        if (!words) return text.offsetByCodePoints(from, 1)
        var i = from
        while (i < text.length && text[i].isWhitespace()) i++
        while (i < text.length && !text[i].isWhitespace()) i++
        return i
    }

    /**
     * Moves the field's cursor for an arrow key or a space-bar glide. Up and down have no lines to move
     * between in a one-line field, so they go to the start and the end, like Home and End.
     */
    private fun moveFieldCursor(code: Int, count: Int) {
        val field = activeInternalField() ?: return
        val current = fieldText(field) ?: return
        var cursor = current.cursor
        when (code) {
            KeyCode.ARROW_LEFT -> repeat(count) { if (cursor > 0) cursor = current.text.offsetByCodePoints(cursor, -1) }
            KeyCode.ARROW_RIGHT -> repeat(count) { if (cursor < current.text.length) cursor = current.text.offsetByCodePoints(cursor, 1) }
            KeyCode.ARROW_UP, KeyCode.MOVE_START_OF_LINE, KeyCode.MOVE_START_OF_PAGE -> cursor = 0
            KeyCode.ARROW_DOWN, KeyCode.MOVE_END_OF_LINE, KeyCode.MOVE_END_OF_PAGE -> cursor = current.text.length
        }
        barTyping.cursorMoved()
        setFieldText(field, FieldText(current.text, cursor))
        reevaluateInputShiftState()
    }

    /**
     * The app's field was tapped. The translate bar hands the keys back to it and stays open, as in
     * Gboard (issue #424) — its translation stands in that field and the user may want to go on with it.
     * A search closes instead (issue #394): it has nothing standing in the app, and a search left open
     * while the app's cursor blinks again is a field that looks like it has the keys and has not — so the
     * user typed into the search believing they were typing into the chat.
     */
    fun onEditorClicked() {
        glideSession++
        if (translateQuery.value == null && activeInternalField() == null) return
        if (translateQuery.value != null) {
            translateBar.unfocus()
        } else {
            closeSearchesForApp()
        }
        reevaluateInputShiftState()
    }

    /**
     * The app reported a new selection. With the translate bar open, [TranslateBarController] decides
     * what it means. With a search open, a cursor the keyboard did not move is the user tapping or
     * dragging in the app's field — the other half of [onEditorClicked], for apps that don't report the
     * tap itself — and closes the search the same way.
     */
    fun onAppSelectionChanged(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int) {
        letGoOfCorrectionsLeftBehind(oldStart, newStart, newEnd)
        if (newStart == 0 && newEnd == 0) {
            noteFieldAfterLineBreak()
            // Sent, by a button of the app's for one: what is written next at the same place is another text.
            if (!recentCorrections.isEmpty && editorInstance.readsEmpty()) recentCorrections.emptied()
        }
        if (translateQuery.value != null) {
            translateBar.onSelectionChanged(oldStart, oldEnd, newStart, newEnd)
            return
        }
        if (activeInternalField() == null) return
        if (oldStart == newStart && oldEnd == newEnd) return
        if (SystemClock.uptimeMillis() < searchOwnEditUntil) return
        closeSearchesForApp()
    }

    /**
     * Until when a moving app cursor is the keyboard's own doing: an emoji picked from the search goes
     * into the app while the search stays open, and the cursor it moves must not close the search.
     */
    private var searchOwnEditUntil = 0L

    /** Writes [text] into the app from an open search — an emoji picked from its results (issue #394). */
    fun commitFromSearch(text: String) {
        searchOwnEditUntil = SystemClock.uptimeMillis() + TranslateBarController.OWN_EDIT_WINDOW_MS
        typeText(text)
    }

    /** Closes whichever search is open and leaves the keyboard to the app — not the panel it came from. */
    private fun closeSearchesForApp() {
        closeEmojiSearch(returnToMedia = false)
        closeGifSearch(returnToPanel = false)
        closeStickerSearch(returnToPanel = false)
        closeClipboardSearch(returnToPanel = false)
    }

    /**
     * The app's Enter after a translation was written: the field's action (send, search, done) or a line
     * break, as [handleEnter] decides it — minus word learning and snippet expansion, which would act on
     * the translated text as if the user had typed it.
     */
    private fun performTranslateEnter() {
        val info = editorInstance.activeInfo
        if (info.imeOptions.flagNoEnterAction || info.inputAttributes.flagTextMultiLine && inputEventDispatcher.isPressed(KeyCode.SHIFT)) {
            editorInstance.performEnter()
            return
        }
        when (val action = info.imeOptions.action) {
            ImeOptions.Action.DONE,
            ImeOptions.Action.GO,
            ImeOptions.Action.NEXT,
            ImeOptions.Action.PREVIOUS,
            ImeOptions.Action.SEARCH,
            ImeOptions.Action.SEND -> editorInstance.performEnterAction(action)
            else -> editorInstance.performEnter()
        }
    }

    /**
     * Closes the emoji search. When [returnToMedia] is set the user is taken back to the emoji palette,
     * which is the natural "back" destination since search is launched from there.
     */
    fun closeEmojiSearch(returnToMedia: Boolean = true) {
        if (emojiSearchQuery.value == null) return
        emojiSearchQuery.value = null
        if (returnToMedia) activeState.imeUiMode = ImeUiMode.MEDIA
    }

    /** Empties the emoji query without leaving the search — the ✕ inside the search bar. */
    fun clearEmojiSearch() {
        if (emojiSearchQuery.value == null) return
        startField(emojiSearchQuery)
    }

    /** Empties the GIF query without leaving the search — the ✕ inside the search bar. */
    fun clearGifSearch() {
        if (gifSearchQuery.value == null) return
        startField(gifSearchQuery)
    }

    /** Empties the sticker query without leaving the search — the ✕ inside the search bar. */
    fun clearStickerSearch() {
        if (stickerSearchQuery.value == null) return
        startField(stickerSearchQuery)
    }

    /** Empties the clipboard query without leaving the search — the ✕ inside the search bar. */
    fun clearClipboardSearch() {
        if (clipboardSearchQuery.value == null) return
        startField(clipboardSearchQuery)
    }

    /** Starts a clipboard search: shows the text keyboard so the user can type what to look for. */
    fun activateClipboardSearch() {
        closeTranslate()
        activeState.imeUiMode = ImeUiMode.TEXT
        startField(clipboardSearchQuery)
    }

    /**
     * Closes the clipboard search. [returnToPanel] separates backing out — which belongs back in the
     * panel the search was opened from — from having just pasted a clip, after which the keyboard is
     * where the user wants to be, because what follows a paste is usually more writing.
     */
    fun closeClipboardSearch(returnToPanel: Boolean = true) {
        if (clipboardSearchQuery.value == null) return
        clipboardSearchQuery.value = null
        if (returnToPanel) activeState.imeUiMode = ImeUiMode.CLIPBOARD
    }

    /** Starts a sticker search: shows the text keyboard so the user can type a file name. */
    fun activateStickerSearch() {
        closeTranslate()
        activeState.imeUiMode = ImeUiMode.TEXT
        startField(stickerSearchQuery)
    }

    /**
     * Closes the sticker search. [returnToPanel] is what separates backing out — which belongs back in
     * the panel the search was opened from — from having just inserted a sticker, after which the
     * keyboard is where the user wants to be.
     */
    fun closeStickerSearch(returnToPanel: Boolean = true) {
        if (stickerSearchQuery.value == null) return
        stickerSearchQuery.value = null
        if (returnToPanel) activeState.imeUiMode = ImeUiMode.STICKER
    }

    /** Starts a GIF search: shows the text keyboard so the user can type the query. */
    fun activateGifSearch() {
        closeTranslate()
        activeState.imeUiMode = ImeUiMode.TEXT
        startField(gifSearchQuery)
    }

    /**
     * Commits the typed GIF query (on Enter or the search button): hides the keyboard and switches the
     * full GifPanel to its results view for [query]. A blank query returns to the panel's home view.
     */
    fun submitGifSearch(query: String) {
        val q = query.trim()
        gifSearchQuery.value = null
        gifSearchSubmit.value = q.ifBlank { null }
        activeState.imeUiMode = ImeUiMode.GIF
    }

    /**
     * Closes the GIF search. When [returnToPanel] is set the user is taken back to the GIF panel, which is
     * the natural "back" destination since search is launched from there.
     */
    fun closeGifSearch(returnToPanel: Boolean = true) {
        if (gifSearchQuery.value == null) return
        gifSearchQuery.value = null
        if (returnToPanel) activeState.imeUiMode = ImeUiMode.GIF
    }

    override fun onInputKeyDown(data: KeyData) {
        val windowController = FlorisImeService.windowControllerOrNull()
        windowController?.editor?.disableIfNoGestureInProgress()
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.begin()
            }
            KeyCode.SHIFT -> handleShiftDown(data)
        }
    }

    override fun onInputKeyUp(data: KeyData) = activeState.batchEdit {
        if (data.code != KeyCode.SHIFT) glideSession++
        // A correction taken back on the previous key counts only now that this one shows the word stayed:
        // another delete drops it, any other key confirms it (keyboards phase 4b).
        pendingUndo.onKey(data.code)?.let(::confirmUndo)
        // Both undos last exactly one keystroke: anything but a plain backspace lets them go, and the
        // expansion and the correction re-arm themselves further down (issues #283, #295).
        val correctionAtLastKey = pendingAutoCorrection
        lineBreakSends.movedOn()
        when (data.code) {
            KeyCode.ENTER, KeyCode.ENTER_KEY_PRESS, KeyCode.DELETE -> noteLineStep()
            in KeyCode.Spec.CHARACTERS -> noteWriting()
        }
        if (data.code != KeyCode.DELETE) {
            pendingExpansion = null
            pendingAutoCorrection = null
            isRevisionAtLastKey = false
        }
        val windowController = FlorisImeService.windowControllerOrNull() ?: return@batchEdit
        // The keyboard's own fields (issue #424) — only one is ever open, and it takes the key first.
        if (handleFieldKey(data)) {
            return@batchEdit
        }
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.end()
                handleArrow(data.code)
            }
            KeyCode.CAPS_LOCK -> handleCapsLock()
            KeyCode.CHAR_WIDTH_SWITCHER -> handleCharWidthSwitch()
            KeyCode.CHAR_WIDTH_FULL -> handleCharWidthFull()
            KeyCode.CHAR_WIDTH_HALF -> handleCharWidthHalf()
            KeyCode.CLIPBOARD_CUT -> editorInstance.performClipboardCut()
            KeyCode.CLIPBOARD_COPY -> editorInstance.performClipboardCopy()
            KeyCode.CLIPBOARD_PASTE -> typing { editorInstance.performClipboardPaste() }
            KeyCode.CLIPBOARD_SELECT -> handleClipboardSelect()
            KeyCode.CLIPBOARD_SELECT_ALL -> {
                // Toggle (issue #152): select all when nothing is selected, otherwise clear the selection.
                if (editorInstance.activeContent.selection.isSelectionMode) {
                    editorInstance.performClipboardDeselect()
                } else {
                    editorInstance.performClipboardSelectAll()
                }
            }
            KeyCode.CLIPBOARD_CLEAR_HISTORY -> clipboardManager.clearHistory()
            KeyCode.CLIPBOARD_CLEAR_FULL_HISTORY -> clipboardManager.clearFullHistory()
            KeyCode.CLIPBOARD_CLEAR_PRIMARY_CLIP -> {
                if (prefs.clipboard.clearPrimaryClipAffectsHistoryIfUnpinned.get()) {
                    clipboardManager.primaryClip?.let { clipboardManager.deleteClip(it, onlyIfUnpinned = true) }
                }
                clipboardManager.updatePrimaryClip(null)
                appContext.showShortToastSync(R.string.clipboard__cleared_primary_clip)
            }
            KeyCode.TOGGLE_FLOATING_WINDOW -> windowController.actions.toggleFloatingWindow()
            KeyCode.TOGGLE_COMPACT_LAYOUT -> windowController.actions.toggleCompactLayout()
            KeyCode.SPLIT_LAYOUT -> windowController.actions.toggleSplitLayout()
            KeyCode.COMPACT_LAYOUT_TO_LEFT -> windowController.actions.compactLayoutToLeft()
            KeyCode.COMPACT_LAYOUT_TO_RIGHT -> windowController.actions.compactLayoutToRight()
            KeyCode.TOGGLE_RESIZE_MODE -> windowController.editor.toggleEnabled()
            KeyCode.DELETE -> {
                handleBackwardDelete(OperationUnit.CHARACTERS)
                updateShiftAfterEdit()
            }
            KeyCode.DELETE_WORD -> handleBackwardDelete(OperationUnit.WORDS)
            KeyCode.ENTER -> {
                handleEnter()
                updateShiftAfterEdit()
            }
            KeyCode.ENTER_KEY_PRESS -> {
                if (prefs.keyboard.enterSendsKeyPress.get()) handleEnterLineBreak() else handleEnterKeyPress()
                updateShiftAfterEdit()
            }
            KeyCode.FORWARD_DELETE -> handleForwardDelete(OperationUnit.CHARACTERS)
            KeyCode.FORWARD_DELETE_WORD -> handleForwardDelete(OperationUnit.WORDS)
            KeyCode.IME_SHOW_UI -> FlorisImeService.showUi()
            KeyCode.IME_HIDE_UI -> FlorisImeService.hideUi()
            KeyCode.IME_PREV_SUBTYPE -> subtypeManager.switchToPrevSubtype()
            KeyCode.IME_NEXT_SUBTYPE -> subtypeManager.switchToNextSubtype()
            KeyCode.IME_UI_MODE_TEXT -> {
                closeEmojiSearch(returnToMedia = false)
                activeState.imeUiMode = ImeUiMode.TEXT
            }
            KeyCode.IME_UI_MODE_MEDIA -> {
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.MEDIA
            }
            KeyCode.IME_UI_MODE_CLIPBOARD -> {
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.CLIPBOARD
            }
            // Opens the KLIPY GIF search panel (its own ImeUiMode, like the media/history panels); resets
            // any previous search so it opens on the home view (recent GIFs + trending).
            KeyCode.IME_UI_MODE_GIF -> {
                closeInternalFields()
                gifSearchSubmit.value = null
                activeState.imeUiMode = ImeUiMode.GIF
            }
            // Opens the local sticker panel (issue #280) — the user's own folder, no network involved.
            KeyCode.IME_UI_MODE_STICKER -> {
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.STICKER
            }
            // Opens the text editing panel (issue #386). The keys on it send the very codes handled in
            // this `when`, so the panel adds a surface and no second implementation of anything.
            KeyCode.IME_UI_MODE_EDITING -> {
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.EDITING
            }
            // Opens the scan panel (issue #390). Nothing is captured here — the panel is the surface that
            // asks for a photo, so that opening it from an old session shows what was already recognised
            // instead of firing the camera at whoever only wanted to look.
            KeyCode.IME_UI_MODE_SCAN -> {
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.SCAN
            }
            // The translate bar (issue #424). A toggle: the button stays in the Smartbar below the bar.
            KeyCode.TRANSLATE -> toggleTranslate()
            KeyCode.IME_UI_MODE_DICTATE -> dev.patrickgold.florisboard.dictate.DictateController.onMicClick(appContext)
            KeyCode.DICTATE_LIVE_PROMPT -> dev.patrickgold.florisboard.dictate.DictateController.startLivePrompt(appContext)
            KeyCode.DICTATE_PROMPTS -> {
                closeInternalFields()
                dev.patrickgold.florisboard.dictate.DictateController.refreshPrompts(appContext)
                activeState.imeUiMode = ImeUiMode.DICTATE
            }
            // Repurposed for the transcription history panel (issue #140): opens the browsable list of
            // recent dictations to quickly re-insert or re-transcribe, superseding the one-shot reinsert.
            KeyCode.DICTATE_REINSERT -> {
                // Every panel opener closes the keyboard's own fields (issue #424): the Smartbar stays up
                // while one is open now, so its buttons can be pressed from a search or the translate bar.
                closeInternalFields()
                activeState.imeUiMode = ImeUiMode.HISTORY
            }
            // The transcription provider picker (issue #431): a sheet over the keys, like the keyboard
            // language picker it is modelled on, so the field keeps its focus and the panel underneath stays.
            KeyCode.DICTATE_SWITCH_PROVIDER -> {
                activeState.isTranscriptionProviderSelectionVisible = true
            }
            // Keys that are there to be looked at, not pressed: the अ key wearing the pending consonant
            // (issue #315). The consonant is already in the text, so writing anything would double it —
            // and without this branch the fallthrough below would try to encode a negative code point.
            KeyCode.PREVIEW_ONLY,
            KeyCode.NOOP -> { /* nothing to do */ }
            KeyCode.KANA_SWITCHER -> handleKanaSwitch()
            KeyCode.KANA_HIRA -> handleKanaHira()
            KeyCode.KANA_KATA -> handleKanaKata()
            KeyCode.KANA_HALF_KATA -> handleKanaHalfKata()
            KeyCode.LANGUAGE_SWITCH -> handleLanguageSwitch()
            KeyCode.REDO -> editorInstance.performRedo()
            KeyCode.SETTINGS -> FlorisImeService.launchSettings()
            KeyCode.SHIFT -> handleShiftUp(data)
            KeyCode.SPACE -> {
                handleSpace(data)
                updateShiftAfterEdit()
            }
            KeyCode.SYSTEM_INPUT_METHOD_PICKER -> InputMethodUtils.showImePicker(appContext)
            KeyCode.SHOW_SUBTYPE_PICKER -> {
                appContext.keyboardManager.value.activeState.isSubtypeSelectionVisible = true
            }
            KeyCode.SYSTEM_PREV_INPUT_METHOD -> FlorisImeService.switchToPrevInputMethod()
            KeyCode.SYSTEM_NEXT_INPUT_METHOD -> FlorisImeService.switchToNextInputMethod()
            KeyCode.TOGGLE_SMARTBAR_VISIBILITY -> scope.launch {
                prefs.smartbar.enabled.let { it.set(!it.get()) }
            }
            KeyCode.TOGGLE_ACTIONS_OVERFLOW -> {
                // The grid takes the place of the keys, which a field would be left without.
                if (!activeState.isActionsOverflowVisible) closeInternalFields()
                activeState.isActionsOverflowVisible = !activeState.isActionsOverflowVisible
            }
            KeyCode.TOGGLE_ACTIONS_EDITOR -> {
                activeState.isActionsEditorVisible = !activeState.isActionsEditorVisible
            }
            KeyCode.TOGGLE_INCOGNITO_MODE -> scope.launch(Dispatchers.Main.immediate) { handleToggleIncognitoMode() }
            KeyCode.TOGGLE_NUMBER_ROW -> scope.launch { handleToggleNumberRow() }
            KeyCode.UNDO -> editorInstance.performUndo()
            KeyCode.VIEW_CHARACTERS -> activeState.keyboardMode = KeyboardMode.CHARACTERS
            KeyCode.VIEW_NUMERIC -> activeState.keyboardMode = KeyboardMode.NUMERIC
            KeyCode.VIEW_NUMERIC_ADVANCED -> activeState.keyboardMode = KeyboardMode.NUMERIC_ADVANCED
            KeyCode.VIEW_PHONE -> activeState.keyboardMode = KeyboardMode.PHONE
            KeyCode.VIEW_PHONE2 -> activeState.keyboardMode = KeyboardMode.PHONE2
            KeyCode.VIEW_SYMBOLS -> activeState.keyboardMode = KeyboardMode.SYMBOLS
            KeyCode.VIEW_SYMBOLS2 -> activeState.keyboardMode = KeyboardMode.SYMBOLS2
            else -> {
                if (activeState.imeUiMode == ImeUiMode.MEDIA) {
                    // An emoji ends the word as a space does, with all that belongs to it.
                    val corrected = endOfWord(atSpace = false) != null
                    typeText(data.asString(isForDisplay = false))
                    if (corrected) noteEnding()
                    applyPendingRevision()
                    return@batchEdit
                }
                when (activeState.keyboardMode) {
                    KeyboardMode.NUMERIC,
                    KeyboardMode.NUMERIC_ADVANCED,
                    KeyboardMode.PHONE,
                    KeyboardMode.PHONE2 -> when (data.type) {
                        KeyType.CHARACTER,
                        KeyType.NUMERIC -> {
                            typeText(data.asString(isForDisplay = false))
                        }
                        else -> when (data.code) {
                            KeyCode.PHONE_PAUSE,
                            KeyCode.PHONE_WAIT -> {
                                typeText(data.asString(isForDisplay = false))
                            }
                        }
                    }
                    else -> when (data.type) {
                        KeyType.CHARACTER, KeyType.NUMERIC ->{
                            val text = data.asString(isForDisplay = false)
                            val codePoint = UCharacter.codePointAt(text, 0)
                            when {
                                UCharacter.isUAlphabetic(codePoint) -> {
                                    putBackInsideName(correctionAtLastKey, text)
                                    putBackInsideAddress(text)
                                    recordTap(text)
                                    typing { editorInstance.commitChar(text) }
                                }
                                // A digit does not end the word it is written into. Unicode's word rules
                                // keep `top1` in one piece (UAX#29 WB9/WB10) and so does the composing
                                // region built from them, so treating a digit as a boundary made the two
                                // halves of the keyboard disagree about where the word ends — and the
                                // half that ends it too early hands the other one's work in.
                                //
                                // That is how `top10` became `Top 1` (issue #311): "Top" is a German noun
                                // waiting in the strip while `top` is composed, the first digit collected
                                // that correction as if the word were finished, and the phantom space that
                                // follows every committed candidate put a space after it. Nothing about
                                // the digit was wrong; the word simply was not over.
                                //
                                // A digit used to throw the whole trace away, on the reasoning that a
                                // trace which no longer matches the word cannot decode it anyway. That
                                // was true when the trace was one thing; since issue #318 split the
                                // *characters* from the *coordinates* it is only half true, and the half
                                // it got wrong is the one that decides whether a word may be learned.
                                // Dropping the record meant `wasFullyTyped("prateek99")` answered no, so
                                // no word carrying a digit could ever be learned — which is exactly what
                                // round 3 set out to allow. Recorded as deliberately chosen: on a layout
                                // without a number row the digit comes off the symbol layer, where a
                                // coordinate means nothing in the letter geometry the decoder reasons
                                // about (issues #242, #311, #318).
                                UCharacter.isDigit(codePoint) -> {
                                    putBackInsideName(correctionAtLastKey, text)
                                    putBackInsideAddress(text)
                                    TouchTrace.markPendingExact()
                                    recordTap(text)
                                    typing { editorInstance.commitChar(text) }
                                }
                                // A punctuation mark ends the word too, so it can expand a snippet
                                // trigger (issue #283) — and then it has already written itself.
                                else -> {
                                    val composing = editorInstance.activeContent.composingText
                                    putBackInsideAddress(text)
                                    if (nlpManager.continuesWord(composing, text[0]) ||
                                        composing.isNotEmpty() && holdsNameTogether(text)
                                    ) {
                                        // Not every separator separates. An e-mail or web address runs
                                        // through its `@`, its dots and its slashes, and the provider is
                                        // asked rather than told so that this decision and the composing
                                        // region are the same decision (issue #318). A key that writes several
                                        // characters, `@web.de` or `.com`, is asked by the first of them, as if
                                        // they were typed one by one.
                                        //
                                        // Recorded as deliberately chosen rather than as a tap: the `@`
                                        // key sits on the symbol layer, where a coordinate means nothing
                                        // in the letter geometry the decoder reasons about. The character
                                        // still has to be recorded, because the trace is what proves the
                                        // whole run was typed and not dictated (issues #242, #318).
                                        TouchTrace.markPendingExact()
                                        recordTap(text)
                                        typing { editorInstance.commitChar(text) }
                                    } else if (!expandSnippet(text)) {
                                        // Read before endOfWord lets the correction go (issue #428);
                                        // which marks may take the space is the editor's call.
                                        val spaceConfirmedCorrection =
                                            lastWordCorrection?.let { boundaryAfter(it) } == " "
                                        // Punctuation ends the word: correct it or learn it, then drop
                                        // the tap evidence (issues #242, #318).
                                        val corrected = endOfWord(text[0].takeUnless { it == ' ' }) != null
                                        typing { editorInstance.commitChar(text, spaceConfirmedCorrection) }
                                        if (corrected) noteEnding()
                                        // …and the word before it may be revised now (keyboards phase 6).
                                        applyPendingRevision()
                                    }
                                }
                            }
                        }
                        else -> {
                            flogError(LogTopic.KEY_EVENTS) { "Received unknown key: $data" }
                        }
                    }
                }
                updateShiftAfterEdit()
            }
        }
    }

    /** Sets the shift for the next key at once, as the app may report this one only after it. */
    private fun updateShiftAfterEdit() {
        editorInstance.updateCapsModeAfterEdit()
        reevaluateInputShiftState()
    }

    override fun onInputKeyCancel(data: KeyData) {
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> {
                editorInstance.massSelection.end()
            }
            KeyCode.SHIFT -> handleShiftCancel()
        }
    }

    override fun onInputKeyRepeat(data: KeyData) {
        FlorisImeService.inputFeedbackController()?.keyRepeatedAction(data)
        when (data.code) {
            KeyCode.ARROW_DOWN,
            KeyCode.ARROW_LEFT,
            KeyCode.ARROW_RIGHT,
            KeyCode.ARROW_UP,
            KeyCode.MOVE_START_OF_PAGE,
            KeyCode.MOVE_END_OF_PAGE,
            KeyCode.MOVE_START_OF_LINE,
            KeyCode.MOVE_END_OF_LINE -> handleArrow(data.code)
            else -> onInputKeyUp(data)
        }
    }

    private fun reevaluateDebugFlags() {
        val devtoolsEnabled = prefs.devtools.enabled.get()
        activeState.batchEdit {
            activeState.debugShowDragAndDropHelpers = devtoolsEnabled && prefs.devtools.showDragAndDropHelpers.get()
        }
    }

    /** A key of a hardware keyboard goes down, before the app gets it; true when it is used up here. */
    fun onHardwareKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val key = HardwareKey.of(keyCode, metaState = event?.metaState ?: 0, repeatCount = event?.repeatCount ?: 0)
        when (key) {
            HardwareKey.SHIFT -> {
                inputEventDispatcher.sendDown(TextKeyData.SHIFT)
                return true
            }
            HardwareKey.SILENT -> return false
            else -> { /* The next key, for what lasts exactly one. */ }
        }
        // As at every key on the screen ([onInputKeyUp]), also for a letter the app types: otherwise a backspace some
        // letters later would still take the correction back, and a word put back would never count as meant.
        pendingUndo.onKey(if (keyCode == KeyEvent.KEYCODE_DEL) KeyCode.DELETE else KeyCode.UNSPECIFIED)
            ?.let(::confirmUndo)
        lineBreakSends.movedOn()
        if (key == HardwareKey.ENTER || key == HardwareKey.BACKSPACE) noteLineStep() else noteWriting()
        if (key == HardwareKey.BACKSPACE && takeBackLastChange()) return true
        pendingExpansion = null
        pendingAutoCorrection = null
        isRevisionAtLastKey = false
        when (key) {
            HardwareKey.SPACE -> handleHardwareKeyboardSpace()
            HardwareKey.ENTER -> handleEnter()
            else -> {
                // The app writes the letter. Enter only corrects if the editor later reports the exact word.
                val letter = if (event != null && key == HardwareKey.APP &&
                    activeState.isComposingEnabled && activeState.keyVariation != KeyVariation.PASSWORD
                ) HardwareKey.letter(event.unicodeChar, event.metaState) else null
                if (letter == null) TouchTrace.reset() else recordTap(letter.toString())
                return false
            }
        }
        return true
    }

    fun onHardwareKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_SHIFT_LEFT, KeyEvent.KEYCODE_SHIFT_RIGHT -> {
                inputEventDispatcher.sendUp(TextKeyData.SHIFT)
                return true
            }
            else -> return false
        }
    }

    inner class KeyboardManagerResources {
        val composers = MutableStateFlow<Map<ExtensionComponentName, Composer>>(emptyMap())
        val currencySets = MutableStateFlow<Map<ExtensionComponentName, CurrencySet>>(emptyMap())
        val layouts = MutableStateFlow<Map<LayoutType, Map<ExtensionComponentName, LayoutArrangementComponent>>>(emptyMap())
        val popupMappings = MutableStateFlow<Map<ExtensionComponentName, PopupMappingComponent>>(emptyMap())
        val punctuationRules = MutableStateFlow<Map<ExtensionComponentName, PunctuationRule>>(emptyMap())
        val subtypePresets = MutableStateFlow<List<SubtypePreset>>(emptyList())

        val anyChangedVersion = MutableStateFlow(0)

        init {
            extensionManager.keyboardExtensions.collectIn(scope) { keyboardExtensions ->
                parseKeyboardExtensions(keyboardExtensions)
            }
        }

        private fun parseKeyboardExtensions(keyboardExtensions: List<KeyboardExtension>) {
            val localComposers = mutableMapOf<ExtensionComponentName, Composer>()
            val localCurrencySets = mutableMapOf<ExtensionComponentName, CurrencySet>()
            val localLayouts = mutableMapOf<LayoutType, MutableMap<ExtensionComponentName, LayoutArrangementComponent>>()
            val localPopupMappings = mutableMapOf<ExtensionComponentName, PopupMappingComponent>()
            val localPunctuationRules = mutableMapOf<ExtensionComponentName, PunctuationRule>()
            val localSubtypePresets = mutableListOf<SubtypePreset>()
            for (layoutType in LayoutType.entries) {
                localLayouts[layoutType] = mutableMapOf()
            }
            for (keyboardExtension in keyboardExtensions) {
                keyboardExtension.composers.forEach { composer ->
                    localComposers[ExtensionComponentName(keyboardExtension.meta.id, composer.id)] = composer
                }
                keyboardExtension.currencySets.forEach { currencySet ->
                    localCurrencySets[ExtensionComponentName(keyboardExtension.meta.id, currencySet.id)] = currencySet
                }
                keyboardExtension.layouts.forEach { (type, layoutComponents) ->
                    for (layoutComponent in layoutComponents) {
                        localLayouts[LayoutType.entries.first { it.id == type }]!![ExtensionComponentName(keyboardExtension.meta.id, layoutComponent.id)] = layoutComponent
                    }
                }
                keyboardExtension.popupMappings.forEach { popupMapping ->
                    localPopupMappings[ExtensionComponentName(keyboardExtension.meta.id, popupMapping.id)] = popupMapping
                }
                keyboardExtension.punctuationRules.forEach { punctuationRule ->
                    localPunctuationRules[ExtensionComponentName(keyboardExtension.meta.id, punctuationRule.id)] = punctuationRule
                }
                localSubtypePresets.addAll(keyboardExtension.subtypePresets)
            }
            localSubtypePresets.sortBy { it.locale.displayName() }
            for (languageCode in listOf("en-CA", "en-AU", "en-UK", "en-US")) {
                val index: Int = localSubtypePresets.indexOfFirst { it.locale.languageTag() == languageCode }
                if (index > 0) {
                    localSubtypePresets.add(0, localSubtypePresets.removeAt(index))
                }
            }
            subtypePresets.value = localSubtypePresets
            composers.value = localComposers
            currencySets.value = localCurrencySets
            layouts.value = localLayouts
            popupMappings.value = localPopupMappings
            punctuationRules.value = localPunctuationRules
            anyChangedVersion.update { it + 1 }
        }
    }

    private inner class ComputingEvaluatorImpl(
        override val version: Int,
        override val keyboard: Keyboard,
        override val editorInfo: FlorisEditorInfo,
        override val state: KeyboardState,
        override val subtype: Subtype,
    ) : ComputingEvaluator {

        override val isGifSearchActive: Boolean
            get() = gifSearchQuery.value != null

        override val devanagariBase: String
            get() = pendingDevanagariBase.value

        override fun context(): Context = appContext

        val androidKeyguardManager = context().systemService(AndroidKeyguardManager::class)

        override fun displayLanguageNamesIn(): DisplayLanguageNamesIn {
            return prefs.localization.displayLanguageNamesIn.get()
        }

        override fun enterSendsKeyPress(): Boolean = prefs.keyboard.enterSendsKeyPress.get()

        override fun evaluateEnabled(data: KeyData): Boolean {
            return when (data.code) {
                KeyCode.CLIPBOARD_COPY,
                KeyCode.CLIPBOARD_CUT -> {
                    state.isSelectionMode && editorInfo.isRichInputEditor
                }
                KeyCode.CLIPBOARD_PASTE -> {
                    !androidKeyguardManager.let { it.isDeviceLocked || it.isKeyguardLocked }
                        && clipboardManager.canBePasted(clipboardManager.primaryClip)
                }
                KeyCode.CLIPBOARD_CLEAR_PRIMARY_CLIP -> {
                    clipboardManager.canBePasted(clipboardManager.primaryClip)
                }
                KeyCode.CLIPBOARD_SELECT_ALL -> {
                    editorInfo.isRichInputEditor
                }
                KeyCode.TOGGLE_INCOGNITO_MODE -> when (prefs.suggestion.incognitoMode.get()) {
                    IncognitoMode.FORCE_OFF, IncognitoMode.FORCE_ON -> false
                    IncognitoMode.DYNAMIC_ON_OFF -> !editorInfo.imeOptions.flagNoPersonalizedLearning
                }
                KeyCode.LANGUAGE_SWITCH -> {
                    subtypeManager.subtypes.size > 1
                }
                KeyCode.SPLIT_LAYOUT -> {
                    // Two halves of a window this narrow would be two rows of slivers (issue #362), so
                    // the action is greyed out rather than hidden — the same answer the language switch
                    // gives when there is only one language. The measured window is asked first and the
                    // display only as a fallback: the Smartbar can compose before the keyboard view has
                    // been measured, and a window of no width yet would grey the action out for the
                    // first frames of every keyboard that opens.
                    val rootBounds = FlorisImeService.windowControllerOrNull()?.activeRootInsets?.value?.boundsDp
                    val windowWidth = rootBounds?.width?.takeIf { it > 0.dp }
                        ?: appContext.resources.configuration.screenWidthDp.dp
                    windowWidth >= SplitLayoutMinWindowWidth
                }
                KeyCode.DICTATE_REINSERT -> {
                    // Opens the transcription history panel (issue #140); greyed out only when the history
                    // feature itself is turned off, since the panel is otherwise always available.
                    dev.patrickgold.florisboard.dictate.DictateController.isHistoryEnabled()
                }
                KeyCode.VIEW_NUMERIC_ADVANCED -> {
                    // The number-pad action (issue #388) is for digits in an ordinary text field. In a
                    // number or phone field the pad is already what opens, so the action can only take
                    // something away: those layouts deliberately have no ABC key, while the advanced pad
                    // has one, and it leads to letters with no route back to the digits short of leaving
                    // the field and coming back. Greyed out rather than hidden, like the split-layout
                    // action, so a button the user placed in the bar does not disappear from under them.
                    editorInfo.inputAttributes.type != InputAttributes.Type.NUMBER &&
                        editorInfo.inputAttributes.type != InputAttributes.Type.PHONE
                }
                else -> true
            }
        }

        override fun evaluateVisible(data: KeyData): Boolean {
            return when (data.code) {
                KeyCode.IME_UI_MODE_TEXT,
                KeyCode.IME_UI_MODE_MEDIA -> {
                    val tempUtilityKeyAction = when {
                        prefs.keyboard.utilityKeyEnabled.get() -> prefs.keyboard.utilityKeyAction.get()
                        else -> UtilityKeyAction.DISABLED
                    }
                    when (tempUtilityKeyAction) {
                        UtilityKeyAction.DISABLED,
                        UtilityKeyAction.SWITCH_LANGUAGE,
                        UtilityKeyAction.SWITCH_KEYBOARD_APP -> false
                        UtilityKeyAction.SWITCH_TO_EMOJIS -> true
                        UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS -> !shouldShowLanguageSwitch()
                    }
                }
                KeyCode.LANGUAGE_SWITCH -> {
                    val tempUtilityKeyAction = when {
                        prefs.keyboard.utilityKeyEnabled.get() -> prefs.keyboard.utilityKeyAction.get()
                        else -> UtilityKeyAction.DISABLED
                    }
                    when (tempUtilityKeyAction) {
                        UtilityKeyAction.DISABLED,
                        UtilityKeyAction.SWITCH_TO_EMOJIS -> false
                        UtilityKeyAction.SWITCH_LANGUAGE,
                        UtilityKeyAction.SWITCH_KEYBOARD_APP -> true
                        UtilityKeyAction.DYNAMIC_SWITCH_LANGUAGE_EMOJIS -> shouldShowLanguageSwitch()
                    }
                }
                else -> true
            }
        }

        override fun isSlot(data: KeyData): Boolean {
            return CurrencySet.isCurrencySlot(data.code)
        }

        override fun slotData(data: KeyData): KeyData? {
            return subtypeManager.getCurrencySet(subtype).getSlot(data.code)
        }

        fun asSmartbarQuickActionsEvaluator(): ComputingEvaluatorImpl {
            return ComputingEvaluatorImpl(
                version = version,
                keyboard = SmartbarQuickActionsKeyboard,
                editorInfo = editorInfo,
                state = state,
                subtype = Subtype.DEFAULT,
            )
        }
    }
}
