/*
 * Copyright (C) 2022-2025 The FlorisBoard Contributors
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

package dev.patrickgold.florisboard.ime.editor

import android.content.Context
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.Spanned
import android.text.TextUtils
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.InputConnection
import dev.patrickgold.florisboard.FlorisImeService
import dev.patrickgold.florisboard.ime.nlp.BreakIteratorGroup
import dev.patrickgold.florisboard.ime.text.composing.Composer
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.lib.ext.ExtensionComponentName
import dev.patrickgold.florisboard.nlpManager
import dev.patrickgold.florisboard.subtypeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.math.max
import kotlin.math.min

enum class OperationUnit {
    CHARACTERS,
    WORDS;
}

enum class OperationScope {
    BEFORE_CURSOR,
    AFTER_CURSOR;
}

@Suppress("BlockingMethodInNonBlockingContext")
abstract class AbstractEditorInstance(context: Context) {
    companion object {
        private const val MaxPendingEdits = 32
        private const val NumCharsSafeMarginBeforeCursor: Int = 128
        //private const val NumCharsSafeMarginAfterCursor: Int = 0

        private const val CursorUpdateAll: Int =
            InputConnection.CURSOR_UPDATE_MONITOR or InputConnection.CURSOR_UPDATE_IMMEDIATE
        private const val CursorUpdateNone: Int = 0
    }

    private val keyboardManager by context.keyboardManager()
    private val subtypeManager by context.subtypeManager()
    private val nlpManager by context.nlpManager()
    private val scope = MainScope()
    protected val breakIterators = BreakIteratorGroup()

    private val _activeInfoFlow = MutableStateFlow(FlorisEditorInfo.Unspecified)
    val activeInfoFlow = _activeInfoFlow.asStateFlow()
    inline var activeInfo: FlorisEditorInfo
        get() = activeInfoFlow.value
        private set(v) {
            _activeInfoFlow.value = v
        }

    private val _activeCursorCapsModeFlow = MutableStateFlow(InputAttributes.CapsMode.NONE)
    val activeCursorCapsModeFlow = _activeCursorCapsModeFlow.asStateFlow()
    inline var activeCursorCapsMode: InputAttributes.CapsMode
        get() = activeCursorCapsModeFlow.value
        private set(v) {
            _activeCursorCapsModeFlow.value = v
        }

    private val _activeContentFlow = MutableStateFlow(EditorContent.Unspecified)
    val activeContentFlow = _activeContentFlow.asStateFlow()
    inline var activeContent: EditorContent
        get() = expectedContent() ?: activeContentFlow.value
        private set(v) {
            _activeContentFlow.value = v
            expectedContentQueue.updateTypingContent(v)
        }
    private val expectedContentQueue = ExpectedContentQueue()
    internal val typingContentFlow get() = expectedContentQueue.typingContentFlow

    private val _lastCommitPosition = LastCommitPosition()
    val lastCommitPosition
        get() = LastCommitPosition(_lastCommitPosition)

    fun expectedContent(): EditorContent? = expectedContentQueue.peekNewestOrNull()

    private fun currentInputConnection() = FlorisImeService.currentInputConnection()

    open fun handleStartInput(editorInfo: FlorisEditorInfo, isRestart: Boolean) {
        expectedContentQueue.clear()
        activeInfo = editorInfo
        activeCursorCapsMode = editorInfo.initialCapsMode
        activeContent = EditorContent.Unspecified
        currentInputConnection()?.requestCursorUpdates(CursorUpdateAll)
    }

    open fun handleStartInputView(editorInfo: FlorisEditorInfo, isRestart: Boolean) {
        expectedContentQueue.cancelRead()
        if (isRestart) {
            reset() // Just to make sure our state is correct after a restart
        }
        val ic = currentInputConnection()
        activeInfo = editorInfo
        var selection = editorInfo.initialSelection
        if (ic == null || selection.isNotValid || editorInfo.isRawInputEditor) {
            activeCursorCapsMode = InputAttributes.CapsMode.NONE
            activeContent = EditorContent.Unspecified
            keyboardManager.reevaluateInputShiftState()
            return
        }

        // Get text (ignore initial text of EditorInfo because some apps like to provide an old or invalid state)
        val textBeforeSelection = ic.getTextBeforeCursor(TEXT_BEFORE_CURSOR_LIMIT, 0) ?: ""
        val textAfterSelection = ic.getTextAfterCursor(TEXT_AFTER_CURSOR_LIMIT, 0) ?: ""
        val selectedText = ic.getSelectedText(0) ?: ""

        // Adjust initial selection issues as some apps like to do everything but provide the correct initial selection
        if (selection.length != selectedText.length) {
            selection = EditorRange(textBeforeSelection.length, textBeforeSelection.length + selectedText.length)
        } else if (selection.start > 0 || selection.end > 0) {
            if (textBeforeSelection.isEmpty() && textAfterSelection.isEmpty() && selectedText.isEmpty()) {
                selection = EditorRange(0, 0)
            }
        }

        expectedContentQueue.read(scope, {
            generateContent(editorInfo, selection, textBeforeSelection, textAfterSelection, selectedText)
        }) { content ->
            activeCursorCapsMode = content.cursorCapsMode()
            activeContent = content
            keyboardManager.reevaluateInputShiftState()
            ic.setComposingRegion(content.composing)
        }
    }

    /** Some web fields report the temporary selection even after the replacement has finished. */
    internal fun isReplacementReport(selection: EditorRange): Boolean {
        if (!expectedContentQueue.takeReplacement(selection)) return false
        // A later tap can select the very same range. Never suppress a live selection.
        val ic = currentInputConnection() ?: return false
        return ic.getSelectedText(0).isNullOrEmpty()
    }

    /** The user can tap back to the last position Android reported. The app then sends no update. */
    internal fun syncCursorAfterTap() {
        val pending = expectedContent() ?: return
        if (!pending.selection.isCursorMode || !shouldDetermineComposingRegion(activeInfo)) return
        val ic = currentInputConnection() ?: return
        val after = ic.getTextAfterCursor(TEXT_AFTER_CURSOR_LIMIT, 0) ?: return
        if (pending.textAfterSelection.contentEquals(after)) return
        val before = ic.getTextBeforeCursor(TEXT_BEFORE_CURSOR_LIMIT, 0) ?: return
        val tapped = pending.cursorAfterTap(before, after) ?: return
        if (!ic.getSelectedText(0).isNullOrEmpty()) return

        val old = pending.selection
        expectedContentQueue.clear()
        keyboardManager.onAppSelectionChanged(old.start, old.end, tapped.start, tapped.end)
        handleSelectionUpdate(old, tapped, EditorRange.Unspecified)
    }

    protected fun handleMassSelectionUpdate(newSelection: EditorRange, composing: EditorRange) {
        expectedContentQueue.cancelRead()
        activeCursorCapsMode = InputAttributes.CapsMode.NONE
        activeContent = EditorContent.selectionOnly(newSelection)
        if (composing.isValid) {
            currentInputConnection()?.setComposingRegion(EditorRange.Unspecified)
        }
        _lastCommitPosition.handleUpdateSelection(newSelection)
    }

    open fun handleSelectionUpdate(oldSelection: EditorRange, newSelection: EditorRange, composing: EditorRange) {
        expectedContentQueue.cancelRead()
        val ic = currentInputConnection()
        val editorInfo = activeInfo
        if (ic == null || newSelection.isNotValid || editorInfo.isRawInputEditor) {
            activeCursorCapsMode = InputAttributes.CapsMode.NONE
            activeContent = EditorContent.Unspecified
            keyboardManager.reevaluateInputShiftState(isReport = true)
            return
        }

        // If the queue dropped old edits, an earlier cursor report could mean a delayed key or a
        // real tap in the text. Keep newer edits only if the app confirms both sides of the cursor.
        val recent = expectedContentQueue.latestAfterOverflow(newSelection)
        val liveBefore = recent?.let { ic.getTextBeforeCursor(TEXT_BEFORE_CURSOR_LIMIT, 0) }
        val liveAfter = recent?.let { ic.getTextAfterCursor(TEXT_AFTER_CURSOR_LIMIT, 0) }
        if (recent != null && liveBefore != null && liveAfter != null) {
            if (recent.textBeforeSelection.contentEquals(liveBefore.recentBeforeCursor()) &&
                recent.textAfterSelection.length < TEXT_AFTER_CURSOR_LIMIT &&
                recent.textAfterSelection.contentEquals(liveAfter)
            ) return
            expectedContentQueue.clear()
        }

        _lastCommitPosition.handleUpdateSelection(newSelection)
        val expected = expectedContentQueue.reported(newSelection, composing)
        if (expected != null) {
            activeContent = expected
            updateCapsModeAfterEdit()
            keyboardManager.reevaluateInputShiftState(isReport = true)
            return
        }

        // Get Text
        val textBeforeSelection = if (newSelection.start > 0) {
            liveBefore ?: ic.getTextBeforeCursor(TEXT_BEFORE_CURSOR_LIMIT, 0) ?: ""
        } else ""
        val textAfterSelection = liveAfter ?: ic.getTextAfterCursor(TEXT_AFTER_CURSOR_LIMIT, 0) ?: ""
        val selectedText = if (newSelection.isSelectionMode) ic.getSelectedText(0) ?: "" else ""

        expectedContentQueue.read(scope, {
            generateContent(editorInfo, newSelection, textBeforeSelection, textAfterSelection, selectedText)
        }) { content ->
            activeCursorCapsMode = content.cursorCapsMode()
            activeContent = content
            keyboardManager.reevaluateInputShiftState(isReport = true)
            if (content.composing != composing) {
                ic.setComposingRegion(content.composing)
            }
        }
    }

    /**
     * Reads the caps mode off the text as it is once all that was written so far has reached the app. The app reports
     * its text late, some web pages after the next key: the report of the space behind a full stop must neither come
     * too late for the capital nor give one to the second letter.
     */
    fun updateCapsModeAfterEdit() {
        activeCursorCapsMode = activeContent.cursorCapsMode()
    }

    open fun handleFinishInputView() {
        reset()
    }

    open fun handleFinishInput() {
        reset()
        currentInputConnection()?.requestCursorUpdates(CursorUpdateNone)
    }

    protected open fun reset() {
        activeInfo = FlorisEditorInfo.Unspecified
        activeCursorCapsMode = InputAttributes.CapsMode.NONE
        activeContent = EditorContent.Unspecified
        expectedContentQueue.clear()
        _lastCommitPosition.reset()
    }

    private suspend fun generateContent(
        editorInfo: FlorisEditorInfo,
        selection: EditorRange,
        before: CharSequence,
        textAfterSelection: CharSequence,
        selectedText: CharSequence,
    ): EditorContent {
        val textBeforeSelection = before.recentBeforeCursor()
        // Calculate offset and local selection
        val offset = selection.start - textBeforeSelection.length
        val localSelection = EditorRange(
            start = textBeforeSelection.length,
            end = textBeforeSelection.length + selectedText.length,
        )

        // Check consistency and exit if necessary
        if (offset < 0 || selection.translatedBy(-offset) != localSelection) {
            return EditorContent.Unspecified
        }

        // Determine local composing word range, if any
        val localCurrentWord =
            if (shouldDetermineComposingRegion(editorInfo) && localSelection.isCursorMode && textBeforeSelection.isNotEmpty()) {
                determineLocalComposing(textBeforeSelection, _lastCommitPosition.pos - offset)
            } else {
                EditorRange.Unspecified
            }
        val localComposing = if (determineComposingEnabled()) localCurrentWord else EditorRange.Unspecified

        // Build and publish text and content
        val text = buildString {
            append(textBeforeSelection)
            append(selectedText)
            append(textAfterSelection)
        }
        return EditorContent(
            text, offset, localSelection, localComposing, localCurrentWord, determinePhantomSpacePending(),
        )
    }

    private suspend fun EditorContent.generateCopy(
        editorInfo: FlorisEditorInfo = activeInfo,
        selection: EditorRange = this.selection,
        textBeforeSelection: CharSequence = this.textBeforeSelection,
        textAfterSelection: CharSequence = this.textAfterSelection,
        selectedText: CharSequence = this.selectedText,
    ): EditorContent {
        return generateContent(
            editorInfo, selection, textBeforeSelection, textAfterSelection, selectedText
        )
    }

    private fun EditorContent.cursorCapsMode(): InputAttributes.CapsMode {
        return when {
            localSelection.isNotValid -> InputAttributes.CapsMode.NONE
            else -> {
                InputAttributes.CapsMode.fromFlags(
                    TextUtils.getCapsMode(
                        text, localSelection.start,
                        capitalizationInputFlags(
                            activeInfo.inputAttributes, activeInfo.imeOptions.action, activeInfo.packageName,
                        ),
                    )
                )
            }
        }
    }

    abstract fun determineComposingEnabled(): Boolean

    abstract fun determineComposer(composerName: ExtensionComponentName): Composer

    /**
     * Whether a space is promised but not yet written (see [EditorContent.phantomSpacePending]). Answered by
     * the subclass that owns that state; the base class only reads it into the content it generates, so that
     * everyone looking at a content sees the promise and the text as of the same moment.
     */
    protected open fun determinePhantomSpacePending(): Boolean = false

    protected open fun shouldDetermineComposingRegion(editorInfo: FlorisEditorInfo): Boolean {
        return editorInfo.isRichInputEditor &&
            (!editorInfo.inputAttributes.flagTextNoSuggestions || ignoresNoSuggestionsFlag(editorInfo))
    }

    /**
     * Whether an editor's request to suppress suggestions may be disregarded (issue #296).
     *
     * `TYPE_TEXT_FLAG_NO_SUGGESTIONS` was meant for fields where a dictionary is nonsense — codes,
     * identifiers — but plenty of apps set it on ordinary prose, and there the flag reads less as a
     * property of the field than as somebody else's opinion about the user's keyboard. Whose opinion
     * wins is a decision for the subclass that can see the user's settings; the base class refuses on
     * its own account.
     */
    protected open fun ignoresNoSuggestionsFlag(editorInfo: FlorisEditorInfo): Boolean = false

    private suspend fun determineLocalComposing(
        textBeforeSelection: CharSequence, localLastCommitPosition: Int
    ): EditorRange {
        return nlpManager.determineLocalComposing(textBeforeSelection, breakIterators, localLastCommitPosition)
    }

    private fun InputConnection.setComposingRegion(composing: EditorRange) {
        if (composing.isValid) {
            this.setComposingRegion(composing.start, composing.end)
        } else {
            this.finishComposingText()
        }
    }

    protected fun setSelection(selection: EditorRange): Boolean {
        if (activeInfo.isRawInputEditor) return false
        val content = activeContent
        if (content.selection == selection) return true
        val ic = currentInputConnection() ?: return false
        ic.beginBatchEdit()
        runBlocking {
            val newContent = content
                .copy(localSelection = selection.translatedBy(-content.offset))
                .generateCopy(selection = selection)
            expectedContentQueue.push(newContent)
            ic.setSelection(selection.start, selection.end)
            ic.setComposingRegion(newContent.composing)
        }
        ic.endBatchEdit()
        return true
    }

    open fun commitChar(char: String): Boolean {
        return commitChar(
            char = char,
            deletePreviousSpace = false,
            insertSpaceBeforeChar = false,
            insertSpaceAfterChar = false,
        )
    }

    protected fun commitChar(
        char: String,
        deletePreviousSpace: Boolean,
        insertSpaceBeforeChar: Boolean,
        insertSpaceAfterChar: Boolean,
    ): Boolean {
        val content = activeContent
        val selection = content.selection
        val isSingleChar = runBlocking {
            breakIterators.measureUChars(char, 1, subtypeManager.activeSubtype.primaryLocale)
        } == char.length
        // Several characters written by one key are nothing for a composer and get no space around them. But one that
        // the keyboard wrote ahead of them, or that is to go before a mark, goes before `!!` as it does before `!`.
        if (!isSingleChar && !deletePreviousSpace || selection.isNotValid || selection.isSelectionMode ||
            activeInfo.isRawInputEditor
        ) {
            return commitTextInternal(char)
        }
        val ic = currentInputConnection() ?: return false
        val composer = determineComposer(subtypeManager.activeSubtype.composer)
        val previous = content.textBeforeSelection.takeLast(composer.toRead.coerceAtLeast(if (deletePreviousSpace) 1 else 0))
        val (tempRm, tempText) = if (isSingleChar) composer.getActions(previous, char) else 0 to char
        val rm = if (deletePreviousSpace && previous.isNotEmpty() && previous.last() == ' ') tempRm + 1 else tempRm
        val finalText = buildString(tempText.length + 2) {
            if (insertSpaceBeforeChar && isSingleChar) append(' ')
            append(tempText)
            if (insertSpaceAfterChar && isSingleChar) append(' ')
        }
        if (rm <= 0) {
            commitTextInternal(finalText)
        } else if (!expectedContentQueue.reportsComposing && rm == 1 && previous.endsWith(' ')) {
            return replacePendingSpace(finalText)
        } else runBlocking {
            ic.beginBatchEdit()
            val newSelection = EditorRange.cursor(selection.start - rm + finalText.length)
            val newContent = content.generateCopy(
                selection = newSelection,
                textBeforeSelection = buildString {
                    append(content.textBeforeSelection.dropLast(rm))
                    append(finalText)
                },
                selectedText = "",
            )
            expectedContentQueue.push(newContent)
            // Utilize composing region to replace previous chars without using delete. This avoids flickering in the
            // target editor and improves the UX
            ic.setComposingRegion(content.selection.start - rm, content.selection.start)
            ic.setComposingText(finalText, 1)
            // Now set the proper composing region we expect
            ic.setComposingRegion(newContent.composing)
            ic.endBatchEdit()
        }
        return true
    }

    open fun commitText(text: String): Boolean = commitTextInternal(text)

    private fun commitTextInternal(text: String): Boolean {
        val ic = currentInputConnection() ?: return false
        val content = activeContent
        val selection = content.selection
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            if (activeInfo.isRawInputEditor) return ic.commitText(text, 1)
            val newContent = runBlocking {
                content.generateCopy(
                    selection = EditorRange.cursor(selection.start + text.length),
                    textBeforeSelection = content.textBeforeSelection + text,
                    selectedText = "",
                )
            }
            // A closing connection can reject a commit. Never predict a cursor behind unwritten text.
            if (!ic.commitText(text, 1)) return false
            expectedContentQueue.push(newContent)
            ic.setComposingRegion(newContent.composing)
            return true
        } finally {
            ic.endBatchEdit()
        }
    }

    open fun finalizeComposingText(text: String): Boolean {
        val content = activeContent
        return finalizeComposingText(text, content.composing, content.composingText)
    }

    /**
     * Replaces [range] — which currently reads [rangeText] — with [text], ending composing.
     *
     * [range] is usually the composing region, and then this is what it always was. It may also be a
     * range that is *not* being composed (the current word, issue #298): the region is then set inside
     * the same batch edit before it is replaced, so the editor never gets a chance to draw it underlined.
     * Where the editor has yet to confirm a composing region, check the selection before replacing it.
     * An editor that ignores composing regions would otherwise append the suggestion to the word.
     *
     * [range] may reach past the cursor, over the rest of a word the cursor stands inside (Dictate,
     * `behavio|r`); [rangeText] then holds both halves, and the part behind the cursor goes as well.
     *
     * A [text] that carries spans (a marked correction, keyboards phase 4b) is committed over the region
     * instead of composed into it: the editor marks every span of composing text as composing, and
     * finishing the composition removes them all again (`BaseInputConnection`). Committed text keeps its
     * spans, and a commit replaces the composing region just as the composition would have.
     */
    open fun finalizeComposingText(text: CharSequence, range: EditorRange, rangeText: String): Boolean {
        val ic = currentInputConnection() ?: return false
        val content = activeContent
        // Before the batch is opened: one left open holds back every report the editor would make from then on.
        if (activeInfo.isRawInputEditor || range.isNotValid) return false
        if (!expectedContentQueue.reportsComposing && range.isSelectionMode) {
            val left = content.selection.start - range.start
            if (left !in 0..rangeText.length || range.length != rangeText.length) return false
            val right = rangeText.length - left
            val before = content.textBeforeSelection.takeLast(left + READ_BACK_SLACK)
            val after = content.textAfterSelection.take(right + READ_BACK_SLACK)
            if (!(before.takeLast(left) + after.take(right)).readsAs(rangeText)) return false
            return replaceBeforeCursorChecked(before, left, text, after, right)
        }
        ic.beginBatchEdit()
        runBlocking {
            val behindCursor = (range.end - content.selection.end).coerceIn(0, rangeText.length)
            val newSelection = EditorRange.cursor(range.end + (text.length - rangeText.length))
            val newContent = content.generateCopy(
                selection = newSelection,
                textBeforeSelection = buildString {
                    append(content.textBeforeSelection.removeSuffix(rangeText.dropLast(behindCursor)))
                    append(text)
                },
                textAfterSelection = content.textAfterSelection.drop(behindCursor),
                selectedText = "",
            )
            expectedContentQueue.push(newContent)
            if (content.composing != range) {
                ic.setComposingRegion(range)
            }
            if (text is Spanned) {
                ic.commitText(text, 1)
            } else {
                ic.setComposingText(text, 1)
                ic.finishComposingText()
            }
            _lastCommitPosition.handleCommit(newContent.selection)
        }
        ic.endBatchEdit()
        return true
    }

    protected suspend fun deleteAroundCursor(unit: OperationUnit, scope: OperationScope, n: Int = 0): Boolean {
        val ic = currentInputConnection()
        if (ic == null || n < 1) return false
        val content = activeContent
        // Cannot perform below check due to editors which lie about their correct selection
        //if (content.selection.isValid && content.selection.start == 0) return true
        val scopeText = when (scope) {
            OperationScope.BEFORE_CURSOR -> content.textBeforeSelection
            OperationScope.AFTER_CURSOR -> content.textAfterSelection
        }
        return (if (activeInfo.isRawInputEditor || scopeText.isEmpty()) {
            // If editor is rich and text before selection is empty we seem to have an invalid state here, so we fall
            // back to emulating a hardware backspace/forward delete.
            val keyEventCode = when (scope) {
                OperationScope.BEFORE_CURSOR -> KeyEvent.KEYCODE_DEL
                OperationScope.AFTER_CURSOR -> KeyEvent.KEYCODE_FORWARD_DEL
            }
            val metaState = when (unit) {
                OperationUnit.CHARACTERS -> meta()
                OperationUnit.WORDS -> meta(ctrl = true)
            }
            sendDownUpKeyEvent(keyEventCode, metaState, count = n)
        } else {
            val locale = subtypeManager.activeSubtype.primaryLocale
            when (scope) {
                OperationScope.BEFORE_CURSOR -> {
                    val length = when (unit) {
                        OperationUnit.CHARACTERS -> breakIterators.measureLastUChars(scopeText, n, locale)
                        OperationUnit.WORDS -> breakIterators.measureLastUWords(scopeText, n, locale)
                    }
                    val selection = content.selection
                    val newSelection = selection.translatedBy(-length)
                    val newContent = content.generateCopy(
                        selection = newSelection,
                        textBeforeSelection = scopeText.dropLast(length),
                    )
                    expectedContentQueue.push(newContent)
                    ic.beginBatchEdit()
                    ic.finishComposingText()
                    ic.deleteSurroundingText(length, 0)
                    ic.setComposingRegion(newContent.composing)
                    ic.endBatchEdit()
                }
                OperationScope.AFTER_CURSOR -> {
                    val length = when (unit) {
                        OperationUnit.CHARACTERS -> breakIterators.measureUChars(scopeText, n, locale)
                        OperationUnit.WORDS -> breakIterators.measureUWords(scopeText, n, locale)
                    }
                    // The cursor stays where it is.
                    val newContent = content.generateCopy(textAfterSelection = scopeText.drop(length))
                    expectUnmoved(newContent)
                    ic.beginBatchEdit()
                    ic.finishComposingText()
                    ic.deleteSurroundingText(0, length)
                    ic.setComposingRegion(newContent.composing)
                    ic.endBatchEdit()
                }
            }
            true
        }).also {
            deleteMoveLastCommitPosition()
        }
    }

    /**
     * Replaces a word or phrase at the cursor after checking it in the editor. [before] and [after] are the
     * text the caller just read on either side, including any context it used to decide on the change.
     * The cursor ends up behind [text].
     *
     * An edit of the same length (e.g. `hone` to `home`) can leave both the cursor and the composing region
     * unchanged. Then the editor sends no report. Keep its confirmed spelling now, including any apostrophes
     * it curled, and replace any queued update for that same cursor position.
     */
    fun replaceBeforeCursorChecked(
        before: String,
        deleteBefore: Int,
        text: CharSequence,
        after: String = "",
        deleteAfter: Int = 0,
    ): Boolean {
        if (activeInfo.isRawInputEditor) return false
        val ic = currentInputConnection() ?: return false
        val content = activeContent
        val confirmed = ic.replaceMatchingText(content, before, deleteBefore, text, after, deleteAfter) ?: return false
        val start = content.selection.start - deleteBefore
        expectedContentQueue.replaced(EditorRange(start, content.selection.end + deleteAfter))
        runBlocking {
            val newContent = content.generateCopy(
                selection = EditorRange.cursor(start + text.length),
                textBeforeSelection = content.textBeforeSelection.dropLast(before.length) + confirmed.before,
                textAfterSelection = confirmed.after + content.textAfterSelection.drop(after.length),
                selectedText = "",
            )
            // Composing was finished above, and nothing composes again until the next key.
            expectUnmoved(newContent.copy(localComposing = EditorRange.Unspecified))
        }
        updateLastCommitPosition()
        return true
    }

    /**
     * Expects [content] of an edit that may have moved neither the cursor nor the composing region: the editor then
     * reports nothing of it. It takes the place of the contents that wait for the same report
     * ([ExpectedContentQueue.pushOver]), and is published at once where no report is to come at all.
     */
    private fun expectUnmoved(content: EditorContent) {
        if (!expectedContentQueue.pushOver(content, activeContentFlow.value)) {
            activeContent = content
        }
    }

    /** Replace the space left by a suggestion in one write. A separate delete can silently do nothing. */
    protected fun replacePendingSpace(text: String): Boolean {
        val ic = currentInputConnection() ?: return false
        val content = activeContent
        val cursor = content.selection.start
        if (content.offset < 0 || !content.selection.isCursorMode || cursor < 1) return commitTextInternal(text)
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            val marked = if (expectedContentQueue.reportsComposing) {
                ic.setComposingRegion(cursor - 1, cursor)
            } else {
                ic.selectMatchingText(cursor, cursor - 1, " ")
            }
            if (!marked) {
                // Always send the user's key. Only take back a space that still stands at the cursor.
                if (ic.getTextBeforeCursor(1, 0)?.toString() != " ") return commitTextInternal(text)
                ic.deleteSurroundingText(1, 0)
            }
            if (!ic.commitText(text, 1)) {
                ic.setSelection(cursor, cursor)
                return false
            }
        } finally {
            ic.endBatchEdit()
        }
        expectSpaceBeforeCursorReplaced(text)
        updateLastCommitPosition()
        return true
    }

    /** A line break can leave the cursor unchanged. Update Shift even if the editor sends no report. */
    protected fun expectSpaceBeforeCursorReplaced(text: String) = runBlocking {
        val content = activeContent
        val replacement = content.generateCopy(
            selection = content.selection.translatedBy(text.length - 1),
            textBeforeSelection = content.textBeforeSelection.dropLast(1) + text,
        )
        expectUnmoved(replacement.copy(localComposing = EditorRange.Unspecified))
        updateCapsModeAfterEdit()
        keyboardManager.reevaluateInputShiftState()
    }

    protected fun expectLineBreakAfterKey() {
        val info = activeInfo
        val next = activeContent.afterEnterKey(info.inputAttributes, info.imeOptions, info.packageName) ?: return
        expectedContentQueue.push(next)
    }

    fun refreshComposing() {
        val content = activeContent
        val ic = currentInputConnection()
        if (activeInfo.isRawInputEditor || ic == null) return
        runBlocking {
            val newContent = content.generateCopy()
            if (newContent.composing != content.composing) {
                expectedContentQueue.push(newContent)
                ic.setComposingRegion(newContent.composing)
            }
        }
    }

    /**
     * Gets [n] characters before the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get before the cursor. Must be greater than 0 or this
     *  method will fail. This number indicates the number of Unicode chars, so the returned string
     *  length may be greater than n, due to Java char encoding.
     *
     * @return [n] or less characters before the cursor.
     */
    fun EditorContent.getTextBeforeCursor(n: Int): String {
        if (n < 1 || text.isEmpty()) return ""
        return runBlocking {
            val text = textBeforeSelection
            val length = breakIterators.measureLastUChars(text, n, subtypeManager.activeSubtype.primaryLocale)
            text.takeLast(length)
        }
    }

    /**
     * Gets [n] characters after the cursor's current position. The resulting string may be any
     * length ranging from 0 to n.
     *
     * @param n The number of characters to get after the cursor. Must be greater than 0 or this
     *  method will fail. This number indicates the number of Unicode chars, so the returned string
     *  length may be greater than n, due to Java char encoding.
     *
     * @return [n] or less characters after the cursor.
     */
    fun EditorContent.getTextAfterCursor(n: Int): String {
        if (n < 1 || text.isEmpty()) return ""
        return runBlocking {
            val text = textAfterSelection
            val length = breakIterators.measureUChars(text, n, subtypeManager.activeSubtype.primaryLocale)
            text.take(length)
        }
    }

    /**
     * Constructs a meta state integer flag which can be used for setting the `metaState` field when sending a KeyEvent
     * to the input connection. If this method is called without a meta modifier set to true, the default value `0` is
     * returned.
     *
     * @param ctrl Set to true to enable the CTRL meta modifier. Defaults to false.
     * @param alt Set to true to enable the ALT meta modifier. Defaults to false.
     * @param shift Set to true to enable the SHIFT meta modifier. Defaults to false.
     *
     * @return An integer containing all meta flags passed and formatted for use in a [KeyEvent].
     */
    fun meta(
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
    ): Int {
        var metaState = 0
        if (ctrl) {
            metaState = metaState or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        }
        if (alt) {
            metaState = metaState or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        }
        if (shift) {
            metaState = metaState or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        }
        return metaState
    }

    private fun InputConnection.sendDownKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int, repeat: Int = 0): Boolean {
        return this.sendKeyEvent(
            KeyEvent(
                eventTime,
                eventTime,
                KeyEvent.ACTION_DOWN,
                keyEventCode,
                repeat,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            )
        )
    }

    private fun InputConnection.sendUpKeyEvent(eventTime: Long, keyEventCode: Int, metaState: Int): Boolean {
        return this.sendKeyEvent(
            KeyEvent(
                eventTime,
                SystemClock.uptimeMillis(),
                KeyEvent.ACTION_UP,
                keyEventCode,
                0,
                metaState,
                KeyCharacterMap.VIRTUAL_KEYBOARD,
                0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE,
                InputDevice.SOURCE_KEYBOARD,
            )
        )
    }

    /**
     * Same as [InputMethodService.sendDownUpKeyEvents] but also allows to set meta state.
     *
     * @param keyEventCode The key code to send, use a key code defined in Android's [KeyEvent].
     * @param metaState Flags indicating which meta keys are currently pressed.
     * @param count How often the key is pressed while the meta keys passed are down. Must be greater than or equal to
     *  `1`, else this method will immediately return false.
     *
     * @return True on success, false if an error occurred or the input connection is invalid.
     */
    fun sendDownUpKeyEvent(keyEventCode: Int, metaState: Int = meta(), count: Int = 1): Boolean {
        if (count < 1) return false
        val ic = currentInputConnection() ?: return false
        ic.beginBatchEdit()
        val eventTime = SystemClock.uptimeMillis()
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            ic.sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            ic.sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            ic.sendDownKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        for (n in 0 until count) {
            ic.sendDownKeyEvent(eventTime, keyEventCode, metaState, n)
        }
        ic.sendUpKeyEvent(eventTime, keyEventCode, metaState)
        if (metaState and KeyEvent.META_SHIFT_ON != 0) {
            ic.sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_ALT_ON != 0) {
            ic.sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_ALT_LEFT, 0)
        }
        if (metaState and KeyEvent.META_CTRL_ON != 0) {
            ic.sendUpKeyEvent(eventTime, KeyEvent.KEYCODE_CTRL_LEFT, 0)
        }
        ic.endBatchEdit()
        return true
    }

    internal class ExpectedContentQueue {
        // An editor that never reports the cursor must not keep the entire typing session in memory.
        private val pending = ArrayDeque<EditorContent>()
        private var droppedEarlierEdits = false
        private val replacements = ArrayDeque<EditorRange>()

        // The cursor can move, a key can land, or the field can close while we determine the
        // composing word. A late answer must neither publish that text nor mark it in the app.
        private var reading: Job? = null

        @Synchronized
        fun cancelRead() {
            reading?.cancel()
            reading = null
        }

        @Synchronized
        fun read(scope: CoroutineScope, resolve: suspend () -> EditorContent, accept: (EditorContent) -> Unit) {
            cancelRead()
            reading = scope.launch {
                val content = resolve()
                ensureActive()
                accept(content)
            }
        }

        // A batch may send just its final cursor or both updates, sometimes several keys late.
        @Synchronized
        fun replaced(range: EditorRange) {
            if (replacements.size >= MaxPendingEdits) replacements.removeFirst()
            replacements.addLast(range)
        }

        @Synchronized
        fun takeReplacement(range: EditorRange): Boolean = replacements.remove(range)

        // The strip can use the last key even when the editor answers late. Clipboard and selection
        // operations continue to use activeContentFlow, which only follows editor reports.
        private val _typingContentFlow = MutableStateFlow(EditorContent.Unspecified)
        val typingContentFlow = _typingContentFlow.asStateFlow()

        @Synchronized
        fun updateTypingContent(reported: EditorContent) {
            _typingContentFlow.value = pending.lastOrNull() ?: reported
        }

        // Some fields show the cursor after each letter but ignore setComposingRegion. Until this
        // field confirms a composing region, committing over it could append the typed prefix twice.
        @Volatile
        var reportsComposing = false
            private set

        @Synchronized
        fun latestAfterOverflow(selection: EditorRange): EditorContent? {
            if (!droppedEarlierEdits || !selection.isCursorMode) return null
            return pending.lastOrNull()?.takeIf { it.selection.isCursorMode && it.selection != selection }
        }

        @Synchronized
        fun reported(selection: EditorRange, composing: EditorRange): EditorContent? {
            var missing = false
            val expected = popUntilOrNull {
                if (it.selection == selection && it.composing.isSelectionMode && composing.isNotValid) missing = true
                it.selection == selection && it.composing == composing &&
                    it.textBeforeSelection.length >= NumCharsSafeMarginBeforeCursor.coerceAtMost(selection.start)
            }
            if (composing.isSelectionMode) {
                reportsComposing = true
            } else if (missing && expected == null) {
                reportsComposing = false
            }
            return expected
        }

        @Synchronized
        fun popUntilOrNull(predicate: (EditorContent) -> Boolean): EditorContent? {
            droppedEarlierEdits = false
            while (pending.isNotEmpty()) {
                val item = pending.removeFirst()
                if (predicate(item)) return item
            }
            return null
        }

        @Synchronized
        fun push(item: EditorContent) {
            cancelRead()
            if (pending.size >= MaxPendingEdits) {
                pending.removeFirst()
                droppedEarlierEdits = true
            }
            pending.addLast(item)
            _typingContentFlow.value = item
        }

        /**
         * Pushes [item] in place of the newest entries the editor would report just as it: the same selection and
         * composing region (keyboards phase 6). An edit that moves neither makes the editor report nothing new, so
         * the report those entries wait for is the one [item] answers, with the text as it now is.
         * Returns false when the editor has already reported this position and the caller should publish [item] now.
         */
        @Synchronized
        fun pushOver(item: EditorContent, known: EditorContent): Boolean {
            cancelRead()
            fun reportedAlike(entry: EditorContent) =
                entry.selection == item.selection && entry.composing == item.composing
            if (pending.isEmpty() && reportedAlike(known)) return false
            while (pending.lastOrNull()?.let(::reportedAlike) == true) pending.removeLast()
            push(item)
            return true
        }

        @Synchronized
        fun peekNewestOrNull(): EditorContent? = pending.lastOrNull()

        @Synchronized
        fun clear() {
            cancelRead()
            pending.clear()
            replacements.clear()
            droppedEarlierEdits = false
            _typingContentFlow.value = EditorContent.Unspecified
            reportsComposing = false
        }
    }

    fun updateLastCommitPosition() = _lastCommitPosition.handleCommit(activeContent.selection)
    fun deleteMoveLastCommitPosition() = _lastCommitPosition.handleDelete(activeContent.selection)

    /**
     * Class for handling history of last commit position.
     */
    data class LastCommitPosition(var pos: Int = -1) {

        constructor(other: LastCommitPosition): this(other.pos)

        fun reset() {
            pos = -1
        }

        fun handleCommit(selection: EditorRange) {
            if (selection.isValid) {
                pos = max(selection.start, selection.end)
            } else {
                reset()
            }
        }

        fun handleUpdateSelection(selection: EditorRange) {
            val start = min(selection.start, selection.end)
            if (start < pos) {
                reset()
            }
        }

        fun handleDelete(selection: EditorRange) {
            val start = min(selection.start, selection.end)
            if (start < pos) {
                pos = start
            }
        }
    }
}
