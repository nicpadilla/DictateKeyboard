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

package dev.patrickgold.florisboard.ime.nlp

import android.content.Context
import android.os.SystemClock
import android.util.LruCache
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.editorInstance
import dev.patrickgold.florisboard.glideTypingManager
import dev.patrickgold.florisboard.ime.clipboard.provider.ClipboardItem
import dev.patrickgold.florisboard.ime.clipboard.provider.ItemType
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.FlorisEditorInfo
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.isInFrontOfAnotherWord
import dev.patrickgold.florisboard.ime.editor.isInsideAddress
import dev.patrickgold.florisboard.ime.editor.mayChangeUnasked
import dev.patrickgold.florisboard.ime.editor.withCursorBehindWord
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.ForgetOutcome
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import dev.patrickgold.florisboard.ime.dictionary.PersonalDictionaryWriter
import dev.patrickgold.florisboard.ime.dictionary.UndoneCorrectionsStore
import dev.patrickgold.florisboard.ime.dictionary.UserDictionaryEntry
import dev.patrickgold.florisboard.ime.media.emoji.EmojiSuggestionProvider
import dev.patrickgold.florisboard.ime.media.emoji.EmojiSuggestionType
import dev.patrickgold.florisboard.ime.media.emoji.emojiQuerySource
import dev.patrickgold.florisboard.ime.nlp.han.HanShapeBasedLanguageProvider
import dev.patrickgold.florisboard.ime.nlp.latin.Contractions
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.ime.nlp.latin.TouchTrace
import dev.patrickgold.florisboard.ime.nlp.math.Calculator
import dev.patrickgold.florisboard.ime.nlp.math.MathSuggestionCandidate
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.lib.util.NetworkUtils
import dev.patrickgold.florisboard.subtypeManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.florisboard.lib.kotlin.collectIn
import org.florisboard.lib.kotlin.collectLatestIn
import kotlin.properties.Delegates

private const val BLANK_STR_PATTERN = "^\\s*$"

// Frequency stored for a word learned from the suggestion strip (issue #241) — the maximum, matching what
// the user dictionary settings screen assigns to a hand-added word.
private const val USER_DICTIONARY_FREQ = 255

/**
 * Whether the word provider should be asked at all, given the user's "Display suggestions" switch and
 * whether the active provider insists (issue #297).
 *
 * Its own decision, because [NlpManager.isSuggestionOn] is not one: that is an OR across three unrelated
 * features, and using it as the single gate meant emoji suggestions — on by default — held the door open
 * for the word suggestions the user had just switched off.
 *
 * The exception is not a courtesy. A shape-based provider *types* through its candidate list: switching
 * that off does not declutter the strip, it takes the language away. So the override lives here, beside
 * the rule it overrides, instead of waiting to be rediscovered the next time someone tidies this up.
 */
internal fun wantsWordSuggestions(
    displaySuggestions: Boolean,
    providerForcesSuggestionOn: Boolean,
): Boolean = displaySuggestions || providerForcesSuggestionOn

/** Apply the same rule when each word ends and when the keyboard saves a pair later. */
internal fun allowsWordLearning(enabled: Boolean, incognito: Boolean, suggestionsWanted: Boolean): Boolean =
    enabled && !incognito && suggestionsWanted

/**
 * Which of the two things the strip could hold it actually holds, once a math result has been ruled out
 * (issue #360).
 *
 * The clipboard offer used to be reachable only in an empty field, so the first character typed took it
 * away and nothing ever brought it back — not a space, not a new line, not an hour of the clip sitting
 * unused on the clipboard. That reads as the offer being *withdrawn* when what actually happened is that
 * the word suggestions borrowed the strip. Every other keyboard treats the clip as what is shown when
 * there is nothing better, and that is what this does.
 *
 * The blank field keeps its old precedence: there the clip is the whole point, and a generic prediction
 * must not push it out.
 *
 * [isAtWordBoundary] is the part that is a judgement rather than a rule. Falling back mid-word would put
 * the chip on screen for exactly as long as the dictionary has nothing for the letters typed so far, so
 * it would blink in and out under the user's hands while they write an unknown word. Waiting for the word
 * to be finished costs the user nothing — one more keystroke and the offer is back — and keeps the strip
 * still while it is being read.
 */
internal fun <T> chooseStripCandidates(
    words: List<T>,
    clip: List<T>,
    isFieldBlank: Boolean,
    isAtWordBoundary: Boolean,
): List<T> = when {
    isFieldBlank -> clip.ifEmpty { words }
    words.isNotEmpty() -> words
    isAtWordBoundary -> clip
    else -> emptyList()
}

class NlpManager(context: Context) {
    private val blankStrRegex = Regex(BLANK_STR_PATTERN)

    private val prefs by FlorisPreferenceStore
    private val appContext by context.appContext()
    private val clipboardManager by context.clipboardManager()
    private val editorInstance by context.editorInstance()
    private val keyboardManager by context.keyboardManager()
    private val subtypeManager by context.subtypeManager()
    // Kept as the Lazy rather than unwrapped with `by`: the glide manager reaches back for this very
    // NlpManager, so it must not be built while this one is still being constructed.
    private val glideTypingManager = context.glideTypingManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /**
     * Whether a selection was already running the last time the Smartbar's expanded state was decided, so
     * the start of one can be told apart from a change to one (issue #335).
     */
    private var wasSelectionActive = false

    private val clipboardSuggestionProvider = ClipboardSuggestionProvider(context)
    private val emojiSuggestionProvider = EmojiSuggestionProvider(context)
    private val preloader = ProviderPreloader(
        providers = listOf(LatinLanguageProvider(context), HanShapeBasedLanguageProvider(context))
            .associateBy { it.providerId },
        emoji = emojiSuggestionProvider,
        scope = scope,
    )

    private val suggestionStart = SuggestionStart(
        prefs = prefs,
        settingsRead = appContext.preferenceStoreLoaded,
        activeSubtype = subtypeManager.activeSubtypeFlow,
        forcesSuggestionOn = ::providerForcesSuggestionOn,
    )

    private val internalSuggestionsGuard = Any()

    // A result started before an incognito switch cannot repopulate the strip, even after two switches.
    private val privacySession = MutableStateFlow(0L)
    internal val privacyChanges = privacySession.asStateFlow()

    /**
     * One request for suggestions as Space sees it (keyboards phase 4b): the field it was made for and, once worked
     * out, the candidate it marked for auto-commit — null when it marked none. Without [editorInfo] it is one for the
     * translate bar, whose text is the keyboard's own.
     *
     * A request rather than the finished result Space used to read, because a result can only say "ready" or "not
     * ready", and a Space that came a moment before it was ready wrote the typed word as it stood.
     */
    private class AutoCommitRequest(
        val content: EditorContent,
        val subtype: Subtype,
        val editorInfo: FlorisEditorInfo?,
        val glided: Boolean = false,
    ) {
        val answer = CompletableDeferred<SuggestionCandidate?>()

        /**
         * The word before this one that is to be revised once this one ends (keyboards phase 6), worked out with the
         * answer and set before it is completed, so whoever has the answer reads it too.
         */
        @Volatile
        var revision: WordRevision? = null

        /** What the word could have become instead of the answer ([otherReadings]), set before that as well. */
        @Volatile
        var others: List<SuggestionCandidate> = emptyList()
    }

