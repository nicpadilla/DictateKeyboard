package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull

/** An asynchronous suggestion may replace only the word and context it was computed for. */
internal fun autoCommitContextMatches(source: EditorContent, current: EditorContent): Boolean =
    source.localSelection.isCursorMode && current.localSelection.isCursorMode &&
        source.composingText.isNotEmpty() &&
        source.composingText == current.composingText &&
        source.composing == current.composing &&
        source.selection == current.selection &&
        source.textBeforeSelection == current.textBeforeSelection

/**
 * The longest Space waits for the suggestion of the word it ends while that is still being worked out (keyboards
 * phase 4b): the 200 ms AOSP's keyboard allows the same wait. Well inside the time Android gives a key press before
 * it calls an app unresponsive, and only ever spent on a word whose suggestion is actually on its way.
 */
internal const val AUTO_COMMIT_WAIT_MS = 200L

/**
 * The marks that, written straight behind a word, make it part of something larger that is spelled exactly: a call
 * (`pritn(`), a path (`usr/`), an address, an assignment, a tag. Prose puts none of them there: together they follow
 * four words in ten thousand of real SMS, and none in Tatoeba's sentences. `*`, `-`, quotes and closing brackets do
 * follow words in prose (`*sighs*`) and are not among them.
 */
private const val CODE_AND_ADDRESS_MARKS = "@#$%&_=+\\|<([{/^~"

/**
 * Whether [candidate] may replace [typed] where [endingChar] ends it, null being Space (keyboards phase 4a, rule 7).
 *
 * At an apostrophe the word often goes on (`sayin'`, `nothin'`, `didn't`), so nothing that only adds letters to
 * the typed ones is taken there, whatever put it forward: the table, any of the corrector's rules or the user's own
 * words. At a hyphen only what fits a finished word waits ([SuggestionCandidate.onlyAtWordEnd]), so a misspelt
 * first half is still fixed (`wel-known`). At a full stop an abbreviation stays ([SuggestionCandidate.notAtFullStop]);
 * what else is changed there is put back where the text goes on as an address does (`bestbuy.com`,
 * [holdsNameTogether]). At a mark of code or of an address ([CODE_AND_ADDRESS_MARKS]) nothing is taken, except the
 * character a shape-based language writes. At a line break a word alone on its line asks for a clearer correction
 * ([SuggestionCandidate.notAtLineBreak]). Every other mark ends the word.
 */
internal fun mayTakeAtMark(candidate: SuggestionCandidate, typed: CharSequence, endingChar: Char?): Boolean {
    if (endingChar != null && endingChar in CODE_AND_ADDRESS_MARKS) {
        return candidate.sourceProvider?.forcesSuggestionOn == true
    }
    return when (endingChar) {
        '\'', '’' -> !candidate.onlyAtWordEnd &&
            !(candidate.text.length > typed.length && candidate.text.startsWith(typed, ignoreCase = true))
        '-' -> !candidate.onlyAtWordEnd
        '.' -> !candidate.notAtFullStop
        '\n' -> !candidate.notAtLineBreak
        else -> true
    }
}

/**
 * Whether Enter may correct [word], which ends there: only a word of which every letter has just been typed.
 *
 * Space comes from the finger that typed the word. Enter also comes by itself after a dictation, or to add a line below
 * an old one, and the word before it is then whatever stands there: dictated, pasted, picked from the strip, glided, or
 * written long ago. Nobody asks for a second look at it, and none of its letters missed its key. Nor is a word from a
 * hardware keyboard corrected here, whose letters go to the app without passing through this one.
 *
 * And only where the [fieldAnswers] when it is asked for its text: of one that does not nobody can tell whether the
 * line break sent the word, nor whether it still stands there to be taken back.
 */
internal fun mayCorrectAtEnter(word: String, fieldAnswers: () -> Boolean): Boolean =
    TouchTrace.wasFullyTyped(word) && fieldAnswers()

/**
 * Whether [next], typed straight behind the mark [boundary], shows that the mark ended no word but holds a name
 * together: `anna.schmidt`, `xing.com`, `utils.py`, `note:this`. A small letter or a digit does; a capital more likely
 * begins the next sentence, its space forgotten.
 */
internal fun holdsNameTogether(boundary: String, next: String): Boolean =
    (boundary == "." || boundary == ":") && next.firstOrNull()?.let { it.isLowerCase() || it.isDigit() } == true

/**
 * Whether [text], written by one key straight behind a word, holds that word and what follows together by itself: the
 * `.com` of the keyboard's own key or of one the user made. Typed letter by letter it would do so at the `c`.
 */
internal fun holdsNameTogether(text: String): Boolean = holdsNameTogether(text.take(1), text.drop(1))