    /** The newest request. A glided word already has its answer. */
    @Volatile
    private var autoCommitRequest: AutoCommitRequest? = null

    /** The same for the translate bar, whose word is worked out beside the app's. */
    @Volatile
    private var barRequest: AutoCommitRequest? = null

    /**
     * The request the last [getAutoCommitCandidate] took its answer from, for the revision worked out with it
     * ([revisionAtWordEnd], keyboards phase 6). Read and written on the main thread only.
     */
    private var answeredRequest: AutoCommitRequest? = null

    /** How long Space may stand still for an answer. Main thread only. */
    private val spaceWait = SpaceWait()

    /**
     * The corrections the user took back, which Space does not make again (keyboards phase 4b). The store's, one
     * per process, so that "Forget everything" in the settings empties the very memory this keyboard reads.
     */
    private val undoneCorrections get() = UndoneCorrectionsStore.forSession(keyboardManager.activeState.isIncognitoMode)

    internal fun mayLearnWords() = allowsWordLearning(
        enabled = prefs.wordLearningIsOn,
        incognito = keyboardManager.activeState.isIncognitoMode,
        suggestionsWanted = wordSuggestionsWanted(),
    )

    private var internalSuggestions by Delegates.observable(SystemClock.uptimeMillis() to listOf<SuggestionCandidate>()) { _, _, _ ->
        scope.launch { assembleCandidates() }
    }

    private val strip = CandidateStrip()
    val activeCandidatesFlow = strip.visible
    val activeCandidates get() = activeCandidatesFlow.value

    val debugOverlaySuggestionsInfos = LruCache<Long, Pair<String, SpellingResult>>(10)
    var debugOverlayVersion = MutableStateFlow(0)

    init {
        clipboardManager.primaryClipFlow.collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.suggestion.enabled.asFlow().collectLatestIn(scope) {
            // Cleared, not merely reassembled: the words from before the flip are still sitting in
            // [internalSuggestions], and reassembling publishes them straight back — the strip would stay
            // exactly as it was until the next keystroke, which is what made switching this off look like
            // it did nothing (issue #297). Clearing reassembles by itself.
            clearSuggestions()
        }
        prefs.clipboard.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.emoji.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.suggestion.mathSuggestions.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        suggestionStart.wanted.collectIn(scope) { wanted ->
            preloader.forKeyboard(wanted)
        }
        scope.launch {
            suggestionStart.followUndoneCorrections(UndoneCorrectionsStore.memory) { UndoneCorrectionsStore.all(appContext) }
        }
    }

    /**
     * Gets the punctuation rule from the currently active subtype and returns it. Falls back to a default one if the
     * subtype does not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getActivePunctuationRule(): PunctuationRule {
        return getPunctuationRule(subtypeManager.activeSubtype)
    }

    /**
     * Gets the punctuation rule from the given subtype and returns it. Falls back to a default one if the subtype does
     * not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getPunctuationRule(subtype: Subtype): PunctuationRule {
        return keyboardManager.resources.punctuationRules.value[subtype.punctuationRule] ?: PunctuationRule.Fallback
    }

    private fun getSpellingProvider(subtype: Subtype): SpellingProvider =
        preloader.provider(subtype.nlpProviders.spelling) as? SpellingProvider ?: FallbackNlpProvider

    private fun getSuggestionProvider(subtype: Subtype): SuggestionProvider =
        preloader.provider(subtype.nlpProviders.suggestion) as? SuggestionProvider ?: FallbackNlpProvider

    /** The keyboard's service is starting; see [SuggestionStart.keyboardStarted]. */
    fun keyboardStarted() = suggestionStart.keyboardStarted()

    /** Prepares spell checking in [subtype], which the spell checker service asks for as it learns its language. */
    fun preloadForSpelling(subtype: Subtype) = preloader.forSpelling(subtype)