/** The text right before the cursor that a name or an address can be made of: letters, digits and what joins them. */
internal fun nameBefore(textBeforeCursor: String): String = textBeforeCursor.takeLastWhile(::isInName)

private fun isInName(char: Char) = char.isLetterOrDigit() || char in "._-+"

/**
 * Whether [next], typed straight behind [name] ([nameBefore]), shows all of it to be the first part of an address: the
 * `@` of `cornel-holton@web.de`, the `/` behind a host, a small letter behind a stop (`my-site.com`). Not behind the
 * dots of a sentence left open (`wait...what`). What one key writes at once ([next] is `@web.de`, `.com`) counts as if
 * it were typed letter by letter.
 */
internal fun beginsAddress(name: String, next: String): Boolean {
    var sofar = name
    for (char in next) {
        if (beginsAddress(sofar, char)) return true
        if (!isInName(char)) return false
        sofar += char
    }
    return false
}

private fun beginsAddress(name: String, next: Char): Boolean {
    if (name.isEmpty() || ".." in name) return false
    return when (next) {
        '@' -> true
        '/' -> '.' in name.dropLast(1)
        else -> name.endsWith('.') && name.length > 1 && holdsNameTogether(".", next.toString())
    }
}

/**
 * These candidates as mere offers: none is marked for Space to take, so the strip shows none in bold either. The words
 * and their order stay.
 */
internal fun List<SuggestionCandidate>.withoutAutoCommit(): List<SuggestionCandidate> = map {
    if (it.isEligibleForAutoCommit && it is WordSuggestionCandidate) it.copy(isEligibleForAutoCommit = false) else it
}

/**
 * These candidates with nothing marked for Space where the field does not let the keyboard change a word unasked
 * ([mayChangeUnasked], asked only when something is marked). A shape-based language keeps its mark: there Space writes
 * the character picked, which is the only way to type it.
 */
internal fun List<SuggestionCandidate>.markedWhere(mayChangeUnasked: () -> Boolean): List<SuggestionCandidate> {
    val marked = firstOrNull { it.isEligibleForAutoCommit } ?: return this
    if (marked.sourceProvider?.forcesSuggestionOn == true || mayChangeUnasked()) return this
    return withoutAutoCommit()
}

/**
 * Whether Space may ask for the suggestion of the word it ends itself, when the newest request is for an earlier
 * state of the field (keyboards phase 4b).
 *
 * That happens when Space comes before the editor has reported the word's last letters back: a request is only
 * made once it has. There has to be a word to ask about, and the word must not be one whose suggestion was held
 * back on purpose — a glide's, which stands as it was committed (issue #127).
 */
internal fun mayAskAtSpace(current: EditorContent, heldBack: Boolean): Boolean =
    !heldBack && current.localSelection.isCursorMode && current.composingText.isNotEmpty()

/**
 * The answer Space takes for the word it ends (keyboards phase 4b), waiting for it at most [maxWaitMs] in all; null
 * when there is none, or none in time.
 *
 * Space used to take whatever had finished, and a suggestion still on its way for the last letter counted as none:
 * the typed word was written as it stood, one fast Space in a hundred and fifty on the emulator. Now:
 *  - the [newest] request is for this word ([isForThisWord]): its answer — at once when it is there, which is
 *    nearly always, otherwise when it comes;
 *  - it is for an earlier state of the field and Space [mayAsk]: [ask] for this word once, and wait for that;
 *  - there is no request, or one Space may not replace: nothing, at once.
 *
 * A request replaced before it is answered answers nothing ([answerOf] cancelled). That is not the end of the wait:
 * suggestions are asked for in the background as well — learning a finished word asks again for the word being
 * typed — so the newest request is taken again, for whatever is left of the time.
 */
internal suspend fun <R : Any, T : Any> awaitAnswerAtSpace(
    newest: () -> R?,
    isForThisWord: (R) -> Boolean,
    answerOf: (R) -> Deferred<T?>,
    mayAsk: Boolean,
    ask: () -> Unit,
    maxWaitMs: Long = AUTO_COMMIT_WAIT_MS,
): T? {
    var asked = false
    fun pick(): R? {
        val latest = newest() ?: return null
        if (isForThisWord(latest)) return latest
        if (!mayAsk || asked) return null
        asked = true
        ask()
        return newest()?.takeIf(isForThisWord)
    }
    return withTimeoutOrNull(maxWaitMs) {
        var answer: Deferred<T?>? = pick()?.let(answerOf)
        while (answer != null) {
            answer.join()
            if (!answer.isCancelled) return@withTimeoutOrNull answer.await()
            val givenUp = answer
            answer = pick()?.let(answerOf)?.takeIf { it !== givenUp }
        }
        null
    }
}