    /**
     * Spell wrapper helper which calls the spelling provider and returns the result. Coroutine management must be done
     * by the source spell checker service.
     */
    suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
        session: Long = privacySession.value,
    ): SpellingResult {
        if (session != privacySession.value) return SpellingResult.unspecified()
        val isPrivate = keyboardManager.activeState.isIncognitoMode
        val result = getSpellingProvider(subtype).spell(
            subtype = subtype,
            word = word,
            precedingWords = precedingWords,
            followingWords = followingWords,
            maxSuggestionCount = maxSuggestionCount,
            allowPossiblyOffensive = true,
            isPrivateSession = isPrivate,
        )
        synchronized(internalSuggestionsGuard) {
            // A check may finish after the field has entered or left private mode.
            if (session != privacySession.value) return SpellingResult.unspecified()
            if (!isPrivate && !keyboardManager.activeState.isIncognitoMode && prefs.devtools.showSpellingOverlay.get()) {
                addToDebugOverlay(word, result)
            }
        }
        return result
    }

    suspend fun determineLocalComposing(
        textBeforeSelection: CharSequence, breakIterators: BreakIteratorGroup, localLastCommitPosition: Int
    ): EditorRange {
        val subtype = subtypeManager.activeSubtype
        val provider = preloader.providerForComposing(subtype.nlpProviders.suggestion) as? SuggestionProvider
            ?: FallbackNlpProvider
        return provider.determineLocalComposing(
            subtype, textBeforeSelection, breakIterators, localLastCommitPosition
        )
    }

    /**
     * [SuggestionProvider.continuesWord] for the active subtype: may [char] be written into
     * [composingWord] without ending it (issue #318)?
     *
     * Asked by the input path, which is neither a coroutine nor allowed to be slow.
     */
    fun continuesWord(composingWord: String, char: Char): Boolean {
        if (composingWord.isEmpty()) return false
        val subtype = subtypeManager.activeSubtype
        return getSuggestionProvider(subtype).continuesWord(composingWord, char)
    }

    /**
     * The capitalised form the active language insists on for [word], typed after [before], or null — see
     * [SuggestionProvider.standaloneCapitalization]. Reached once per word boundary, on the same terms
     * as [continuesWord].
     */
    fun standaloneCapitalization(word: String, before: String): String? {
        if (word.isEmpty()) return null
        val subtype = subtypeManager.activeSubtype
        return getSuggestionProvider(subtype).standaloneCapitalization(word, before, subtype)
            // …unless the user took this very capital back with the backspace (keyboards phase 4b).
            ?.takeUnless { isUndoneCorrection(word, it, subtype) }
    }

    /** See [LatinLanguageProvider.writtenSmallMidSentence]; nothing is written small without that provider. */
    suspend fun writtenSmallMidSentence(): (String) -> Boolean {
        val latin = preloader.provider(LatinLanguageProvider.ProviderId) as? LatinLanguageProvider
        return latin?.writtenSmallMidSentence() ?: { false }
    }

    fun providerForcesSuggestionOn(subtype: Subtype): Boolean = getSuggestionProvider(subtype).forcesSuggestionOn

    fun isSuggestionOn(): Boolean =
        prefs.suggestion.enabled.get()
            || prefs.emoji.suggestionEnabled.get()
            || providerForcesSuggestionOn(subtypeManager.activeSubtype)

    /**
     * [wantsWordSuggestions] answered for the active subtype — the one question worth asking before doing
     * any word work: does the user want them, or does the provider insist?
     *
     * Everyone who needs it used to build the pair themselves, which is how the composing region ended up
     * hanging off [isSuggestionOn] instead (issue #298).
     */
    fun wordSuggestionsWanted(): Boolean = wantsWordSuggestions(
        displaySuggestions = prefs.suggestion.enabled.get(),
        providerForcesSuggestionOn = providerForcesSuggestionOn(subtypeManager.activeSubtype),
    )

    // A glide may trigger zero, one or several editor callbacks. Protect just the word we
    // wrote so a missing callback can never swallow suggestions for the next key (#127).
    private fun isGlidedWord(subtype: Subtype, content: EditorContent): Boolean {
        val request = autoCommitRequest ?: return false
        return request.glided && request.editorInfo === editorInstance.activeInfo && request.subtype == subtype &&
            (request.content == content || autoCommitContextMatches(request.content, content))
    }

    /**
     * The suggestion work for the previous keystroke, cancelled as soon as the next one arrives (issue
     * #381). Each keystroke used to launch its own computation and none was ever stopped, so fast typing
     * left several running side by side for words already gone — each one's result thrown away, but only
     * after it had taken its share of the CPU from the one that mattered.
     */
    @Volatile
    private var suggestJob: Job? = null

    fun suggest(subtype: Subtype, content: EditorContent) {
        val requestEditorInfo = editorInstance.activeInfo
        if (isGlidedWord(subtype, content)) return
        val reqTime = SystemClock.uptimeMillis()
        val request = AutoCommitRequest(content, subtype, requestEditorInfo)
        autoCommitRequest = request
        suggestJob?.cancel()
        suggestJob = scope.launch {
            val candidates = workOut(request) ?: return@launch
            synchronized(internalSuggestionsGuard) {
                if (request === autoCommitRequest && internalSuggestions.first <= reqTime) {
                    internalSuggestions = reqTime to candidates
                }
            }
        }.also { job ->
            // Replaced before it was worked out, a request answers nothing at once rather than keep a Space waiting.
            job.invokeOnCompletion { request.answer.cancel() }
        }
    }

    /** Answers [request] and returns all that was found for it, or null where nothing is known yet to answer it by. */
    private suspend fun workOut(request: AutoCommitRequest): List<SuggestionCandidate>? {
        val content = request.content
        val subtype = request.subtype
        // First of all: before this nothing is known of the language, the settings or what was taken back.
        if (!suggestionStart.settled(subtype)) {
            request.answer.complete(null)
            return null
        }
        // Whether this field lets a word be changed unasked, by the field's own account and by the text in front
        // of the word. Asked of the field this request was made for, whichever has the keyboard by now.
        val textBefore = content.textBeforeSelection.removeSuffix(content.composingText)
        val mayChange = { mayChangeUnasked(request.editorInfo, textBefore) }
        // Nor is a word changed that the user has just put back, or typed again after deleting what the keyboard
        // made of it.
        val candidates = suggestionsFor(subtype, content)
            .markedWhere { mayChange() && !keyboardManager.staysAsTyped(content, isInBar = request.editorInfo == null) }
        // The word before this one, revised once this one ends (keyboards phase 6). Worked out here, off the main
        // thread, so that Space only has to read it.
        val nextWritten = candidates.firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()
        request.revision = revisionBefore(subtype, content, nextWritten, mayChange)
        request.others = candidates.otherReadings(typed = content.composingText)
        request.answer.complete(candidates.firstOrNull { it.isEligibleForAutoCommit })
        return candidates
    }

    /** What a field of the app says of itself does not count in the translate bar, where [editorInfo] is null. */
    private fun mayChangeUnasked(editorInfo: FlorisEditorInfo?, textBefore: String): Boolean =
        editorInfo?.mayChangeUnasked(textBefore) ?: mayChangeUnasked(textBefore)

    /**
     * [suggest] for the translate bar, whose list goes into the strip by [showFieldCandidates]. It leaves the app's
     * request alone, and what is worked out here is what Space takes in the bar ([getAutoCommitCandidateInBar]).
     */
    suspend fun suggestInBar(content: EditorContent): List<SuggestionCandidate> = workOutInBar(newBarRequest(content))

    private fun newBarRequest(content: EditorContent) =
        AutoCommitRequest(content, subtypeManager.activeSubtype, editorInfo = null).also { barRequest = it }

    private suspend fun workOutInBar(request: AutoCommitRequest): List<SuggestionCandidate> = try {
        workOut(request).orEmpty()
    } finally {
        // Replaced before it was worked out, as by the next letter, it answers nothing at once.
        request.answer.cancel()
    }

    /**
     * What becomes of the word before the composing one of [content] once that one is finished
     * ([SuggestionProvider.revisionBefore], keyboards phase 6): a correction, so only where Space corrects, with a
     * switch of its own, and neither where the field lets nothing be changed ([mayChange]) nor where the earlier word
     * is part of an address itself.
     */
    private suspend fun revisionBefore(
        subtype: Subtype,
        content: EditorContent,
        nextWritten: String?,
        mayChange: () -> Boolean,
    ): WordRevision? {
        if (!prefs.suggestion.autoCorrect.get() || !prefs.suggestion.reviseEarlierWords.get() ||
            !wordSuggestionsWanted()
        ) {
            return null
        }
        val textBefore = content.textBeforeSelection.removeSuffix(content.composingText)
        val provider = getSuggestionProvider(subtype)
        val revision = if (provider is LatinLanguageProvider) {
            provider.inSession(keyboardManager.activeState.isIncognitoMode) {
                provider.revisionBefore(subtype, content, nextWritten)
            }
        } else provider.revisionBefore(subtype, content, nextWritten)
        return revision?.takeIf {
            mayChange() && !isInsideAddress(textBefore.dropLast(it.typed.length + it.between.length))
        }
    }

    /**
     * The same for a word taken from the strip, the composing one of [content], which no suggestions were asked for: it
     * was finished the moment it was there. Called on the main thread, which waits for the answer as at a Space.
     */
    fun revisionBeforePicked(content: EditorContent, isInBar: Boolean = false): WordRevision? {
        val subtype = subtypeManager.activeSubtype
        val editorInfo = if (isInBar) null else editorInstance.activeInfo
        val textBefore = content.textBeforeSelection.removeSuffix(content.composingText)
        val asked = scope.async { revisionBefore(subtype, content, null) { mayChangeUnasked(editorInfo, textBefore) } }
        return runBlocking { withTimeoutOrNull(AUTO_COMMIT_WAIT_MS) { asked.await() } }
    }

    /**
     * What the strip offers at the cursor of [content]: for the word being typed or, where the cursor was put into a
     * word, for all of it ([withCursorBehindWord]), and then nothing is marked, since a space there divides the word.
     * Not where the language writes no spaces, or types through its candidates.
     *
     * Asked directly for a keyboard-internal field (issue #424) — the translate bar or one of the searches — and then
     * not published: the strip shows them only through [showFieldCandidates], so the app's suggestions and this list
     * never overwrite each other. What the app's field allows does not count there: the text is the keyboard's own.
     */
    suspend fun suggestionsFor(subtype: Subtype, content: EditorContent): List<SuggestionCandidate> {
        val wholeWord = content.takeUnless { it.isInFrontOfAnotherWord() || providerForcesSuggestionOn(subtype) }
            ?.takeIf { subtype.primaryLocale.supportsAutoSpace }
            ?.withCursorBehindWord()
            ?: return computeSuggestions(subtype, content)
        return computeSuggestions(subtype, wholeWord).withoutAutoCommit()
    }

    private suspend fun computeSuggestions(subtype: Subtype, content: EditorContent): List<SuggestionCandidate> {
        val emojiSuggestions = when {
            prefs.emoji.suggestionEnabled.get() -> {
                emojiSuggestionProvider.suggest(
                    subtype = subtype,
                    content = content,
                    maxCandidateCount = prefs.emoji.suggestionCandidateMaxCount.get(),
                    allowPossiblyOffensive = true,
                    isPrivateSession = keyboardManager.activeState.isIncognitoMode,
                )
            }
            else -> emptyList()
        }
        // A colon query is a *search* for an emoji, and a search takes the whole strip — that is
        // what the mode is for. A plainly typed word is not a search (issue #338): there the emoji
        // joins the words rather than replacing them. Read from the input rather than from the
        // trigger setting, because the colon search stays available in both modes.
        val emojiSearch = emojiQuerySource(content.composingText, content.currentWordText)
            .startsWith(EmojiSuggestionType.LEADING_COLON.prefix)
        val suggestions = when {
            // The switch that says "Display suggestions" was read nowhere below this line (issue
            // #297): [isSuggestionOn] let emoji suggestions keep the gate open, and since turning
            // words off also turns composing off, the provider fell straight through to next-word
            // predictions — the one kind of suggestion nothing was gating.
            !wordSuggestionsWanted() -> {
                emptyList()
            }
            emojiSuggestions.isNotEmpty() && emojiSearch -> {
                emptyList()
            }
            else -> {
                val provider = getSuggestionProvider(subtype)
                // A correction the user took back is not shown as one either (keyboards phase 4b).
                undoneCorrections.withoutUndoneAutoCommit(
                    provider.suggest(
                        subtype = subtype,
                        content = content,
                        maxCandidateCount = provider.maxCandidates,
                        allowPossiblyOffensive = true,
                        isPrivateSession = keyboardManager.activeState.isIncognitoMode,
                    ),
                    lang = undoLangOf(subtype),
                    typed = content.composingText,
                    withStored = prefs.wordLearningIsOn,
                    textBeforeCursor = content.textBeforeSelection,
                )
            }
        }
        // Words first, emoji after — a flat list, because where they end up on screen is
        // the strip's business, not this one's: [CandidatesRow] gives an emoji a narrow
        // cell of its own so it costs no word its place (#338).
        return when {
            emojiSuggestions.isEmpty() -> suggestions
            emojiSearch -> emojiSuggestions + suggestions
            else -> suggestions + emojiSuggestions
        }
    }

    /**
     * What the strip shows while one of the keyboard's own fields has the keys (issue #424), or `null`
     * while none does. Set, it takes the strip over from the app's suggestions — which go on being
     * computed underneath, since the translate bar keeps writing into the app's field — and the actions
     * row follows it the way it follows those: shown while the list is empty, folded away while it is not.
     */
    @Volatile
    private var fieldCandidates: List<SuggestionCandidate>? = null

    /**
     * Where the cursor of a field that offers the copied text stands — the translate bar (issue #433) —
     * so the clip is shown by the same rule as in the app's field. `null` for every other field.
     */
    data class FieldClipSpot(val isBlank: Boolean, val isAtWordBoundary: Boolean)

    @Volatile
    private var fieldClipSpot: FieldClipSpot? = null

    val isFieldMode: Boolean get() = fieldCandidates != null

    fun showFieldCandidates(
        candidates: List<SuggestionCandidate>?,
        clipSpot: FieldClipSpot? = null,
        session: Long = privacySession.value,
    ) {
        synchronized(internalSuggestionsGuard) {
            if (session != privacySession.value) return
            fieldCandidates = candidates
            fieldClipSpot = clipSpot.takeIf { candidates != null }
        }
        scope.launch { assembleCandidates() }
    }

    /** The finger is still down. Keep the word and the answer Space would commit intact. */
    internal fun showGlidePreview(word: SuggestionCandidate?) {
        if (word == null && !strip.previewing) return
        synchronized(internalSuggestionsGuard) {
            strip.preview(word?.takeIf { wordSuggestionsWanted() })
        }
    }

    internal fun showGlideSuggestions(suggestions: List<SuggestionCandidate>, inField: Boolean) {
        // The display preference also applies to swipe alternatives (#297).
        val wanted = wordSuggestionsWanted()
        if (inField) {
            showFieldCandidates(if (wanted) suggestions else emptyList())
            return
        }
        autoCommitRequest = AutoCommitRequest(
            editorInstance.activeContent, subtypeManager.activeSubtype, editorInstance.activeInfo, glided = true,
        ).also { it.answer.complete(null) }
        val reqTime = SystemClock.uptimeMillis()
        synchronized(internalSuggestionsGuard) {
            internalSuggestions = reqTime to if (wanted) suggestions else emptyList()
        }
    }

    /** Discard the old strip synchronously, before a new field can display it. */
    internal fun editorChanged(restarting: Boolean) {
        answeredRequest = null
        synchronized(internalSuggestionsGuard) {
            // A restart can leave the translate bar or a search open.
            if (!restarting) {
                barRequest = null
                fieldCandidates = null
                fieldClipSpot = null
            }
            strip.clear()
            clearSuggestions()
        }
    }

    fun privacyChanged() {
        barRequest = null
        answeredRequest = null
        synchronized(internalSuggestionsGuard) {
            fieldCandidates = fieldCandidates?.let { emptyList() }
            strip.clear()
            clearSuggestions()
            privacySession.value++
            if (debugOverlaySuggestionsInfos.size() > 0) clearDebugOverlay()
        }
    }

    fun clearSuggestions() {
        autoCommitRequest = null
        suggestJob?.cancel()
        val reqTime = SystemClock.uptimeMillis()
        synchronized(internalSuggestionsGuard) {
            if (strip.previewing) strip.clear()
            internalSuggestions = reqTime to emptyList()
        }
    }

    /**
     * The candidate the word that is ending gets replaced with, or null to leave it as typed.
     *
     * Waits for the word's suggestion while it is still being worked out, for at most what [SpaceWait] allows, and
     * asks for it first when Space came before the editor reported the word's last letters back (keyboards phase
     * 4b) — see [awaitAnswerAtSpace]. Called on the main thread; when the answer is already there, which is nearly
     * always, nothing waits.
     *
     * [endingChar] is the mark that ends the word, or null for a space. At an apostrophe or a hyphen the word may
     * go on, and what fits only a finished word is not taken there (keyboards phase 4a, see [mayTakeAtMark]).
     */
    fun getAutoCommitCandidate(endingChar: Char? = null): SuggestionCandidate? = takeAnswer(
        current = editorInstance.activeContent,
        editorInfo = editorInstance.activeInfo,
        endingChar = endingChar,
        newest = { autoCommitRequest },
        heldBack = isGlidedWord(subtypeManager.activeSubtype, editorInstance.activeContent),
        ask = ::suggest,
    )

    /** [getAutoCommitCandidate] for the word that is ending in the translate bar, which reads [current]. */
    fun getAutoCommitCandidateInBar(current: EditorContent, endingChar: Char?): SuggestionCandidate? = takeAnswer(
        current = current,
        editorInfo = null,
        endingChar = endingChar,
        newest = { barRequest },
        heldBack = false,
        ask = { _, content ->
            val request = newBarRequest(content)
            scope.launch { workOutInBar(request) }
        },
    )

    private fun takeAnswer(
        current: EditorContent,
        editorInfo: FlorisEditorInfo?,
        endingChar: Char?,
        newest: () -> AutoCommitRequest?,
        heldBack: Boolean,
        ask: (Subtype, EditorContent) -> Unit,
    ): SuggestionCandidate? {
        answeredRequest = null
        if (!wordSuggestionsWanted()) return null
        val subtype = subtypeManager.activeSubtype
        val correcting = prefs.suggestion.autoCorrect.get()
        // Nothing could be taken, so there is nothing to wait for: shape-based input is the one exception below.
        if (!correcting && !providerForcesSuggestionOn(subtype)) return null
        val limitMs = spaceWait.limitMs(undoLangOf(subtype), getSuggestionProvider(subtype).isWarm(subtype))
        val askedAt = SystemClock.uptimeMillis()
        // The wait blocks the main thread, so it relies on what it waits for being worked out elsewhere: the
        // suggestions run in [scope], on the Default dispatcher, and nothing they do needs the main thread.
        val candidate = runBlocking {
            awaitAnswerAtSpace(
                newest = newest,
                isForThisWord = { request ->
                    val forThisWord = request.editorInfo === editorInfo && request.subtype == subtype &&
                        autoCommitContextMatches(request.content, current)
                    // The revision worked out with this answer goes with it (keyboards phase 6).
                    if (forThisWord) answeredRequest = request
                    forThisWord
                },
                answerOf = { it.answer },
                mayAsk = mayAskAtSpace(current, heldBack),
                ask = { ask(subtype, current) },
                maxWaitMs = limitMs,
            )
        }.also { spaceWait.waited(SystemClock.uptimeMillis() - askedAt) } ?: return null
        // Shape-based input still needs to commit its selected character when typo correction is off.
        if (!correcting && candidate.sourceProvider?.forcesSuggestionOn != true) return null
        // Never repeat a correction the user took back (keyboards phase 4b). Usually already off the strip's
        // candidate (see [UndoneCorrections.withoutUndoneAutoCommit]); asked again here, where the decision is made.
        if (undoneCorrections.containsAtCursor(
                undoLangOf(subtype), current.composingText, candidate.text.toString(),
                prefs.wordLearningIsOn, current.textBeforeSelection,
            )
        ) return null
        if (!mayTakeAtMark(candidate, current.composingText, endingChar)) return null
        if ((endingChar == '\'' || endingChar == '’') && subtype.primaryLocale.language == "en" &&
            Contractions.waitForApostrophe(current.textBeforeSelection, current.composingText, candidate.text)
        ) return null
        return candidate
    }

    /**
     * The revision of the word before the one that just ended (keyboards phase 6): the one worked out with the answer
     * [getAutoCommitCandidate] took for that word, asked right after it. Null when that call took no answer, or when
     * there was nothing to revise.
     */
    fun revisionAtWordEnd(): WordRevision? = answeredRequest?.revision

    /** What the word that just ended could have become instead of the answer it got, asked right after that one. */
    fun otherReadingsAtWordEnd(): List<SuggestionCandidate> = answeredRequest?.others.orEmpty()

    /**
     * Whether the user took [revision]'s very change back before ([noteUndoneCorrection], keyboards phase 6): a
     * restore counts as an undo, so the same revision is not made again.
     */
    fun isUndoneRevision(revision: WordRevision): Boolean =
        revision.wasUndone { typed, revised -> isUndoneCorrection(typed, revised) }

    /**
     * Remembers that the user took back the silent change of [typed] into [corrected], and that the word it put
     * back stood — the keyboard calls this only then — so that Space does not make it again (keyboards phase 4b).
     *
     * Where a word could be learned — learning on, neither an incognito field nor word suggestions off, the rule
     * [learnFinishedWord] follows — it is kept for the session, and stored for later ones unless it was a change
     * of case alone or one that turns on the sentence: a mix-up, or an apostrophe the pairs put back, but for `can't`,
     * `won't` and `let's` ([UndoneCorrections.note]). Anywhere else it is kept only until this field's input ends
     * ([endFieldUndos]).
     */
    fun noteUndoneCorrection(typed: String, corrected: String, allowLearning: Boolean = true) {
        val lang = undoLangOf(subtypeManager.activeSubtype)
        val typedWord = typed.trim()
        val correctedWord = corrected.trim()
        val learningAllowed = allowLearning && mayLearnWords()
        if (learningAllowed && lang == "en") {
            LearnedWordsStore.choices(appContext).setSuggestionOnly(typedWord, correctedWord, true)
        }
        if (!undoneCorrections.note(lang, typedWord, correctedWord, learningAllowed)) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { UndoneCorrectionsStore.note(appContext, typedWord, correctedWord, lang) }
        }
    }

    /**
     * Forgets that changing [typed] into [corrected] was taken back, in memory and in the store: the user picked
     * that very correction from the strip, so it was wanted after all (keyboards phase 4b).
     */
    fun forgetUndoneCorrection(typed: String, corrected: String, allowLearning: Boolean = true) {
        val lang = undoLangOf(subtypeManager.activeSubtype)
        val typedWord = typed.trim()
        val correctedWord = corrected.trim()
        if (!undoneCorrections.forget(lang, typedWord, correctedWord, allowLearning && mayLearnWords())) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { UndoneCorrectionsStore.delete(appContext, typedWord, correctedWord, lang) }
        }
    }

    /** The field's input ended: what was taken back where nothing may be learned is forgotten with it. */
    fun endFieldUndos() {
        UndoneCorrectionsStore.endField()
    }

    /** Whether the user took the change of [typed] into [corrected] back before ([noteUndoneCorrection]). */
    fun isUndoneCorrection(
        typed: String,
        corrected: String,
        subtype: Subtype = subtypeManager.activeSubtype,
    ): Boolean =
        undoneCorrections.contains(undoLangOf(subtype), typed, corrected, withStored = prefs.wordLearningIsOn)

    /** The language an undone correction is filed under: the subtype's, as the learned store names languages. */
    private fun undoLangOf(subtype: Subtype): String = LatinLanguageProvider.normalizeLang(subtype.primaryLocale.language)

    /** Outcome of [addToUserDictionary], so the caller knows what (if anything) to tell the user. */
    enum class AddToDictionaryResult { ADDED, ALREADY_PRESENT, UNAVAILABLE }

    /**
     * Adds [candidate]'s word to the personal dictionary for [subtype]'s language (issue #241) and re-runs
     * the suggestions so it is treated as known from the very next keystroke — which is the point of the
     * feature: [LatinLanguageProvider] consults the user dictionary in `isKnownWord`, so a learned word is
     * never autocorrected again.
     *
     * Stored at the maximum frequency, matching what the settings screen uses when a word is added by hand.
     */
    fun addToUserDictionary(subtype: Subtype, candidate: SuggestionCandidate): AddToDictionaryResult {
        val word = candidate.text.toString().trim()
        if (word.isEmpty()) return AddToDictionaryResult.UNAVAILABLE
        val dao = DictionaryManager.default().florisUserDictionaryDao()
            ?: return AddToDictionaryResult.UNAVAILABLE // the personal dictionary is switched off
        val locale = subtype.primaryLocale
        return runCatching {
            if (dao.queryExactFuzzyLocale(word, locale).isNotEmpty()) {
                AddToDictionaryResult.ALREADY_PRESENT
            } else {
                dao.insert(
                    UserDictionaryEntry(
                        id = 0,
                        word = word,
                        freq = USER_DICTIONARY_FREQ,
                        locale = locale.localeTag(),
                        shortcut = null,
                    )
                )
                scope.launch {
                    notePersonalVocabularyChanged(subtype)
                    suggest(subtypeManager.activeSubtype, editorInstance.activeContent)
                }
                // Glide builds its index up front, so a word added mid-session would otherwise be typable
                // but not swipeable until the next subtype change (issue #263).
                glideTypingManager.value.invalidateWordData()
                AddToDictionaryResult.ADDED
            }
        }.getOrDefault(AddToDictionaryResult.UNAVAILABLE)
    }

    /**
     * Offers a finished word to the active provider for learning, and carries out the promotion when it
     * has earned one (issue #318).
     *
     * The split is deliberate. The provider owns the vocabulary and decides whether a word is worth
     * remembering; promotion means writing into the personal dictionary and rebuilding the glide index,
     * which is plumbing this manager already owns for [addToUserDictionary] and which a language provider
     * has no business reaching into.
     *
     * Everything the decision needs is passed in rather than read here, because by the time this
     * coroutine runs the separator has been committed, the composing region is gone and the tap trace
     * has been reset for the next word.
     */
    fun learnFinishedWord(
        word: String,
        origin: WordOrigin,
        tapPoints: FloatArray?,
        weight: Int = 1,
        trustedByUser: Boolean = false,
    ) {
        // Check before starting the task. A later field can have different privacy settings.
        if (word.isBlank() || !mayLearnWords()) return
        val subtype = subtypeManager.activeSubtype
        scope.launch {
            val provider = getSuggestionProvider(subtype) as? LearningProvider ?: return@launch
            val outcome = provider.learnTypedWord(
                subtype = subtype,
                word = word,
                origin = origin,
                tapPoints = tapPoints,
                isPrivateSession = false,
                weight = weight,
                trustedByUser = trustedByUser,
            )
            if (!outcome.learned) return@launch
            if (outcome.readyForPromotion) promoteLearnedWord(subtype, outcome)
            // From the second sighting the word may appear in the strip, so the suggestions standing on
            // screen are now out of date for the word that is about to be typed next.
            suggest(subtype, editorInstance.activeContent)
        }
    }

    /** A strip choice or a manual spelling change in an ordinary English text field. */
    fun noteStripChoice(typed: String, selected: String, manual: Boolean = false) {
        if (!mayLearnWords()) return
        val content = editorInstance.activeContent
        val current = if (manual) selected else typed
        val before = content.textBeforeSelection.removeSuffix(current)
        if (current != content.composingText || !TouchTrace.wasFullyTyped(current) ||
            !mayChangeUnasked(editorInstance.activeInfo, before) || LatinLanguageProvider.isProtectedToken(current, before) ||
            before.substringAfterLast('\n').count { it == '`' } % 2 == 1
        ) return
        val subtype = subtypeManager.activeSubtype
        if (subtype.primaryLocale.language != "en") return
        val provider = preloader.provider(LatinLanguageProvider.ProviderId) as? LatinLanguageProvider ?: return
        provider.stripChoices.picked(typed, selected)
    }

    /**
     * Counts a tap on the suggestion strip as a use of that word (issue #375).
     *
     * Same tail as [learnFinishedWord] — promote when the ladder says so, then refresh the strip — but
     * no origin and no tap points, because there was no typing to judge. The provider only bumps words
     * it already holds; see [LearningProvider.learnPickedWord].
     */
    fun learnPickedWord(word: String) {
        if (word.isBlank() || !mayLearnWords()) return
        val subtype = subtypeManager.activeSubtype
        scope.launch {
            val provider = getSuggestionProvider(subtype) as? LearningProvider ?: return@launch
            val outcome = provider.learnPickedWord(subtype, word)
            if (!outcome.learned) return@launch
            if (outcome.readyForPromotion) promoteLearnedWord(subtype, outcome)
        }
    }

    /**
     * Moves a word that has been seen often enough into the personal dictionary, where it becomes an
     * ordinary entry: known to autocorrect, swipeable, visible in settings, part of the backup.
     *
     * The row in the learned store is kept and marked, rather than deleted — it is the record of *why*
     * that dictionary entry exists, which is what lets the settings screen tell a word the user added by
     * hand from one the keyboard picked up.
     */
    private suspend fun promoteLearnedWord(subtype: Subtype, outcome: LearnOutcome) {
        val dao = DictionaryManager.default().florisUserDictionaryDao() ?: return
        val locale = subtype.primaryLocale
        val promoted = runCatching {
            if (dao.queryExactFuzzyLocale(outcome.word, locale).isEmpty()) {
                dao.insert(
                    UserDictionaryEntry(
                        id = 0,
                        word = outcome.word,
                        freq = USER_DICTIONARY_FREQ,
                        locale = locale.localeTag(),
                        shortcut = null,
                    )
                )
            }
            true
        }.getOrDefault(false)
        if (!promoted) return
        LearnedWordsStore.setPromoted(appContext, outcome.entryId, true, outcome.lang)
        notePersonalVocabularyChanged(subtype)
        // Glide builds its index up front, so without this the freshly promoted word would be typable
        // but not swipeable until the next subtype change (issue #263).
        glideTypingManager.value.invalidateWordData()
    }

    /**
     * Forgets a word the keyboard had picked up, from the long-press on its suggestion (issue #318).
     *
     * If it had already been promoted, the copy in the personal dictionary goes too. Anything less would
     * be a lie: the strip would keep offering the word from the dictionary while the settings screen
     * showed nothing learned, and there would be no obvious way to get rid of it.
     *
     * The answer is for what the keyboard tells the user. Not every word the strip marks as theirs was learned: a name
     * from the contacts is theirs as well, and is not taken out of the dictionary for a long press.
     */
    fun forgetLearnedWord(subtype: Subtype, candidate: SuggestionCandidate): Deferred<ForgetResult> = scope.async {
        val word = candidate.text.toString().trim()
        val outcome = runCatching {
            (getSuggestionProvider(subtype) as? LearningProvider)?.forgetLearnedWord(subtype, word)
        }.getOrNull() ?: ForgetOutcome.NOTHING
        if (outcome == ForgetOutcome.WAS_PROMOTED) {
            runCatching {
                DictionaryManager.removeFromPersonalDictionary(appContext) { dao ->
                    PersonalDictionaryWriter.removeWord(dao, word, undoLangOf(subtype))
                }
            }
            notePersonalVocabularyChanged(subtype)
            glideTypingManager.value.invalidateWordData()
        }
        val isStillThere = runCatching {
            DictionaryManager.default().queryAllUserWords(subtype.primaryLocale)
                .any { PersonalDictionaryWriter.isSameWord(it.word, word) }
        }.getOrDefault(false)
        scope.launch { suggest(subtype, editorInstance.activeContent) }
        when {
            isStillThere -> ForgetResult.IN_DICTIONARY
            outcome == ForgetOutcome.NOTHING -> ForgetResult.NOTHING
            else -> ForgetResult.FORGOTTEN
        }
    }

    /** Outcome of [forgetLearnedWord]. */
    enum class ForgetResult {
        FORGOTTEN,

        /** It is a word of the user's dictionary that the keyboard did not put there, and stays one. */
        IN_DICTIONARY,
        NOTHING,
    }

    /** Tells the active provider its cached copy of the personal dictionary is stale. */
    private suspend fun notePersonalVocabularyChanged(subtype: Subtype) {
        (getSuggestionProvider(subtype) as? LearningProvider)?.onPersonalVocabularyChanged()
    }

    /**
     * Records that [word] followed [previousWord], for the personal half of next-word prediction. Words only: a number
     * is as likely part of a code or a phone number, which has no place in a store.
     */
    fun learnWordPair(previousWord: String, word: String) {
        if (previousWord.none { it.isLetter() } || word.none { it.isLetter() } || !mayLearnWords()) return
        val subtype = subtypeManager.activeSubtype
        scope.launch {
            (getSuggestionProvider(subtype) as? LearningProvider)?.learnWordPair(subtype, previousWord, word)
        }
    }

    fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        return runBlocking { candidate.sourceProvider?.removeSuggestion(subtype, candidate) == true }.also { result ->
            if (result) {
                scope.launch {
                    // Need to re-trigger the suggestions algorithm
                    if (candidate is ClipboardSuggestionCandidate) {
                        assembleCandidates()
                    } else {
                        suggest(subtypeManager.activeSubtype, editorInstance.activeContent)
                    }
                }
            }
        }
    }

    internal suspend fun privateGlideSuggestions(subtype: Subtype, words: List<String>): List<String> {
        val provider = getSuggestionProvider(subtype) as? LatinLanguageProvider ?: return emptyList()
        return provider.publicGlideWords(subtype, words)
    }

    /** Read a language's words and weights together, off the main thread. */
    internal fun glideVocabulary(subtype: Subtype, privateMode: Boolean): GlideVocabulary = runBlocking {
        val provider = getSuggestionProvider(subtype)
        if (provider is LatinLanguageProvider) return@runBlocking provider.glideVocabulary(subtype, privateMode)
        if (privateMode) return@runBlocking GlideVocabulary(emptyList()) { 0.0 }
        val words = provider.getListOfWords(subtype)
        val frequencies = words.associateWith { provider.getFrequencyForWord(subtype, it) }
        GlideVocabulary(words) { frequencies[it] ?: 0.0 }
    }

    /**
     * The answer to a sum standing at the cursor, or an empty list (issues #329, #440).
     *
     * Ahead of both the clipboard and the word suggestions in [assembleCandidates], because a sum is what
     * the user is writing right now and a clipboard offer is a guess. It only borrows the strip: nothing
     * is dismissed or marked used, so the clip and the words are back by themselves with the first
     * character that is not part of the sum. Never in a password field: the strip is the one place a
     * keyboard shows back what is being typed, and there it must not.
     */
    private fun mathCandidates(): List<SuggestionCandidate> {
        if (!prefs.suggestion.mathSuggestions.get()) return emptyList()
        val state = keyboardManager.activeState
        if (state.keyVariation == KeyVariation.PASSWORD) return emptyList()
        if (editorInstance.activeInfo.isRawInputEditor) return emptyList()
        val answer = Calculator.evaluateTrailing(
            textBeforeCursor = editorInstance.activeContent.textBeforeSelection,
            locale = subtypeManager.activeSubtype.primaryLocale.base,
        ) ?: return emptyList()
        return listOf(MathSuggestionCandidate(result = answer.result, completion = answer.completion))
    }

    private fun assembleCandidates() {
        val session = privacySession.value
        val editor = editorInstance.activeInfo
        if (editor === FlorisEditorInfo.Unspecified) return
        val fieldAtStart = fieldCandidates
        val wordsAtStart = synchronized(internalSuggestionsGuard) { internalSuggestions }
        fun publish(candidates: List<SuggestionCandidate>): Boolean = synchronized(internalSuggestionsGuard) {
            // The clipboard lookup can finish after the user has switched fields or picked a word.
            if (session != privacySession.value || editor !== editorInstance.activeInfo ||
                fieldAtStart !== fieldCandidates || wordsAtStart !== internalSuggestions
            ) return false
            strip.offer(candidates)
            true
        }
        runBlocking {
            fieldAtStart?.let { field ->
                // No sum here: it reads the app's field, not the one being typed in. The copied text is
                // offered only where the field asks for it, and only as text — a picture has no place in it.
                val spot = fieldClipSpot
                val shown = when {
                    !isSuggestionOn() -> emptyList()
                    spot == null -> field
                    else -> chooseStripCandidates(
                        words = field,
                        clip = clipboardSuggestionProvider.suggest(
                            subtype = Subtype.DEFAULT,
                            content = editorInstance.activeContent,
                            maxCandidateCount = 8,
                            allowPossiblyOffensive = true,
                            isPrivateSession = keyboardManager.activeState.isIncognitoMode,
                        ).filter { (it as? ClipboardSuggestionCandidate)?.clipboardItem?.type == ItemType.TEXT },
                        isFieldBlank = spot.isBlank,
                        isAtWordBoundary = spot.isAtWordBoundary,
                    )
                }
                if (publish(shown)) autoExpandCollapseSmartbarActions(shown, null)
                return@runBlocking
            }
            val candidates = when {
                isSuggestionOn() -> mathCandidates().ifEmpty {
                    val content = editorInstance.activeContent
                    chooseStripCandidates(
                        words = buildList {
                            // Right after a silent correction, and whenever the cursor comes back to one, the word as
                            // typed comes first, so one tap takes the correction back (keyboards phase 4b), then what
                            // else it could have become — and each only once, should a suggestion be that word.
                            val restore = keyboardManager.restoreCandidates()
                            addAll(restore)
                            val restored = restore.map { it.text.toString() }
                            wordsAtStart.second.filterTo(this) { it.text.toString() !in restored }
                        },
                        clip = clipboardSuggestionProvider.suggest(
                            subtype = Subtype.DEFAULT,
                            content = content,
                            maxCandidateCount = 8,
                            allowPossiblyOffensive = true,
                            isPrivateSession = keyboardManager.activeState.isIncognitoMode,
                        ),
                        isFieldBlank = content.text.isBlank(),
                        // A promised space finishes a word as surely as a typed one (issue #266), which is
                        // the same reading [LatinLanguageProvider.isAtPredictionPoint] takes.
                        isAtWordBoundary = content.currentWordText.isEmpty() || content.phantomSpacePending,
                    )
                }
                else -> emptyList()
            }
            if (publish(candidates)) autoExpandCollapseSmartbarActions(candidates, NlpInlineAutofill.suggestions.value)
        }
    }

    fun autoExpandCollapseSmartbarActions(list1: List<*>?, list2: List<*>?) {
        if (!prefs.smartbar.enabled.get()) {// || !prefs.smartbar.sharedActionsAutoExpandCollapse.get()) {
            return
        }
        // TODO: this is a mess and needs to be cleaned up in v0.5 with the NLP development
        /*if (keyboardManager.inputEventDispatcher.isRepeatableCodeLastDown()
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.DELETE)
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.FORWARD_DELETE)
            || keyboardManager.activeState.isActionsOverflowVisible
        ) {
            return // We do not auto switch if a repeatable action key was last pressed or if the actions overflow
                   // menu is visible to prevent annoying UI changes
        }*/
        val isSelection = editorInstance.activeContent.selection.isSelectionMode
        val selectionJustStarted = isSelection && !wasSelectionActive
        wasSelectionActive = isSelection
        // With the selection counter switched on (issue #335), a selection is the one moment the strip has
        // something of its own to say, so it must not also be the moment the actions take the row.
        //
        // Collapsed once, when the selection starts, and then left alone for as long as it lasts. That is
        // the whole point: this method runs again on every change to the selection, and deciding the state
        // afresh each time would flicker between the count and the buttons while dragging a handle — and
        // would undo a deliberate tap on the chevron a moment after it was made. Not touching it means
        // changing the selection only changes the numbers, and asking for the actions keeps them.
        if (isSelection && prefs.smartbar.selectionMetrics.get()) {
            if (selectionJustStarted && prefs.smartbar.sharedActionsExpanded.get()) {
                scope.launch {
                    prefs.smartbar.sharedActionsExpandWithAnimation.set(false)
                    prefs.smartbar.sharedActionsExpanded.set(false)
                }
            }
            return
        }
        // A double tap on a word the keyboard changed asks for the typed one back more often than for the actions,
        // which stay one tap away behind the arrow.
        val offersTypedWord = list1?.firstOrNull() is RestoreSuggestionCandidate
        val isExpanded = list1.isNullOrEmpty() && list2.isNullOrEmpty() || isSelection && !offersTypedWord
        // Only write when the expanded state actually changes. This runs on every keystroke (via
        // assembleCandidates); the state usually stays the same while typing a word, so the guard avoids
        // two redundant pref writes per character that would otherwise bounce the Smartbar flows into a
        // recomposition (and schedule a datastore persist) each time — a contributor to the typing jank.
        if (prefs.smartbar.sharedActionsExpanded.get() != isExpanded) {
            scope.launch {
                prefs.smartbar.sharedActionsExpandWithAnimation.set(false)
                prefs.smartbar.sharedActionsExpanded.set(isExpanded)
            }
        }
    }

    private fun addToDebugOverlay(word: String, info: SpellingResult) {
        debugOverlaySuggestionsInfos.put(System.currentTimeMillis(), word to info)
        debugOverlayVersion.update { it + 1 }
    }

    fun clearDebugOverlay() {
        debugOverlaySuggestionsInfos.evictAll()
        debugOverlayVersion.update { it + 1 }
    }

    inner class ClipboardSuggestionProvider internal constructor(private val context: Context) : SuggestionProvider {
        /**
         * The clip the user is finished with — pasted or dismissed — identified by the moment it was
         * copied.
         *
         * Not by [ClipboardItem.id], which is what this was (issue #360). That is the Room row id, and
         * Room only ever sees a clip while the clipboard *history* is enabled — off by default. Without
         * it every clip carries id 0, so the first paste or dismiss pinned this to 0 and every later copy
         * was then rejected as "already used": the clipboard suggestion silently stopped existing for the
         * rest of the process. Even with history on, a re-copied duplicate takes the `moveToTheBeginning`
         * path, which never writes the new row id back into the item.
         *
         * [ClipboardItem.creationTimestampMs] is stamped per copy event and is always populated. It also
         * keeps the one thing the row id got right: the address/link/number chips extracted below are
         * copies of the same item and carry its timestamp, so accepting one still retires the whole clip.
         */
        private var lastUsedClipTimestamp: Long = -1

        // The strip is reassembled on every keystroke, and building the candidates walks the whole clip
        // text with three regexes. That was affordable while the blank-field check rejected almost every
        // call before reaching it; now that the clip is offered as a fallback too, the work is memoised
        // per copy so it is paid once instead of per character.
        private var cachedForItem: ClipboardItem? = null
        private var cachedWithExtracted = true
        private var cachedCandidates: List<SuggestionCandidate> = emptyList()

        override val providerId = "org.florisboard.nlp.providers.clipboard"

        override suspend fun create() {
            // Do nothing
        }

        override suspend fun preload(subtype: Subtype) {
            // Do nothing
        }

        override suspend fun suggest(
            subtype: Subtype,
            content: EditorContent,
            maxCandidateCount: Int,
            allowPossiblyOffensive: Boolean,
            isPrivateSession: Boolean,
        ): List<SuggestionCandidate> {
            // Check if enabled
            if (!prefs.clipboard.suggestionEnabled.get()) return emptyList()

            val currentItem = validateClipboardItem(clipboardManager.primaryClip, lastUsedClipTimestamp)
                ?: return emptyList()

            val now = System.currentTimeMillis()
            if ((now - currentItem.creationTimestampMs) >= prefs.clipboard.suggestionTimeout.get() * 1000) {
                return emptyList()
            }
            // Identity, not equality: the primary clip is one instance per copy, and the same instance
            // always yields the same chips — as long as the extraction switch has not been flipped since,
            // which a trip to the settings within the suggestion timeout can easily do.
            val showExtracted = prefs.clipboard.suggestionShowExtracted.get()
            if (cachedForItem === currentItem && cachedWithExtracted == showExtracted) return cachedCandidates

            val candidates = buildList {
                add(ClipboardSuggestionCandidate(currentItem, sourceProvider = this@ClipboardSuggestionProvider, context = context))
                if (currentItem.isSensitive || !showExtracted) {
                    return@buildList
                }
                if (currentItem.type == ItemType.TEXT) {
                    val text = currentItem.stringRepresentation()
                    val matches = buildList {
                        addAll(NetworkUtils.getEmailAddresses(text))
                        addAll(NetworkUtils.getUrls(text))
                        addAll(NetworkUtils.getPhoneNumbers(text))
                    }
                    matches.forEachIndexed { i, match ->
                        val isUniqueMatch = matches.subList(0, i).all { prevMatch ->
                            prevMatch.value != match.value && prevMatch.range.intersect(match.range).isEmpty()
                        }
                        if (match.value != text && isUniqueMatch) {
                            add(ClipboardSuggestionCandidate(
                                clipboardItem = currentItem.copy(
                                    // TODO: adjust regex of phone number so we don't need to manually strip the
                                    //  parentheses from the match results
                                    text = if (match.value.startsWith("(") && match.value.endsWith(")")) {
                                        match.value.substring(1, match.value.length - 1)
                                    } else {
                                        match.value
                                    }
                                ),
                                sourceProvider = this@ClipboardSuggestionProvider,
                                context = context,
                            ))
                        }
                    }
                }
            }
            cachedForItem = currentItem
            cachedWithExtracted = showExtracted
            cachedCandidates = candidates
            return candidates
        }

        override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
            if (candidate is ClipboardSuggestionCandidate) {
                lastUsedClipTimestamp = candidate.clipboardItem.creationTimestampMs
            }
        }

        override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
            if (candidate is ClipboardSuggestionCandidate) {
                lastUsedClipTimestamp = candidate.clipboardItem.creationTimestampMs
                return true
            }
            return false
        }

        override suspend fun getListOfWords(subtype: Subtype): List<String> {
            return emptyList()
        }

        override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
            return 0.0
        }

        override suspend fun destroy() {
            // Do nothing
        }

        // Nothing here looks at the editor any more: where the clip may show is [chooseStripCandidates]'
        // decision, and this one only answers whether there is a clip worth offering at all.
        private fun validateClipboardItem(currentItem: ClipboardItem?, lastUsedTimestamp: Long) =
            currentItem?.takeIf {
                // Check if already used
                it.creationTimestampMs != lastUsedTimestamp
                    // Check if clipboard content has any valid characters
                    && !currentItem.text.isNullOrBlank()
                    && !blankStrRegex.matches(currentItem.text)
            }
    }
}
