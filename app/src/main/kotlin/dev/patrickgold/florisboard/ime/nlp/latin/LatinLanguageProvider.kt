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

package dev.patrickgold.florisboard.ime.nlp.latin

import android.content.Context
import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.keyboardManager
import dev.patrickgold.florisboard.subtypeManager
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.dictionary.ForgetOutcome
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.editor.PackageCommand
import dev.patrickgold.florisboard.ime.editor.isLongOption
import dev.patrickgold.florisboard.ime.editor.mayChangeUnasked
import dev.patrickgold.florisboard.ime.dictionary.LearnedPairs
import dev.patrickgold.florisboard.ime.dictionary.LearnedSnapshot
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordEntry
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordsStore
import dev.patrickgold.florisboard.ime.dictionary.UndoneCorrectionsStore
import dev.patrickgold.florisboard.ime.dictionary.UserDictionaryEntry
import dev.patrickgold.florisboard.ime.nlp.BreakIteratorGroup
import dev.patrickgold.florisboard.ime.nlp.GlideVocabulary
import dev.patrickgold.florisboard.ime.nlp.LearnOutcome
import dev.patrickgold.florisboard.ime.nlp.LearningProvider
import dev.patrickgold.florisboard.ime.nlp.SpellingProvider
import dev.patrickgold.florisboard.ime.nlp.SpellingResult
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionProvider
import dev.patrickgold.florisboard.ime.nlp.WordOrigin
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.ime.text.key.KeyVariation
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.florisboard.lib.devtools.flogDebug
import dev.patrickgold.florisboard.lib.devtools.flogInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import org.florisboard.lib.android.readText
import org.florisboard.lib.kotlin.guardedByLock
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ln

class LatinLanguageProvider internal constructor(
    private val host: Host,
) : SpellingProvider, SuggestionProvider, LearningProvider {
    constructor(context: Context) : this(AppHost(context))

    /**
     * What the provider reads from the app around it: the settings, the word lists and context tables, and
     * the user's own vocabulary. The app answers from its preferences, assets, downloads and databases; a
     * test answers from the shipped files and a fresh set of settings, so the decision Space makes can be
     * replayed case by case on the JVM rather than on a device (keyboards project, phase 3a). Same shape as
     * [dev.patrickgold.florisboard.ime.text.gestures.StatisticalGlideTypingClassifier.Vocabulary].
     */
    internal interface Host {
        val prefs: FlorisPreferenceModel
        val stripChoices: StripChoices? get() = null

        /**
         * The application itself, for what the suggestion path never reads. What is learned from the user's typing,
         * words and pairs alike, is read and written through the methods below (keyboards project, phase 8), so
         * that a replay can learn too; and so are, since the apostrophe pairs, the subtype list behind multilingual
         * typing ([keyboardSubtypes]) and [preload]'s downloads ([ensureDownloaded]), so that a test can reach both.
         *
         * Anything new the suggestion path reads — a bundled table, say — belongs in this interface instead,
         * [assetText] or [openAsset] for an asset. Read through here inside a `runCatching`, it fails on the JVM as
         * empty data rather than as the error it is.
         */
        val appContext: Context

        /**
         * The subtypes the user set up, whose languages multilingual typing accepts words from ([acceptedDictLangs],
         * issue #190); none where there is no keyboard to ask.
         */
        fun keyboardSubtypes(): List<Subtype> = emptyList()

        /**
         * Starts downloading [lang]'s word list and context tables where they are missing (issue #127), as [preload]
         * asks on each subtype; nothing where there is nothing to download.
         */
        fun ensureDownloaded(lang: String, dictBundled: Boolean) = Unit

        /** The text of the bundled asset at [path], such as `ime/dict/de_case_mixed.txt`. Throws when there is none. */
        fun assetText(path: String): String

        /** The bundled asset at [path], to be read from front to back ([PackedTables]). Throws when there is none. */
        fun openAsset(path: String): InputStream

        /** The languages whose word list ships in the APK ([PackedTables.languagesOf]), or null if unlisted. */
        fun bundledDictLangs(): Set<String>?

        /** Changes whenever a word list or a context table was downloaded or deleted, whichever language's it was. */
        val installedVersion: StateFlow<Int> get() = GlideDictionaryManager.installedVersion

        /** Whether a downloaded word list for [lang] is installed. */
        fun isDownloaded(lang: String): Boolean

        /** Raw JSON of the word list downloaded for [lang]. Throws when there is none. */
        fun dictText(lang: String): String

        /**
         * The raw text of one context table downloaded for [lang] ([kind] is `bigrams` or `trigrams`), or null when it
         * has none. Never asked for English, whose tables ship in the APK ([PackedContext]).
         */
        fun tableText(lang: String, kind: String): String?

        /** The user's dictionaries, or null when there are none to ask. */
        fun userDictionary(): UserWords?

        /** What the keyboard has learned for [lang] (issue #318). */
        suspend fun learnedSnapshot(lang: String): LearnedSnapshot

        /** The word pairs learned for [lang], grouped by both the preceding and the following word. */
        suspend fun learnedPairs(lang: String): LearnedPairs

        /** Records one sighting of [word], [key] folded, and returns its row as it now stands (issue #318). */
        suspend fun noteLearnedWord(word: String, key: String, lang: String, weight: Int): LearnedWordEntry?

        /**
         * Whether the user took a change of [typed] back and kept it ([UndoneCorrections.tookBack]), so that it is no
         * slip of any other word either.
         */
        suspend fun tookBack(lang: String, typed: String): Boolean = false

        suspend fun tookBack(lang: String, typed: String, proposed: String): Boolean = tookBack(lang, typed)

        suspend fun pickedAfterUndo(lang: String, typed: String): String? = null

        /** Records that [word] followed [prev], folded (issue #318). */
        suspend fun noteLearnedPair(prev: String, word: String, lang: String)

        /** Forgets the learned [word], in whatever capitals, and says what there was of it (issue #318). */
        suspend fun forgetLearnedWord(word: String, lang: String): ForgetOutcome

        /** Drops what is no longer worth keeping of [lang]'s learned words (issue #318). */
        suspend fun pruneLearned(lang: String)

        /**
         * Forgets, once per installation, [lang]'s learned words that [pick] selects, and returns them; null when the
         * sweep of that name already ran, or where nothing learned is kept from one start to the next.
         */
        suspend fun forgetLearnedWordsOnce(
            lang: String,
            sweep: String,
            pick: (LearnedWordEntry) -> Boolean,
        ): List<LearnedWordEntry>? = null

        /**
         * Whether the field being typed in holds a web or email address (keyboards project, phase 7), where a word is
         * never read as two: no address can hold the space between them.
         */
        fun isAddressField(): Boolean
    }

    /**
     * The user's dictionaries as the provider reads them ([Host.userDictionary]): the app's [DictionaryManager], or a
     * replay's own words, which learned words are promoted into as on the device (keyboards project, phase 8).
     */
    internal interface UserWords {
        /** Opens the dictionaries if that has not been done ([DictionaryManager.loadUserDictionariesIfNecessary]). */
        fun load()

        /** Changes whenever the words may have changed ([DictionaryManager.userVocabularyVersion]). */
        val version: Int

        /** Every word that applies while typing in [locale] ([DictionaryManager.queryAllUserWords]). */
        fun allFor(locale: FlorisLocale): List<UserDictionaryEntry>
    }

    private class DictionaryUserWords(private val dm: DictionaryManager) : UserWords {
        override fun load() = dm.loadUserDictionariesIfNecessary()

        override val version: Int get() = dm.userVocabularyVersion

        override fun allFor(locale: FlorisLocale): List<UserDictionaryEntry> = dm.queryAllUserWords(locale)
    }

    private class AppHost(context: Context) : Host {
        override val prefs by FlorisPreferenceStore
        override val stripChoices get() = LearnedWordsStore.choices(appContext)
        override val appContext by context.appContext()

        override fun assetText(path: String): String = appContext.assets.readText(path)

        override fun openAsset(path: String): InputStream = appContext.assets.open(path)

        // Fully lazy so nothing is touched during construction (cf. issue #193).
        private val subtypeManager by lazy { appContext.subtypeManager().value }

        override fun keyboardSubtypes(): List<Subtype> = subtypeManager.subtypes

        override fun ensureDownloaded(lang: String, dictBundled: Boolean) =
            GlideDictionaryManager.ensureDownloaded(appContext, lang, dictBundled)

        override fun bundledDictLangs(): Set<String>? =
            appContext.assets.list(PackedTables.DIRECTORY)?.let { PackedTables.languagesOf(it.asList()) }

        override fun isDownloaded(lang: String): Boolean = GlideDictionaryManager.isInstalled(appContext, lang)

        override fun dictText(lang: String): String = GlideDictionaryManager.dictFile(appContext, lang).readText()

        override fun tableText(lang: String, kind: String): String? {
            val downloaded = when (kind) {
                "bigrams" -> GlideDictionaryManager.bigramFile(appContext, lang)
                else -> GlideDictionaryManager.trigramFile(appContext, lang)
            }
            return runCatching { downloaded.readText() }.getOrNull()
        }

        override fun userDictionary(): UserWords = DictionaryUserWords(DictionaryManager.default())

        override suspend fun learnedSnapshot(lang: String): LearnedSnapshot = LearnedWordsStore.snapshot(appContext, lang)

        override suspend fun learnedPairs(lang: String): LearnedPairs = LearnedWordsStore.bigrams(appContext, lang)

        override suspend fun tookBack(lang: String, typed: String): Boolean =
            UndoneCorrectionsStore.forSession(coroutineContext[PrivateTyping] != null)
                .tookBack(lang, typed, withStored = prefs.wordLearningIsOn)

        override suspend fun tookBack(lang: String, typed: String, proposed: String): Boolean =
            UndoneCorrectionsStore.forSession(coroutineContext[PrivateTyping] != null)
                .tookBack(lang, typed, withStored = prefs.wordLearningIsOn, proposed = proposed)

        override suspend fun pickedAfterUndo(lang: String, typed: String): String? =
            if (prefs.wordLearningIsOn && coroutineContext[PrivateTyping] == null) {
                UndoneCorrectionsStore.forSession(false).pickedAfterUndo(lang, typed)
            } else null

        override suspend fun noteLearnedWord(word: String, key: String, lang: String, weight: Int): LearnedWordEntry? =
            LearnedWordsStore.note(appContext, word, key, lang, weight)

        override suspend fun noteLearnedPair(prev: String, word: String, lang: String) =
            LearnedWordsStore.noteBigram(appContext, prev, word, lang)

        override suspend fun forgetLearnedWord(word: String, lang: String): ForgetOutcome =
            LearnedWordsStore.forgetWord(appContext, word, lang)

        override suspend fun pruneLearned(lang: String) = LearnedWordsStore.prune(appContext, lang)

        override suspend fun forgetLearnedWordsOnce(
            lang: String,
            sweep: String,
            pick: (LearnedWordEntry) -> Boolean,
        ): List<LearnedWordEntry>? = LearnedWordsStore.forgetOnce(appContext, lang, sweep, pick)

        override fun isAddressField(): Boolean = appContext.keyboardManager().value.activeState.keyVariation.let {
            it == KeyVariation.URI || it == KeyVariation.EMAIL_ADDRESS
        }
    }

    companion object {
        // Default user ID used for all subtypes, unless otherwise specified.
        // See `ime/core/Subtype.kt` Line 210 and 211 for the default usage
        const val ProviderId = "org.florisboard.nlp.providers.latin"

        // Language whose dictionary is assumed present when the assets cannot be listed at all.
        private const val FALLBACK_LANG = "en"

        // Sentinel for "this language has no dictionary" in the resolved-language cache, which cannot
        // store nulls. Never a real language code.
        private const val NO_DICT = ""

        // A typo is only auto-corrected when its best fix is at least this frequent (on the dictionary's
        // 128..255 scale). Rarer fixes are still offered as tap suggestions but never swapped in
        // automatically, so uncommon-but-intentional words (names, jargon) aren't mangled.
        //
        // The number itself moved to [AutoCommitGate] (issue #318): the word learner reads "a correction
        // we would have applied" as evidence that the word was mistyped, so it has to mean the same thing
        // in both places, and the evaluation harness has to measure the same rule both use.
        private const val AUTOCORRECT_MIN_FREQ = AutoCommitGate.MIN_FREQ

        // Benchmark experiment v2 (keyboards project, October 2026): general rules that let clear English
        // typos be corrected on Space. Values chosen on the development case set only.
        //
        // A one-edit spelling fix may lead and be taken when the taps do not support the touch reading,
        // if it is at least this frequent and at least this far ahead of the other one-edit fixes. Every
        // language but English still decides so; English decides by [CorrectionDecision].
        private const val CLEAR_FIX_MIN_FREQ = 200
        private const val CLEAR_FIX_MARGIN = 8
        // A dictionary entry this rare that is one swapped pair away from a word at least this common, and
        // at least this much rarer than it, is a typo the word list happens to carry (the English list has
        // `teh` at 155 beside `the` at 255).
        private const val LISTED_TYPO_MAX_FREQ = 170
        private const val LISTED_TYPO_TARGET_MIN_FREQ = 240
        private const val LISTED_TYPO_GAP = 70

        /**
         * Those that people write several times as often as thumbs swap two letters of the commoner word: "a bale of
         * hay", "a lien on the house", "she was a prefect". The words around judge them, as they do any listed word.
         */
        private val NO_LISTED_TYPOS = setOf(
            "acme", "bale", "boko", "byu", "coed", "colo", "dei", "gao", "gnu", "hari", "hera", "horus", "hwy", "lien",
            "mena", "mien", "minuet", "mmo", "otp", "pap", "pats", "prefect", "romo", "wto",
        )
        // A missing apostrophe is restored on Space when the apostrophe form is this much more frequent,
        // except for bare forms people often mean as typed.
        private const val CONTRACTION_MARGIN = 12
        private val BEFORE_WHY_IS = setOf("so", "but", "and", "then", "hey", "well", "now", "wait", "okay", "ok")
        private val ENGLISH_BARE_WORDS = setOf("well", "were", "its", "ill", "wed", "shed", "hell", "shell", "lets", "id")
        // v3 (phase 4a, rule 3): after an article or a possessive no contraction can follow, so a word that looks
        // like one there ("his wont", "the id", "my shell") was meant as typed. The apostrophe pairs' revision keeps it
        // too ([ApostrophePairs.isGuarded]).
        internal val ARTICLES_AND_POSSESSIVES =
            setOf("a", "an", "the", "my", "your", "his", "her", "its", "our", "their")
        // v3 (phase 4a, rules 4 and 5): words whose form with an `s` is no plural. Their `'s` is a contraction (`he's`,
        // `what's`, `let's`) or, for `someone` and the like, a contraction or a possessive: the apostrophe belongs
        // either way, and no name is spelt like them. After any other word, an `'s` the restoration would add may
        // turn a plural into a possessive (`apples`, `Peoples`).
        private val CONTRACTION_S_STEMS = setOf(
            "he", "she", "it", "that", "what", "who", "where", "when", "why", "how", "there", "here", "let",
            "someone", "everyone", "anyone", "somebody", "everybody", "anybody", "nobody",
            "something", "everything", "nothing", "anything",
        )
        // Words that take no plural `s`: with one, they are a possessive that lost its apostrophe (`womens`, `tonights`),
        // where after any other noun it is a plural as likely as not (`iphones`).
        private val UNCOUNTED_STEMS = setOf(
            "men", "women", "children", "else", "another", "today", "tonight", "tomorrow", "yesterday",
        )
        // Nouns whose plural is another word (`wives`, `children`), so with a plain `s` they are not one. Those in `man`
        // the list shows by itself ([isUnlistedPlural]).
        private val IRREGULAR_NOUNS = setOf(
            "child", "wife", "life", "knife", "wolf", "thief", "half", "calf", "shelf", "loaf", "leaf",
            "mouse", "goose", "foot", "tooth",
        )
        private val PLURAL_IN_ES = listOf("s", "x", "z", "ch", "sh", "o")
        // How frequent an apostrophe form that is no contraction must be before Space puts it in the place of a word the
        // list does not hold: `o'clock` 178 and `ma'am` 153, but not `d'or` 138 for `dor` or `li'l` 128 for `lil`. A name
        // in `O'` (`O'Hare` 128) needs no such height: without its apostrophe it is nothing else.
        private const val APOSTROPHE_FORM_MIN_FREQ = 150
        // The fewest letters of a word the list lacks to be read as a contraction with a slip in it: as few as the
        // corrector asks for.
        private const val UNLISTED_SLIP_MIN_LENGTH = 3
        // How much of the text before a word tells that it is the same place in the field ([WeighedWord]).
        private const val SAME_PLACE = 64
        // The words before a person, an animal or a time that owns something ([ownersNameOf]).
        private val BEFORE_AN_OWNER = setOf("my", "your", "his", "her", "our", "their", "last", "next", "this")
        // The fewest letters of a user's own name that is written with its capital ([isOwnName]).
        private const val OWN_NAME_MIN_LENGTH = 4
        // v3 (phase 4a, rule 5): the endings of contractions, which no name takes.
        private val CONTRACTION_ENDINGS = listOf("n't", "n'ts", "'re", "'ve", "'ll", "'d")
        // And those a name does take ([nameEndingOf]).
        private val NAME_ENDINGS = listOf("'s", "'ll", "'d", "'ve", "'re")
        // The words people contract with any of these, and the pronouns of chat, which take the same endings, and the
        // fewest letters of any other word that does ([isUnlistedContraction]).
        private val CONTRACTED_STEMS = setOf(
            "what", "who", "where", "when", "why", "how", "there", "that", "this", "these", "those",
        )
        private val CHAT_PRONOUNS = setOf("u", "ya")
        private const val CONTRACTED_FROM = 3

        // Spelling-fix suggestions (issue #212): how many corrections to surface, and how many strip slots
        // to reserve for them so prefix completions of a typo don't crowd them out.
        private const val CORRECTION_MAX = CorrectionReaders.MAX_CORRECTIONS
        private const val CORRECTION_RESERVE = 3

        // A prefix with more dictionary words than this is left to the plain completion walk (issue #381):
        // with over a thousand matches in ~64,000 words, the walk meets its eight within the first few
        // hundred, which is cheaper than collecting and sorting the matches.
        private const val DENSE_PREFIX_MATCHES = 1024

        // The one language whose apostrophe forms are rebuilt rather than looked up — see the restoration
        // block in [suggest] and [ElisionEvidence] for why French alone needs it.
        private const val ELISION_LANG = "fr"

        // Every word that can stand before an elided vowel in French. Only these: the elision is a closed
        // class, so a list is the whole rule and a wrong entry cannot invent a prefix that does not exist.
        // Longest first, so `quelqu'un` is split there rather than at the `qu` inside it.
        private val FRENCH_ELISION_PREFIXES = listOf(
            "lorsqu", "puisqu", "jusqu", "quelqu", "presqu", "qu",
            "j", "c", "d", "l", "m", "n", "s", "t",
        )

        // What an elided suffix may start with. h is in the set although only h muet elides (l'homme, not
        // "lhéros"): the corpus decides that case, and this only has to be cheap enough to run per
        // keystroke — it exists to reject `jchat` and `ltrain` before anything is looked up at all.
        private val FRENCH_ELISION_INITIALS = setOf('a', 'e', 'i', 'o', 'u', 'y', 'h')

        /**
         * The French elisions [word] could be, as prefix → suffix pairs, for a word typed without its
         * apostrophe. Says nothing about whether any of them is a real word — [ElisionEvidence] answers
         * that, and without it this produces `n'on` from `non` as readily as `j'aime` from `jaime`.
         */
        internal fun frenchElisionSplits(word: String): List<Pair<String, String>> {
            val lower = word.lowercase()
            return FRENCH_ELISION_PREFIXES.mapNotNull { prefix ->
                if (word.length <= prefix.length || !lower.startsWith(prefix)) return@mapNotNull null
                val suffix = word.substring(prefix.length)
                // Fold one character rather than the whole suffix: this runs on every keystroke, and
                // Normalizer.normalize is the expensive half of [DictFold.foldAccents].
                val initial = DictFold.foldAccents(suffix.take(1)).firstOrNull() ?: return@mapNotNull null
                if (initial in FRENCH_ELISION_INITIALS) prefix to suffix else null
            }
        }

        // Bigram context model (Tier 2): weight on ln(bigram-count+1) added to a candidate that commonly
        // follows the previous word, so context ("of the" over "of teh") re-ranks the correction. Every
        // language but English: English weighs context by [contextScore] (keyboards project, phase 3).
        private const val CONTEXT_WEIGHT = 0.3

        // --- Touch-decoded corrections (issue #242) -------------------------------------------------
        // Both correction readers, their constants and the rule that merges them live in
        // [CorrectionReaders], and the prior and touch variance in [TouchScoring], because the evaluation
        // harness has to score exactly the way this does — a second copy of the formula is what made the
        // #242 numbers impossible to reproduce.
        //
        // Whether a decoded correction may be swapped in silently now lives in [AutoCommitGate], so the
        // rule can be measured against both populations that care about it — mis-taps that must be fixed
        // and correctly typed unknown words that must not be touched (issue #295).

        // Candidates are de-duplicated by their case-folded text. The typed spelling kept alongside a noun
        // capitalisation folds to the very same key as the capitalised form, so it is stored under this
        // prefix, a NUL character that no dictionary word can contain.
        private const val TYPED_WORD_KEY = "\u0000"

        // How frequent a word the user added counts as when it is ranked against the dictionary — for glide
        // candidates (issue #263) and for prefix completions in the strip (issue #264) — on the dictionary's
        // own 128..255 scale. Measured against the bundled English dictionary, 212 is its 90th percentile: a
        // personal word beats nine tenths of the vocabulary, which is what it takes for a name to win against
        // the similar-shaped rarities it actually competes with, while the words everybody writes still come
        // first. That is what keeps a single typed letter from putting a contact's name in front of "and".
        //
        // Deliberately not the frequency stored on the entry. Every word added through this app is saved at
        // the maximum (NlpManager's USER_DICTIONARY_FREQ, 255), so honouring it would put a nickname above
        // "the" — and that number was chosen to protect words from autocorrect, a different question.
        private const val USER_DICTIONARY_RANK_FREQ = 212

        // …and how frequent a word the keyboard picked up *by itself* counts as, before it has been seen
        // often enough to be promoted into that dictionary (issue #318). 187 is the 75th percentile of the
        // bundled English dictionary, measured the same way the 212 above was: it beats three quarters of
        // the vocabulary, so it surfaces once a prefix has narrowed the ordinary words away — but it loses
        // to anything the user added deliberately, which is the right order between a word someone chose
        // to teach and a word we merely noticed.
        private const val LEARNED_RANK_FREQ = 187

        // The band the rank may move inside, once it stops being a single number (see [learnedRankFor]).
        // The ceiling stays clear of USER_DICTIONARY_RANK_FREQ: however often a word is picked up by
        // itself, a word the user typed into their dictionary on purpose still comes first.
        private const val LEARNED_RANK_MIN = 178
        private const val LEARNED_RANK_MAX = 205

        // How steeply the rank climbs with usage. Logarithmic, so the first few repetitions of a new name
        // are worth a lot and the difference between the fiftieth and the hundredth is worth nothing.
        private const val LEARNED_RANK_GROWTH = 12.0

        /**
         * How frequent a word with a decayed [score] counts as (issue #318, round 3).
         *
         * A single band for everything the keyboard picked up was the honest first version — nothing
         * downstream knew how often a word had been seen — but it means a name typed every day ranks
         * exactly like one typed twice in March, and that is the difference the reporter put his finger
         * on: usage is what makes a personal vocabulary feel personal rather than merely present.
         *
         * Anchored so that a word at exactly [WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS] sightings keeps
         * the rank it has always had — the day this shipped, nothing moved for anyone who had just
         * started using it.
         */
        internal fun learnedRankFor(score: Double): Int {
            if (score <= 0.0) return LEARNED_RANK_MIN
            val sightings = score / WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS
            val rank = LEARNED_RANK_FREQ + LEARNED_RANK_GROWTH * ln(sightings)
            return rank.toInt().coerceIn(LEARNED_RANK_MIN, LEARNED_RANK_MAX)
        }

        // How many learned words one prefix may contribute. Small on purpose: these sit among the tail of
        // the dictionary walk, and a user with a large personal vocabulary should not find the strip made
        // entirely of their own rare words.
        private const val LEARNED_MAX = 3

        // German umlaut/ß restoration (issue #219): bound the variant generation so a long word with many
        // a/o/u doesn't explode combinatorially (2^sites). Words needing more than this are left alone.
        private const val MAX_UMLAUT_SITES = 6
        private const val MAX_GERMAN_VARIANTS = 128

        // Next-word prediction (issue #245) stops at these: past one of them the previous word belongs to a
        // sentence that is over. Only the hard enders — a comma separates clauses that still read as one
        // sentence, and the bigram across them would be worth having.
        private val SENTENCE_ENDINGS = setOf('.', '!', '?', '…', '\n', '\r')

        /**
         * Whether the cursor stands somewhere a next-word prediction is worth offering. Split out of
         * `nextWordPredictions` because it is the whole decision — the rest of that method is dictionary
         * lookup — and because it is the part with edge cases worth pinning down in a test.
         *
         * Two things finish a word: a space that was typed, and a space that was promised. Accepting a
         * suggestion leaves the second kind (issue #266) — nothing is written until the next commit needs
         * it, so the text still ends in a letter while the word is as finished as if space had been pressed.
         * Requiring a written space is what made the strip stay empty until the user pressed space.
         *
         * A sentence end stops it either way. The bigram tables know nothing about sentences, so what could
         * be offered after a full stop continues the sentence that just ended; offering nothing is the better
         * answer, and it hands the quick-action row back for the same reason an empty field does.
         *
         * [previousWordsOf] stops at any mark as well, at a full stop as at a comma, but nobody decided there that a
         * sentence should end a prediction, and after a comma English goes on ([WordsAfterMark]). The decision belongs
         * where predictions are decided.
         */
        /**
         * Which words the strip offers, out of the three places a continuation can come from, and in
         * what order. Split out of `nextWordPredictions` for the same reason [isAtPredictionPoint] was:
         * everything around it is table lookup, and this is the decision.
         *
         * The order is an argument about evidence, not about table size. [learned] comes first because
         * a pair the user has actually written outranks any corpus — that is the half of word learning
         * people recognise as the keyboard knowing them (issue #318). [deep] comes next because two
         * words of context, where they are available at all, are strictly more informative than one:
         * measured, they lift the band where 46 % of predictions are asked for by 4.6 pp while a
         * five-times-larger bigram table lifts it by nothing (issue #334). [shallow] fills what is
         * left, which is most of the strip most of the time.
         *
         * A word offered by more than one source keeps its first, best-evidenced position, and only a
         * word from [learned] is marked as the user's own.
         */
        internal fun mergePredictions(
            learned: List<String>,
            deep: List<String>,
            shallow: List<String>,
            max: Int,
        ): List<Pair<String, Boolean>> {
            val seen = LinkedHashMap<String, Boolean>() // candidate -> came from the user's own writing
            for (candidate in learned) if (candidate.isNotBlank()) seen.putIfAbsent(candidate, true)
            for (candidate in deep) if (candidate.isNotBlank()) seen.putIfAbsent(candidate, false)
            for (candidate in shallow) if (candidate.isNotBlank()) seen.putIfAbsent(candidate, false)
            return seen.entries.take(max).map { it.key to it.value }
        }

        /** Matching words to consider, including words absent from the keyboard's dictionary. */
        internal const val CONTEXT_COMPLETION_SCAN = 8

        /** How many context-blessed completions may lead the strip. Small: they are claims. */
        internal const val CONTEXT_COMPLETION_MAX = 3

        /** Corpus sightings the exact triple needs before it may lead the strip mid-word. */
        internal const val IN_WORD_PREDICTION_MIN_COUNT = 3

        /** Keep several common endings after the last two words, in order of frequency. */
        internal fun strongCompletions(
            table: NgramIndex,
            history: String,
            typed: String,
            max: Int,
            known: (String) -> Boolean,
        ): List<String> {
            val matches = table.topContinuations(history, CONTEXT_COMPLETION_SCAN, typed)
            if (matches.isEmpty() || max <= 0) return emptyList()
            return buildList {
                for (word in matches) {
                    if (!known(word)) continue
                    if (table.countOf("$history $word") < IN_WORD_PREDICTION_MIN_COUNT) break
                    add(word)
                    if (size == max) break
                }
            }
        }

        /** A longer phrase first, then two words of context, then one. A duplicate costs no slot. */
        internal fun orderContextCompletions(
            deep: List<String>,
            blessed: List<String>,
            max: Int,
            phrase: String? = null,
        ): List<String> {
            if (max <= 0) return emptyList()
            val out = LinkedHashSet<String>()
            if (phrase != null) out.add(phrase)
            for (candidate in deep) {
                if (out.size >= max) break
                out.add(candidate)
            }
            for (candidate in blessed) {
                if (out.size >= max) break
                out.add(candidate)
            }
            return out.toList()
        }

        internal fun isAtPredictionPoint(textBeforeCursor: String, phantomSpacePending: Boolean): Boolean {
            if (!textBeforeCursor.endsWith(" ") && !phantomSpacePending) return false
            val last = textBeforeCursor.lastOrNull { !it.isWhitespace() || it == '\n' || it == '\r' }
            return last != null && last !in SENTENCE_ENDINGS
        }

        /**
         * Whether the dictionary has any business judging [word] at all (issue #309).
         *
         * A word with a digit in it is a version, a model number, a code — top10, covid19, mp3 — and every
         * one of those is exactly one deletion away from a very common word. So the edit-distance corrector
         * offers to delete the digit, and on the classic gate it does so silently: nothing in the dictionary
         * starts with `top1`, so `hadCandidatesBefore` is false by construction and the swap is allowed.
         * `top10` came out as `top0`, because typing the second digit is what collected the correction the
         * first digit had already earned.
         *
         * [spell] has refused these words since it was written; the same refusal belongs on the suggestion
         * side, and having it in one place is what keeps the two from drifting apart again.
         *
         * Digits, not "anything that isn't a letter": an apostrophe is part of *don't*, and correcting
         * *dont* to it is a fix worth making (issue #212).
         *
         * An address is refused for exactly the same reason, and it became urgent the moment [WordRun]
         * let one stay in one piece (issue #318): while `mail@` is being composed it is one deletion away
         * from `mail`, so the edit-distance corrector offers to throw the `@` away — and on the classic
         * gate it does so silently, because nothing in the dictionary starts with `mail@`. That is
         * `top10` → `top0` again with a separator instead of a digit. The web prefixes go with it, and
         * the same refusal keeps [spell] from underlining every address in red.
         */
        internal fun isDictionaryJudgeable(word: String): Boolean =
            word.none { it.isDigit() || it in RUN_PUNCTUATION } &&
                !WordRun.isWebPrefixed(word) && !isLongOption(word)

        /** The characters that only ever hold an address together — never a word the dictionary knows. */
        private const val RUN_PUNCTUATION = "@_+:/"

        /** Those before which a path or a link goes on: `r/`, `site.com/`, `?q=`. */
        private const val ADDRESS_MARKS = "/\\=&"

        /**
         * Whether [word], after [before], is written that way on purpose, so that no rule may correct it or
         * change its case at Space (keyboards project, phase 4a, rule 1): a handle or a hashtag (`@dana`,
         * `#monday`); a word in capitals or in mixed case (`JSON`, `iOS`, `GitHub`); one with a digit; one held
         * together by a mark other than an apostrophe (`package.json`, `node.js`); one that is only the rest of
         * what was begun before a mark (`f*cking`, `[P]rivate`). Each is a common word or two away from one, and
         * phase 2's preview turned `JSON` into `Son` and `@dana` into `@Dana`. The strip still offers what the
         * rules find.
         *
         * In every language: a Persian or Urdu word held together by a zero-width non-joiner counts as such a
         * token, and so does a word typed in capitals, which German and French spelling restoration leave alone
         * as well (`FUR` stays, where it used to become `Für`).
         */
        internal fun isProtectedToken(word: String, before: CharSequence): Boolean =
            isTag(before) || goesOnAfterMark(before) ||
                word.drop(1).any { it.isUpperCase() } ||
                word.any { it.isDigit() || !DictFold.isWordChar(it) && it != '\'' && it != '’' }

        /**
         * Whether [typed] is [word] but for one letter whose key lies against Shift, which was hit instead: the letter
         * is missing and the next one is a capital, as in `thT`, `PleSe` and `ThursdY`.
         */
        internal fun isShiftHitFor(word: String, typed: String): Boolean {
            val at = typed.indices.drop(1).singleOrNull { typed[it].isUpperCase() } ?: return false
            if (typed.length < 3) return false
            val beside = KeyProximityInfo.snapshot()?.besideShift.orEmpty()
            return beside.any { word.equals(typed.substring(0, at) + it + typed.substring(at), ignoreCase = true) }
        }

        /**
         * Whether what follows [before] goes on what a letter and a mark began there: the `cking` of `f*cking`, the
         * `rivate` of `[P]rivate`, the `s` of `movie(s)`, the `innen` of `Kolleg*innen`. Not after a mark that ends a
         * word, where a space was forgotten ("yes,teh").
         */
        private fun goesOnAfterMark(before: CharSequence): Boolean {
            val until = before.indexOfLast { it !in MARKS_IN_WORDS }
            return until in 0 until before.length - 1 && before[until].isLetter()
        }

        private const val MARKS_IN_WORDS = "*()[]{}$&+=<>|\\^"

        /** Whether what follows [before] is a handle or a hashtag. */
        private fun isTag(before: CharSequence): Boolean = before.lastOrNull().let { it == '@' || it == '#' }

        /**
         * Whether the word after [before] has no other word in front of it on its line. The bullet, number or box of a
         * list item is none (`- milk`, `2. milk`, `[ ] milk`).
         */
        internal fun isAloneOnItsLine(before: CharSequence): Boolean =
            before.takeLastWhile { it != '\n' }.none { it.isLetter() }

        /**
         * Whether the word after [before] begins a sentence, as Android's auto-capitalisation reads it
         * (`TextUtils.getCapsMode`): at the start of the field or of a line, or after `.`, `!` or `?` and a space.
         * Opening quotes and brackets right before the word are passed over, and so are closing ones right after
         * the mark. As there, a full stop after a word with a dot inside (`e.g.`, `U.S.`) ends no sentence. Nor
         * does a title's (keyboards project, phase 4a, rule 6): the name in "Ms. Rafuse" stands in mid-sentence,
         * and is left alone as names there are. A title counts as written and as a whole word: "the 1st." and
         * "200 ms." end sentences.
         *
         * With [orMaybe], a colon, an emoji or an emoticon and a space count too: people often begin a sentence
         * there ("Note: Their", "Great 🎉 Thanks"), though Android does not capitalise it. The rules that leave a
         * name alone ask with it (rules 2 and 5).
         */
        internal fun startsSentence(before: CharSequence, orMaybe: Boolean = false): Boolean {
            fun opening(c: Char) = c == '"' || c == '\'' || c.category == CharCategory.START_PUNCTUATION
            fun closing(c: Char) = c == '"' || c == '\'' || c.category == CharCategory.END_PUNCTUATION
            var i = before.length
            while (i > 0 && opening(before[i - 1])) i--
            var j = i
            while (j > 0 && (before[j - 1] == ' ' || before[j - 1] == '\t')) j--
            if (j == 0 || before[j - 1] == '\n') return true
            // Anywhere else a space has to come first.
            if (i == j) return false
            if (orMaybe && mayBeginSentenceAfter(before.subSequence(0, j))) return true
            while (j > 0 && closing(before[j - 1])) j--
            val mark = before.getOrNull(j - 1)
            if (mark == '!' || mark == '?') return true
            if (mark != '.') return false
            val word = before.subSequence(0, j - 1).takeLastWhile { it.isLetter() }.toString()
            val wordStart = j - 1 - word.length
            val after = before.getOrNull(wordStart - 1)
            return after != '.' && (word !in TITLES || after?.isDigit() == true)
        }

        /**
         * Whether the word after [before] is one people begin a sentence with: where one starts or may start
         * ([startsSentence]), and after a comma, a semicolon or dots, where people go on with the same words: "Haha,
         * did you", "ok... hey". Not in a list, whose items are things and no sentences.
         */
        internal fun startsClause(before: CharSequence): Boolean {
            if (startsListItem(before)) return false
            if (startsSentence(before, orMaybe = true)) return true
            val text = before.trimEnd(' ')
            return text.length < before.length && (text.last() in ",;…" || text.endsWith(".."))
        }

        /** Whether a list item begins after [before]: behind its number, or below a colon or a line of few words. */
        private fun startsListItem(before: CharSequence): Boolean {
            val line = before.takeLastWhile { it != '\n' }
            if (LIST_NUMBER.matches(line)) return true
            if (line.isNotBlank() || line.length == before.length) return false
            val above = before.dropLast(line.length + 1).takeLastWhile { it != '\n' }.trim()
            if (above.endsWith(':')) return true
            return above.isNotEmpty() && above.last().isLetterOrDigit() && above.count { it == ' ' } < LIST_ITEM_WORDS
        }

        private val LIST_NUMBER = Regex("""\s*\d+[.)] *""")

        /** The most words a line has that is taken for an item of a list. */
        private const val LIST_ITEM_WORDS = 3

        /** Titles, as written, whose full stop ends the abbreviation and not the sentence. */
        private val TITLES = setOf("Mr", "Ms", "Mrs", "Dr", "St")

        /** Whether [text] ends in a colon, an emoji or an emoticon, after which people often begin a sentence. */
        private fun mayBeginSentenceAfter(text: CharSequence): Boolean {
            if (text.endsWith(':')) return true
            val token = text.takeLastWhile { !it.isWhitespace() }.toString()
            if (token in EMOTICONS) return true
            // The last code point that is not a variation selector, a joiner, a skin tone or a keycap.
            var end = token.length
            while (end > 0) {
                val cp = Character.codePointBefore(token, end)
                val type = Character.getType(cp)
                if (cp == 0xFE0E || cp == 0xFE0F || cp == 0x200D || type == Character.MODIFIER_SYMBOL.toInt() ||
                    type == Character.ENCLOSING_MARK.toInt()
                ) {
                    end -= Character.charCount(cp)
                    continue
                }
                return type == Character.OTHER_SYMBOL.toInt()
            }
            return false
        }

        private val EMOTICONS = setOf(
            ":)", ":-)", ":(", ":-(", ":D", ":-D", ";)", ";-)", ":P", ":-P", ":p", ":-p", ":/", ":-/", ":O", ":o",
            ":'(", ":]", "<3", "xD", "XD", "^^", "^_^",
        )

        /**
         * The form [word] must take in a language that always capitalises it, or null (issue #333).
         *
         * This is for words a language capitalises
         * *wherever they stand*, which is a much stronger claim than "the dictionary spells it this
         * way". English "I" and its contractions qualify. A German noun does not — it is capitalised because of what it
         * is, which the dictionary already records, and the noun path in [suggest] handles it.
         *
         * The language check is what makes the rule safe rather than merely useful. Polish writes `i`
         * for *and* and Italian uses it as a plural article; both are among the commonest words in
         * those languages, and both would be visibly wrecked by an unguarded rule.
         */
        private val englishPronounForms = setOf("i", "i'm", "i've", "i'll", "i'd", "i’m", "i’ve", "i’ll", "i’d")

        // Days and months are capitalised wherever they stand in English, but the bundled English word
        // list stores them in lower case, so the dictionary-capital path never sees them. "may", "march"
        // and "august" are ordinary words as well, so they are left as typed.
        private val englishAlwaysCapitalized = setOf(
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "january", "february", "april", "june", "july", "september", "october", "november", "december",
        )

        internal fun standaloneCapitalizationIn(word: String, language: String): String? = when {
            !language.equals("en", ignoreCase = true) -> null
            word in englishPronounForms -> "I" + word.substring(1)
            word in englishAlwaysCapitalized -> word.replaceFirstChar { it.uppercaseChar() }
            else -> null
        }

        /**
         * Whether [word] (lowercase) is as usual with a capital as without in [language], while its
         * dictionary entry is the small one: nothing about it says which a dictation opening with it in
         * the middle of a sentence meant, so it keeps the capital its provider gave it (#476). German formal
         * address, and „Guten Morgen“ — measured on the emulator as „Ich glaube, sie kommen“ and „Guten
         * morgen“ before this list (2026-11-11). The bigram table cannot decide it: it is stored small.
         * A language with a measured list beside its dictionary has that as well ([mixedCaseFor]).
         */
        internal fun capitalAlsoUsualIn(word: String, language: String): Boolean =
            language.equals("de", ignoreCase = true) && word in GERMAN_CAPITAL_ALSO_USUAL

        private val GERMAN_CAPITAL_ALSO_USUAL =
            setOf("sie", "ihnen", "ihr", "ihre", "ihrem", "ihren", "ihrer", "ihres", "morgen")

        // `may` and `march` are the month after these words and nothing else: of 446 such places in Tatoeba's sentences
        // and in people's posts, 441 have the capital, and the other five are the month as well, typed small. `chile` is
        // the country after some, and elsewhere as often a pepper, or how people in the American South write `child`.
        private val BEFORE_A_MONTH = setOf("in", "of", "on", "since", "until")
        private val BEFORE_A_COUNTRY = setOf("in", "of", "from", "to")
        private val NAMES_AFTER = mapOf("may" to BEFORE_A_MONTH, "march" to BEFORE_A_MONTH, "chile" to BEFORE_A_COUNTRY)

        /** Whether [word], small in the word list, is a month or a country by the word before it: "in may", "from chile". */
        internal fun isNameAfter(previousWord: String?, word: String): Boolean =
            NAMES_AFTER[word]?.contains(previousWord) == true

        /**
         * Context-score function for the English corrector (keyboards project, phase 3): how expected a candidate
         * is after [context], the words before it (oldest first, folded), in nats on [TouchScoring]'s scale
         * ([CorrectionReaders.Tuning.context]).
         *
         * The triple when the table saw it at least [CorrectionReaders.Tuning.tripleMinCount] times, else the
         * pair, else nothing. Each is divided by how often the whole corpus follows its history with any word,
         * [totals], so the score says how expected the word is *here* rather than how common the pair is: "of the"
         * is common because "the" is, and the prior has already counted that. The tables keep only their
         * commonest rows, so their own rows would undercount that total, by 2.8 times at the median.
         *
         * Each candidate is looked up once per function: the readers and the decision ask about the same few
         * words many times over within one keystroke.
         */
        internal fun contextScore(
            context: List<String>,
            bigrams: NgramIndex,
            trigrams: NgramIndex,
            totals: NgramIndex,
            tuning: CorrectionReaders.Tuning,
        ): (String) -> Double {
            val prev = context.lastOrNull() ?: return { 0.0 }
            val pairTotal = if (bigrams.isEmpty) 0L else totals.countOf(prev)
            val deep = if (context.size >= 2 && !trigrams.isEmpty) context.takeLast(2).joinToString(" ") else null
            val deepTotal = deep?.let { totals.countOf(it) } ?: 0L
            if (pairTotal <= 0L && deepTotal <= 0L) return { 0.0 }
            val seen = HashMap<String, Double>()
            return { cand ->
                seen.getOrPut(cand) {
                    val triple = if (deepTotal > 0L) trigrams.countOf("$deep $cand") else 0L
                    val p = when {
                        triple >= tuning.tripleMinCount -> triple.toDouble() / deepTotal
                        pairTotal > 0L -> bigrams.countOf("$prev $cand").toDouble() / pairTotal
                        else -> 0.0
                    }
                    tuning.context(p)
                }
            }
        }

        // Legacy ISO-639 codes that java.util.Locale still reports; map them to the modern code the
        // dictionary files use.
        private val LANG_ALIASES = mapOf("iw" to "he", "in" to "id", "ji" to "yi")

        fun normalizeLang(language: String): String {
            val l = language.lowercase()
            return LANG_ALIASES[l] ?: l
        }
    }

    // A normal request and a private one can run concurrently on the same provider.
    private class PrivateTyping : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<PrivateTyping>
    }

    internal suspend fun <T> inSession(private: Boolean, action: suspend () -> T): T =
        if (!private || coroutineContext[PrivateTyping] != null) action() else withContext(PrivateTyping()) { action() }

    private val prefs get() = host.prefs

    /**
     * The numbers the English corrector runs on beside the weights of its decision, [CorrectionReaders.Tuning]'s
     * defaults in the app. The development replay moves each in turn to show how much hangs on it (keyboards project,
     * phase 3).
     */
    internal var tuning = CorrectionReaders.Tuning()

    /** Set by the tool that fits the weights: called with everything English's corrector weighed for a word. */
    internal var onOutcome: ((CorrectionDecision.Outcome) -> Unit)? = null

    /** What it last put forward for a word, for the tests to read; nothing else does. */
    @Volatile
    internal var lastDecision: AutoCommitGate.Decision? = null

    /** What word learning asks about a word that has just ended ([learnTypedWord]). */
    internal val slipOddsSeen = RecentSlipOdds()
    internal val stripChoices by lazy { host.stripChoices ?: StripChoices() }

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // For callers of the provider's separate word-list and frequency methods. The swipe scorer
    // keeps each language's own frequencies together with its words in GlideVocabulary.
    @Volatile
    private var glideUserWords: Pair<String, Map<String, Int>>? = null

    /** Require a common whole word and at least one unknown fragment. Respect words deliberately typed apart. */
    private fun joinedSpelling(left: String, right: String, before: String, index: LowerIndex): String? {
        if (left.length < 3 || right.length < 3 || left.length + right.length !in 7..20 ||
            right.any { it !in 'a'..'z' } || left.lowercase().any { it !in 'a'..'z' } ||
            !standsAlone(before) || isProtectedToken(left, before) || hasCapitalInSentence(left, before) || inCodeSpan(before)
        ) return null
        val first = left.lowercase()
        val key = first + right
        if (index.placeOf(key) !in 0..19_999 || !mayBringUp(key, "en") || AutoCommitGate.isTaboo(key)) return null
        if (first in index.freq && right in index.freq) return null
        if (index.canonical[key] != key || EnglishTypingCorrections.apart(key) != null ||
            standsBefore("$left $right", before)
        ) return null
        return left + right
    }

    private val phrases by lazy {
        runCatching { NgramIndex.parse(host.assetText("ime/dict/en_phrases.tsv")) }.getOrDefault(NgramIndex.EMPTY)
    }

    private val longWords = guardedByLock { mutableMapOf<LowerIndex, LongSpellings>() }

    private suspend fun longSpellings(subtype: Subtype, index: LowerIndex): LongSpellings =
        longWords.withLock { cache ->
            cache[index] ?: LongSpellings(rankedWordsFor(subtype)).also {
                cache.clear()
                cache[index] = it
            }
        }

    /** Keep the longest unbroken history first. These counts never authorize an automatic edit. */
    private fun phraseOffers(content: EditorContent, index: LowerIndex): List<String> {
        if (index.lang != "en" || host.isAddressField()) return emptyList()
        val previous = previousWordsOf(content, index, 4, stopAtLineBreak = true)
        if (previous.size < 3) return emptyList()
        return (previous.size downTo 3).flatMap { n ->
            val prefix = (n + 1).toString() + " " + previous.takeLast(n).joinToString(" ")
            phrases.topContinuations(prefix, 5)
        }.distinct().filter { it in index.freq && mayBringUp(it, "en") && !AutoCommitGate.isTaboo(it) }
    }

    /** What ships in the APK: the word lists of the languages in [bundledDictLangs], and the tables for English. */
    private val packs = if (host is AppHost) {
        LearnedWordsStore.englishTables(host.appContext)
    } else {
        PackedTables(host::openAsset)
    }

    // Word→frequency dictionaries cached per language (issue #127, glide typing phase 2). Each downloaded
    // <lang>.json maps a word to a frequency in [128,255]. What is kept by language here and below is for these lists
    // alone: one that ships is found in [packedWordsFor] with all of it.
    private val wordDataByLang = guardedByLock { mutableMapOf<String, Map<String, Int>>() }

    /**
     * The languages whose list could not be read: they do without until [warm] tries again, so that a file which is
     * broken for good is not read at every key press.
     */
    private val unreadableLists: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // Per-language word list sorted by frequency (descending), so prefix completion can scan the most
    // frequent words first and stop early. Built lazily from the word data and cached.
    private val rankedWordsByLang = guardedByLock { mutableMapOf<String, List<String>>() }

    // Fold keys aligned with rankedWordsByLang, for languages whose lookup spelling differs (issue #265).
    private val rankedFoldKeysByLang = guardedByLock { mutableMapOf<String, List<String>>() }

    // Languages whose word list ships in the APK, listed once.
    private val bundledDictLangs: Set<String> by lazy {
        runCatching { host.bundledDictLangs() }.getOrNull().orEmpty().ifEmpty { setOf(FALLBACK_LANG) }
    }

    // Resolved (subtype language → dictionary language) cache, so the glide classifier's per-word
    // frequency lookups don't hit the filesystem. Cleared on preload so a newly downloaded dictionary is
    // picked up on the next subtype activation.
    private val resolvedDictLang = ConcurrentHashMap<String, String>()

    /** Whether a language's word list is a downloaded one, kept and cleared as [resolvedDictLang] is. */
    private val listIsDownloaded = ConcurrentHashMap<String, Boolean>()

    /** Whether a dictionary (downloaded or bundled) exists for [lang]. */
    private fun hasDict(lang: String): Boolean =
        host.isDownloaded(lang) || lang in bundledDictLangs

    /**
     * The dictionary language to use for [subtype], or null when there is none.
     *
     * This used to answer English for any language without a dictionary of its own (issue #265), which is
     * the worst of the three possible answers. Typing Arabic, every word came back unknown, the spell
     * checker underlined the entire language, and the distance-2 fallback ground through ~500,000 string
     * allocations per keystroke over the Latin alphabet to find nothing it could ever have found. Worse for
     * the languages that *are* written in Latin: an English dictionary does not merely fail to help
     * Finnish, it actively corrects Finnish into English.
     *
     * Null instead means no suggestions, no autocorrect, no red underline — a state the provider contract
     * explicitly allows (see SuggestionProvider.suggest) and the one the Han provider already uses when its
     * language pack is missing.
     */
    private fun dictLangFor(subtype: Subtype): String? {
        val subLang = normalizeLang(subtype.primaryLocale.language)
        // ConcurrentHashMap cannot hold a null value, and a language code is never blank, so the empty
        // string stands in for "looked, found nothing".
        val resolved = resolvedDictLang.getOrPut(subLang) {
            if (subLang.isNotBlank() && hasDict(subLang)) subLang else NO_DICT
        }
        return resolved.takeIf { it != NO_DICT }
    }

    /**
     * Ensures the glide dictionary for [subtype]'s language downloads on first use (issue #127), and its
     * bigram file with it.
     *
     * A bundled language must not be skipped outright: only English ships bigrams as an asset, so German —
     * whose word list is bundled — used to return here and never fetch `de_bigrams.txt` at all. The context
     * model was silently missing for it, and next-word prediction (#245) had nothing to work with.
     */
    private fun maybeDownloadDict(subtype: Subtype) {
        val lang = normalizeLang(subtype.primaryLocale.language)
        if (lang.isBlank()) return
        host.ensureDownloaded(lang, dictBundled = lang in bundledDictLangs)
    }

    /** The word list that ships for [lang], or null where there is none, or a downloaded one is used in its place. */
    private suspend fun packedWordsFor(lang: String): PackedWords? {
        if (lang !in bundledDictLangs || listIsDownloaded.getOrPut(lang) { host.isDownloaded(lang) }) return null
        return packs.words(lang)
    }

    /** Loads (and caches) the word→frequency map for [subtype]'s resolved dictionary language. */
    private suspend fun wordDataFor(subtype: Subtype): Map<String, Int> =
        dictLangFor(subtype)?.let { wordDataForLang(it) }.orEmpty()

    /**
     * Loads (and caches) the word→frequency map for a specific dictionary [lang], or an empty map if it
     * cannot be read.
     *
     * The runCatching is load-bearing since issue #265: [Host.dictText] throws where nothing was downloaded, and it
     * was the English fallback that used to keep that from ever happening. It now can — a dictionary deleted between
     * the resolve and the read, or one that ships and could not be read — and an empty map is the honest answer.
     */
    private suspend fun wordDataForLang(lang: String): Map<String, Int> {
        packedWordsFor(lang)?.let { return it.byWord }
        return wordDataByLang.withLock { cache ->
            cache[lang] ?: if (lang in unreadableLists) {
                emptyMap()
            } else {
                runCatching { WordListText.parse(host.dictText(lang)) }.getOrDefault(emptyMap())
                    .also { if (it.isEmpty()) unreadableLists.add(lang) else cache[lang] = it }
            }
        }
    }

    /**
     * v3 (phase 5): the words Hunspell en_US or en_GB accepts that the English list leaves out, of four letters or
     * more, as Hunspell spells them (from tools/glide-dict/generate_rare_forms.py); null when they could not be read.
     * That a word is one of them speaks for leaving it as typed ([CorrectionOdds.asTyped]), and (phase 7) none of them
     * is read as two words typed as one.
     */
    private val englishRareForms: PackedStrings? get() = packs.fixes?.rareForms

    /** Whether [englishCorrections] knows [word] as a misspelling. */
    private fun isMisspelling(word: String): Boolean = EnglishTypingCorrections.correctionFor(
        word, language = "en", autoCapitalize = false, englishCorrections.fixes, englishCorrections.lowerCaseOnly,
    ) != null

    /** Whether [word], after [before], is one of [englishRareForms]: as typed, or in lower case at a sentence start. */
    private fun isRareForm(word: String, before: CharSequence): Boolean {
        val forms = englishRareForms ?: return false
        if (forms.placeOf(word) >= 0) return true
        val lower = word.lowercase()
        return lower != word && word.drop(1) == lower.drop(1) && startsSentence(before) && forms.placeOf(lower) >= 0
    }

    /** The spellings the English list lacks that people mean; none where they could not be read. */
    private val englishLeftAsTyped: LeftAsTyped get() = packs.leftAsTyped ?: LeftAsTyped.EMPTY

    /**
     * v3: [EnglishTypingCorrections]' own entries over the bundled table of common English misspellings, with the
     * misspellings it answers only in lower case (phase 4a). A table that cannot be read leaves the hand-picked entries
     * on their own, which is all there was before.
     */
    private val englishCorrections: EnglishTypingCorrections.Table
        get() = packs.fixes?.corrections ?: EnglishTypingCorrections.HAND_PICKED

    /**
     * v3 (phase 3): how often the whole corpus follows each history of the English context tables with a word,
     * for [contextScore]; empty when it cannot be read, which leaves English without context rather than with a wrong
     * one.
     */
    private val englishHistoryTotals: NgramIndex get() = packs.context?.totals ?: NgramIndex.EMPTY

    /**
     * v3 (apostrophe pairs): the window table [ApostrophePairs] weighs a plain word's two forms by, or null until it is
     * read. Read in a job of its own ([readApostropheTables]), which [warm] starts last and never waits for. Until the
     * table is in — and where it cannot be read, until a later [warm] reads it — the pairs are skipped, never waited
     * for: the plain words are left as typed, but for Space's restoration of `can't` and `won't`.
     */
    @Volatile
    private var englishApostrophes: NgramCounts? = null

    @Volatile
    private var apostropheTablesRead: Job? = null

    private val apostropheTablesLock = Any()

    /**
     * Starts reading the apostrophe pairs' table ([englishApostrophes]) once, and returns the job reading it: what
     * [warm] starts, and a test or the replay waits for.
     */
    internal fun readApostropheTables(): Job = synchronized(apostropheTablesLock) {
        apostropheTablesRead ?: ioScope.launch {
            val table = packs.apostrophes?.takeIf { !it.isEmpty }
            englishApostrophes = table
            // A reading that failed, short of memory at start-up say, is tried again by the next [warm].
            if (table == null) synchronized(apostropheTablesLock) { apostropheTablesRead = null }
        }.also { apostropheTablesRead = it }
    }

    /** Whether the reading of the apostrophe pairs' table has been started ([readApostropheTables]), for a test. */
    internal val apostropheTablesStarted: Boolean get() = apostropheTablesRead != null

    /** Whether the apostrophe pairs decide these words: switched on, and their table read. */
    private val apostrophesDecide: Boolean get() = tuning.apostrophePairs && englishApostrophes != null

    // Context model. Per-language "w1 w2" -> count and "w1 w2 w3" -> count tables, read from a
    // downloaded <lang>_bigrams.txt / <lang>_trigrams.txt. A language without a file gets [NgramIndex.EMPTY] and
    // context simply doesn't apply. English has none here: its two and [englishHistoryTotals] were counted from the
    // same text and only make sense together, so they ship as one ([PackedContext]) and no file takes their place.
    //
    // The bigram table re-ranks corrections by the previous word AND feeds prediction; the trigram
    // table (issue #334) fed prediction only — see [nextWordPredictions] — until the corrector learned to
    // weigh context as a share of what follows the words before (keyboards project, phase 3,
    // [contextScore]), where two words back off to one.
    private val bigramsByLang = guardedByLock { mutableMapOf<String, Bigrams>() }
    private val trigramsByLang = guardedByLock { mutableMapOf<String, NgramIndex>() }

    /**
     * The bigram table and, for the one language that needs it, the per-word counts the apostrophe
     * restoration reads out of the same text ([ElisionEvidence]).
     *
     * Together rather than in two caches because the file is 2.4 MB and reading it twice to answer two
     * questions about the same sentences would be the only cost either of them has.
     */
    private class Bigrams(val index: NgramIndex, val elisions: Map<String, Int>) {
        companion object {
            val EMPTY = Bigrams(NgramIndex.EMPTY, emptyMap())
        }
    }

    private suspend fun bigramDataFor(subtype: Subtype): Bigrams {
        val lang = dictLangFor(subtype) ?: return Bigrams.EMPTY
        return bigramsByLang.withLock { cache ->
            cache[lang] ?: run {
                val text = host.tableText(lang, "bigrams")
                val fold = if (DictFold.hasNonTrivialFold(lang)) { key: String -> DictFold.foldKey(lang, key) } else null
                Bigrams(
                    index = text?.let { runCatching { NgramIndex.parse(it, fold) }.getOrNull() } ?: NgramIndex.EMPTY,
                    elisions = if (lang != ELISION_LANG || text == null) {
                        emptyMap()
                    } else {
                        runCatching { ElisionEvidence.parse(text) { key -> DictFold.foldKey(lang, key) } }
                            .getOrDefault(emptyMap())
                    },
                ).also { cache[lang] = it }
            }
        }
    }

    private suspend fun bigramsFor(subtype: Subtype): NgramIndex =
        if (dictLangFor(subtype) == "en") packs.context?.pairs ?: NgramIndex.EMPTY else bigramDataFor(subtype).index

    /**
     * How often each apostrophe form and its apostrophe-less spelling appear in [subtype]'s corpus.
     *
     * Empty for every language but French, and empty for French too when the bigram file never arrived —
     * it is a best-effort download ([GlideDictionaryManager.ensureDownloaded]). Both cases leave the
     * restoration exactly as it was before there was one: suggestions only, nothing swapped in.
     *
     * The language is checked before the table is touched, because this is asked on every keystroke and
     * the bigram file is otherwise only read once there is a word of context — no other language should
     * start paying for its 2.4 MB one word earlier than it used to.
     */
    private suspend fun elisionsFor(subtype: Subtype): Map<String, Int> =
        if (dictLangFor(subtype) != ELISION_LANG) emptyMap() else bigramDataFor(subtype).elisions

    private suspend fun trigramsFor(subtype: Subtype): NgramIndex {
        val lang = dictLangFor(subtype) ?: return NgramIndex.EMPTY
        if (lang == "en") return packs.context?.triples ?: NgramIndex.EMPTY
        return trigramsByLang.withLock { cache ->
            cache[lang] ?: loadTable(lang, "trigrams").also { cache[lang] = it }
        }
    }

    /**
     * Read one context table.
     *
     * The file stores its keys lowercased; the lookup happens in fold space, so a language with
     * non-trivial folding has to fold the keys on the way in or no key would ever match. Folding the
     * whole key at once is safe — every fold passes the separating spaces through untouched — and
     * [NgramIndex.parse] re-sorts afterwards, because folding can reorder keys and collide them.
     */
    private fun loadTable(lang: String, kind: String): NgramIndex = runCatching {
        val text = host.tableText(lang, kind) ?: return NgramIndex.EMPTY
        val fold = if (DictFold.hasNonTrivialFold(lang)) { key: String -> DictFold.foldKey(lang, key) } else null
        NgramIndex.parse(text, fold)
    }.getOrDefault(NgramIndex.EMPTY)

    /**
     * The [n] words right before the one being composed, folded, oldest first — the context the
     * prediction and the corrector condition on.
     *
     * The walk stops at anything that is not a word character or an apostrophe, so it never crosses a
     * comma, a digit or a full stop; with [stopAtLineBreak], as the English corrector reads it (keyboards
     * project, phase 3), not a line break either, which no table pairs across. The tables themselves count
     * pairs across a comma or a full stop inside a sentence (`ngramcount.windows`), pairs this walk never
     * looks up. Whether a *prediction* may be offered at all is a separate question and stays in
     * [isAtPredictionPoint], so that widening this walk can never quietly start predicting across the end
     * of a sentence.
     */
    private fun previousWordsOf(
        content: EditorContent,
        index: LowerIndex,
        n: Int,
        stopAtLineBreak: Boolean = false,
    ): List<String> =
        wordsBefore(content.textBeforeSelection.removeSuffix(content.composingText), index, n, stopAtLineBreak)

    /**
     * The [n] words at the end of [text], folded, oldest first, by the walk [previousWordsOf] describes: also asked
     * of the text before a word one word back, which a revision weighs ([revisionBefore]).
     */
    private fun wordsBefore(text: String, index: LowerIndex, n: Int, stopAtLineBreak: Boolean = false): List<String> {
        var before = text
        val out = ArrayList<String>(n)
        while (out.size < n) {
            val trimmed = before.trimEnd()
            // v3 (phase 3): for the English corrector a line break ends the words before, as a full stop does.
            if (stopAtLineBreak && before.substring(trimmed.length).any { it == '\n' || it == '\r' }) break
            before = trimmed
            val word = before.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
            if (word.isEmpty()) break
            before = before.dropLast(word.length)
            val folded = index.fold(word)
            if (folded.isEmpty()) break
            out.add(folded)
        }
        return out.asReversed()
    }

    /** What stands before a word typed after [text]: up to [count] words, or a sentence's start. */
    private fun placeAfter(text: CharSequence, index: LowerIndex, count: Int = 2): List<String> =
        wordsBefore(text.toString(), index, count, stopAtLineBreak = true)
            .ifEmpty { if (startsClause(text)) WordChance.SENTENCE_START else emptyList() }

    /** The word right before the one being composed, folded — the context for the bigram model. */
    private fun previousWordOf(content: EditorContent, index: LowerIndex): String? =
        previousWordsOf(content, index, 1).firstOrNull()

    /**
     * Context-score function for [correctionsFor]: boosts candidates that commonly follow [prevWord]. Every
     * language but English, which uses [contextScoreFor] (keyboards project, phase 3).
     */
    private fun bigramContextScore(prevWord: String?, bigrams: NgramIndex): (String) -> Double {
        if (prevWord == null || bigrams.isEmpty) return { 0.0 }
        return { cand -> CONTEXT_WEIGHT * ln((bigrams.countOf("$prevWord $cand") + 1L).toDouble()) }
    }

    /** [contextScore] for English, whose tables are only read once there is a word before (phase 3). */
    private suspend fun contextScoreFor(subtype: Subtype, context: List<String>): (String) -> Double =
        if (context.isEmpty()) {
            { 0.0 }
        } else {
            val trigrams = if (context.size >= 2) trigramsFor(subtype) else NgramIndex.EMPTY
            contextScore(context, bigramsFor(subtype), trigrams, englishHistoryTotals, tuning)
        }

    /** How probable English's words are, by the tables. */
    private fun wordChances(index: LowerIndex, withContext: Boolean = true): WordChance {
        val tables = if (withContext) packs.context else null
        return WordChance(
            placeOf = index::placeOf,
            pairs = tables?.pairs ?: NgramIndex.EMPTY,
            triples = tables?.triples ?: NgramIndex.EMPTY,
            totals = tables?.totals ?: NgramIndex.EMPTY,
        )
    }

    /**
     * How far two keys lie apart, squared: in English as on a phone held upright, however this one is held
     * ([KeyProximityInfo.Layout.heldUpright]).
     */
    private fun keyDistances(lang: String): (Char, Char) -> Float? =
        if (lang == "en") {
            { a, b -> KeyProximityInfo.snapshot()?.heldUpright?.sqDistanceBetween(a, b) }
        } else {
            KeyProximityInfo::normSqDistance
        }

    /**
     * For two words typed as one ([CorrectionReaders.splits], keyboards project, phase 7), what
     * [CorrectionDecision.decide] asks of such a reading of [word], after [before]: how much the word before them, the
     * last of [context], and the first word expect the second — the triple, else the pair, as [contextScore] reads
     * it — or null, where the word is not to be split:
     *  - it stands earlier in the field, typed so or put back ([standsBefore]);
     *  - Hunspell accepts it ([isRareForm]): `seethe` is no "see the";
     *  - it stands in a code span ([inCodeSpan]): `sizeof`;
     *  - the field holds an address ([Host.isAddressField]), which no space can be part of: `bestbuy.com`.
     *
     * The tables are reached only for a word the typed letters begin no word of, the one the decision may split.
     */
    private suspend fun splitContextFor(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: CharSequence,
        context: List<String>,
    ): ((String) -> (String) -> Double)? {
        val beginsWord = (prefixIndexFor(subtype)?.rangeOf(index.fold(word)) ?: 0L) >= 0L
        if (!tuning.weighSplits || beginsWord && word[0] != 'I' || standsBefore(word, before) ||
            isRareForm(word, before) || inCodeSpan(before) || host.isAddressField()
        ) {
            return null
        }
        val bigrams = bigramsFor(subtype)
        val trigrams = if (context.isNotEmpty()) trigramsFor(subtype) else NgramIndex.EMPTY
        return { first ->
            contextScore(listOfNotNull(context.lastOrNull(), first), bigrams, trigrams, englishHistoryTotals, tuning)
        }
    }

    /**
     * What English's corrector makes of [word], a word the list does not hold, after [before] ([CorrectionDecision]),
     * or null without a word list. [context] holds the words before that the tables pair, [contextScore] what they say,
     * and [layout] the keys the taps are measured against.
     */
    private suspend fun decisionOn(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: CharSequence,
        context: List<String>,
        contextScore: (String) -> Double,
        layout: KeyProximityInfo.Layout?,
        own: OwnWords,
        isName: Boolean,
        rules: Rules,
    ): CorrectionDecision.Outcome? {
        val prefixIndex = prefixIndexFor(subtype) ?: return null
        val stillWanted = currentCoroutineContext()
        val folded = index.fold(word)
        // A slur may be a slip of an ordinary word, such as `kike` for `like`.
        val rare = isRareForm(word, before) && !OffensiveWords.neverOffered(word)
        val hitByMistake = englishLeftAsTyped.amongOddWords(folded)
        // Long dictionary words like `categorise` and `repercussion` can lose to a more common
        // neighbour even when every tap was right. Keep the alternative in the strip. The table
        // still flags forms like `corespondent` that people type by mistake.
        val keepRare = rare && folded.length >= CorrectionOdds.LONG_RARE_FORM && !hitByMistake &&
            !isMisspelling(word) && Contractions.of(folded) == null && !AutoCommitGate.isTaboo(folded)
        return CorrectionDecision.decide(
            typed = UnlistedWord(
                word = word,
                folded = folded,
                points = TouchTrace.pointsFor(word),
                layout = layout,
                isRareForm = rare,
                isMeant = isFormMeant(word, before, index) || isFormOfOwn(word, index, own),
                isKnown = keepRare || isKnownSpelling(word, before, index),
                // Not a swear word phones hit by mistake: as a slip it must not stand in the message.
                isHalfKnown = hitByMistake && !AutoCommitGate.isTaboo(word),
                isPossessive = isUnlistedPossessive(word, index),
                isMadeOfWords = isMadeOfWords(word, index),
                isName = isName,
                hasContext = context.isNotEmpty() && englishHistoryTotals.countOf(context.last()) > 0L,
                unknownBefore = unknownBefore(subtype, index, before.toString()),
                isWrittenBefore = standsBefore(word, before) ||
                    WordLearningGate.sightingsOf(learnedSnapshotFor(subtype)?.scoreOfKey(index.fold(word)) ?: 0.0) > 0,
                isInAddress = before.lastOrNull()?.let { it in ADDRESS_MARKS } == true,
            ),
            words = CorrectionDecision.Words(
                index.freq, index.alphabet, prefixIndex, own = own,
                isMeant = englishLeftAsTyped::always,
            ),
            sqDistance = keyDistances(index.lang),
            contextScore = contextScore,
            chance = wordChances(index),
            before = context.ifEmpty { placeAfter(before, index) },
            rules = rules,
            splitContext = splitContextFor(subtype, index, word, before, context),
            tuning = tuning,
            checkCancelled = { stillWanted.ensureActive() },
        )
    }

    /** [unknownShare] of the words before a word, by the list and this user's own words. */
    private suspend fun unknownBefore(subtype: Subtype, index: LowerIndex, textBefore: String): Double {
        val own = userVocabularyFor(subtype)?.lowercase.orEmpty()
        val learned = learnedSnapshotFor(subtype)
        return unknownShare(textBefore) { word ->
            index.fold(word).let { it in index.freq || word in own || (learned?.scoreOfKey(it) ?: 0.0) > 0.0 }
        }
    }

    /**
     * Whether [word] stands in [before], the field's text before it, as a word of its own, in any case (keyboards
     * project, phase 7): typed so, or put back, earlier in the field, it was meant as one word, and is not split.
     */
    private fun standsBefore(word: String, before: CharSequence): Boolean {
        fun inWord(c: Char) = DictFold.isWordChar(c) || c.isDigit() || c == '\'' || c == '’'
        var at = before.indexOf(word, ignoreCase = true)
        while (at >= 0) {
            val end = at + word.length
            if ((at == 0 || !inWord(before[at - 1])) && (end == before.length || !inWord(before[end]))) return true
            at = before.indexOf(word, at + 1, ignoreCase = true)
        }
        return false
    }

    /**
     * What the decision names, a word or two typed as one, each spelled as the list spells it, and the pronoun with its
     * capital while auto-capitalisation is on (keyboards project, phase 7): "and I", "in America".
     */
    private fun asWritten(text: String, index: LowerIndex): String = text.split(' ').joinToString(" ") { part ->
        if (part in englishPronounForms && prefs.correction.autoCapitalization.get()) {
            "I" + part.substring(1)
        } else {
            EnglishTypingCorrections.apart(part) ?: index.canonical[part] ?: part
        }
    }

    /**
     * The word before the composing one, revised once the composing one is finished, when the two words before it,
     * where its taps landed and the word after it together say that it was a slip which spelled another word
     * ([ListedSlips]): `hone` in "I just got hone and". English only, never in a field for addresses, and only a word
     * followed by nothing but spaces and the composing word. Whether both words were typed here and still stand as
     * typed, the keyboard knows and asks (`RevisionTracker`).
     *
     * v3 (apostrophe pairs): the plain words of the pairs, `were` in "Hello, were going", are revised by the pairs
     * alone ([apostropheRevisionOf]), into their contraction or not at all, and left as typed until their tables are
     * read: the sum above knows neither a clause start nor a greeting, which is what speaks for `We're`.
     *
     * The first word of a name of two gets its capital the same way once the last one is there ([NamesOfTwoWords]).
     */
    override suspend fun revisionBefore(
        subtype: Subtype,
        content: EditorContent,
        nextWritten: String?,
    ): WordRevision? {
        val edit = proposedRevision(subtype, content, nextWritten) ?: return null
        // A later word can settle a spelling that Space left open. Respect the same choice here, but
        // never prevent the keyboard from putting back what the user actually typed.
        if (!edit.restoresTyped && !edit.joinsNext && prefs.wordLearningIsOn &&
            coroutineContext[PrivateTyping] == null &&
            (stripChoices.isSuggestionOnly(edit.typed, edit.revised) ||
                edit.correctedFrom != null && stripChoices.isSuggestionOnly(edit.correctedFrom, edit.revised))
        ) return null
        return edit
    }

    /** Keep one side of the hyphen fixed. The other side must have just one spelling a single edit away. */
    private fun compoundPart(
        typed: String,
        index: LowerIndex,
        prefix: TouchBeamDecoder.PrefixIndex,
        left: String = "",
        right: String = "",
        supportsRare: (String) -> Boolean,
    ): String? {
        val whole = left + typed + right
        if (whole.length > WordRun.MAX_LENGTH || whole in index.freq) return null
        if (left.isNotEmpty() && !prefix.anyLongerThan(left)) return null
        val match = CorrectionReaders.distance1(whole, index.alphabet, prefix).singleOrNull {
            it.startsWith(left) && it.endsWith(right) &&
                it.substring(left.length, it.length - right.length).all { ch -> ch in 'a'..'z' }
        } ?: return null
        val part = match.substring(left.length, match.length - right.length)
        val frequency = index.freq[match] ?: return null
        val first = left.isEmpty()
        if (!mayBringUp(match, "en") || !mayBringUp(part, "en") ||
            AutoCommitGate.isTaboo(match) || AutoCommitGate.isTaboo(part)
        ) return null
        if (first && frequency < AUTOCORRECT_MIN_FREQ && englishLeftAsTyped.amongOddWords(typed)) return null
        if (CorrectionReaders.isSwap(typed, part)) return part
        // A short pair may be two sounds ("uh-buh"). Leave endings and plurals such as "one-armer" and
        // "no-brainers" alone. For rare compounds ask for support from the spelling of the part itself.
        if (whole.length <= 6 || part.length < typed.length || !first && part.last() != typed.last() ||
            !CorrectionReaders.isTypingSlip(typed, part, keyDistances("en"))
        ) return null
        // The lowest frequency includes many names, such as "hee-chul" beside "hae-chul".
        if (first && typed.length == 3 && frequency <= 128) return null
        if (frequency < AUTOCORRECT_MIN_FREQ && !supportsRare(part)) return null
        return part
    }

    /** A hyphen delayed a completion like "brick" because "bric-a-brac" was still possible. */
    private fun deferredCompletion(
        earlier: WeighedWord?,
        typed: String,
        next: String,
        index: LowerIndex,
        prefix: TouchBeamDecoder.PrefixIndex,
    ): String? {
        val decision = earlier?.outcome?.decision ?: return null
        val lead = decision.lead
        if (typed.length < 4 || next !in index.freq || !lead.startsWith(typed) || lead.length != typed.length + 1 ||
            !decision.isTakenAt(prefs.correction.autoCorrectStrength.get(), earlier.lead) ||
            !prefix.anyLongerThan("$typed-") || prefix.anyLongerThan("$typed-$next-") ||
            !mayBringUp(lead, "en") || AutoCommitGate.isTaboo(lead)
        ) return null
        return lead
    }

    private fun weighedBeforeHyphen(before: String, written: String, shown: String) =
        weighedWords.firstOrNull {
            it.before.takeLast(SAME_PLACE) == before.takeLast(SAME_PLACE) &&
                (it.word == written || it.outcome.decision?.lead == shown && it.written(shown) == written)
        }

    /** The second part of "nno-profit" can settle the first, even if the hyphen already wrote "no". */
    private suspend fun compoundStart(
        subtype: Subtype,
        index: LowerIndex,
        content: EditorContent,
        untilNext: String,
        next: String,
    ): WordRevision? {
        if (content.offset < 0 || next.length < 2 || next.any { !it.isLetter() } ||
            !TouchTrace.wasFullyTyped(next) || goesOnBehind(content.textAfterSelection) ||
            prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS ||
            !mayChangeUnasked(untilNext)
        ) return null
        val written = untilNext.dropLast(1).takeLastWhile { it.isLetter() }
        val shown = index.fold(written)
        if (written.isEmpty() || "$shown-$next" in index.freq) return null
        val before = untilNext.dropLast(written.length + 1)
        if (!standsAlone(before) || inCodeSpan(before)) return null
        val earlier = weighedBeforeHyphen(before, written, shown)
        val typed = earlier?.word ?: written
        val folded = index.fold(typed)
        if (prefs.wordLearningIsOn && coroutineContext[PrivateTyping] == null && stripChoices.preferred(typed) != null) {
            return null
        }
        if (NameContext.hyphenated(folded, index.fold(next))) {
            if (typed == written || host.tookBack("en", written, typed)) return null
            return WordRevision(written, typed, content.offset + before.length, "-", next, correctedFrom = typed)
        }
        if (next.any { it !in 'a'..'z' }) return null
        val whole = "$folded-$next"
        // The hyphen held a listed fix in case this was a name. Check it again once we know the ending.
        if (typed == written && NameContext.startsName(folded) && next in index.freq) {
            val fix = englishFixFor(typed, subtype, index)
            if (fix != null && !isProtectedToken(typed, before) && !hasCapitalInSentence(typed, before) &&
                mayUseListedFix(typed, before, subtype, index) && !host.tookBack("en", typed) &&
                !isUsersOwnSpelling(whole, subtype)
            ) return WordRevision(typed, fix, content.offset + before.length, "-", next)
        }
        if (folded.length < 3 || folded in index.freq || folded.any { it !in 'a'..'z' } ||
            typed.drop(1) != folded.drop(1) || typed.first().isUpperCase() && !startsSentence(before) ||
            earlier?.firstName == true || isProtectedToken(typed, before) ||
            whole.length > WordRun.MAX_LENGTH || whole in index.freq
        ) return null
        val prefix = prefixIndexFor(subtype) ?: return null
        val match = compoundPart(folded, index, prefix, right = "-$next") {
            (index.freq[it] ?: 0) >= AUTOCORRECT_MIN_FREQ
        }
        val part = match ?: run {
            if (typed != written) return null
            deferredCompletion(earlier, folded, next, index, prefix) ?: return null
        }
        // Keep an earlier completion if the other spelling would just add a different last letter.
        if (written != typed && written.startsWith(typed) && part.startsWith(folded)) return null
        if (staysAsTyped(typed, before, index) || isRareForm(typed, before) ||
            isWordInAnotherLanguage(typed, subtype) || isUsersOwnSpelling(typed, subtype) ||
            isUsersOwnSpelling(whole, subtype) || host.tookBack("en", typed)
        ) return null
        val fix = if (typed.first().isUpperCase()) part.replaceFirstChar { it.uppercaseChar() } else part
        return WordRevision(
            written, fix, content.offset + before.length, "-", next,
            correctedFrom = typed.takeIf { it != written },
        )
    }

    private suspend fun proposedRevision(
        subtype: Subtype,
        content: EditorContent,
        nextWritten: String?,
    ): WordRevision? {
        // With straight apostrophes, as [suggest] reads English.
        val composing = content.composingText.replace('’', '\'')
        if (composing.isEmpty()) return null
        val index = lowerIndexFor(subtype)
        if (index.lang != "en" || host.isAddressField()) return null
        val textBeforeCursor = content.textBeforeSelection.replace('’', '\'')
        if (!textBeforeCursor.endsWith(composing)) return null
        val next = nextWritten?.replace('’', '\'') ?: composing
        val untilNext = textBeforeCursor.dropLast(composing.length)
        if (untilNext.endsWith('-') && nextWritten == null) {
            return compoundStart(subtype, index, content, untilNext, composing)
        }
        val between = untilNext.takeLastWhile { it == ' ' }
        if (between.isEmpty()) return null
        val untilGap = untilNext.dropLast(between.length)
        val typed = untilGap.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
        if (typed.isEmpty()) return null
        val textBefore = untilGap.dropLast(typed.length)
        val replaced = if (nextWritten == null) TouchTrace.replacedBy(typed) else null
        val typedTogether = nextWritten == null && between == " " && content.offset >= 0 &&
            TouchTrace.wasFullyTyped(composing) && !goesOnBehind(content.textAfterSelection)
        if (typedTogether) {
            languageChange(subtype, index, typed, textBefore, content.offset + textBefore.length, next, replaced?.first)
                ?.let { return it }
        }
        if (isInAnotherLanguage(next, untilNext, index)) return null
        if (typedTogether && prefs.correction.autoCorrectStrength.get() != AutoCorrectStrength.CAUTIOUS) {
            val keyed = TouchTrace.finishedAsKeyed(typed)
            val joined = keyed?.let { joinedSpelling(it, composing, textBefore, index) }
            if (joined != null && !host.tookBack("en", typed) && !host.tookBack("en", composing) &&
                !isUsersOwnSpelling(typed, subtype) && !isUsersOwnSpelling(composing, subtype)
            ) {
                return WordRevision(typed, joined, content.offset + textBefore.length, between, composing, joinsNext = true)
            }
        }
        if (nextWritten == null || TouchTrace.wasFullyTyped(composing)) {
            revisionLeftOpen(subtype, index, content, textBefore, typed + between, next)?.let { return it }
            if (nextWritten == null && !inCodeSpan(textBefore) && !isProtectedToken(typed, textBefore)) {
                val start = if (content.offset >= 0) content.offset + textBefore.length else -1
                if (typedTogether && replaced != null && typed.all { it.isLetter() } && next.all { it.isLetter() } &&
                    !isProtectedToken(replaced.first, textBefore) && index.fold(next) in index.freq
                ) {
                    val alternative = veryOrEvery(subtype, replaced.first, textBefore, typed, next, index)
                        ?: unlistedSlipOf(subtype, index, replaced.first, textBefore, next, written = typed)
                    if (alternative != null) {
                        return WordRevision(typed, alternative, start, between, next, correctedFrom = replaced.first)
                    }
                }
                val original = replaced?.let { reconsider(subtype, index, typed, textBefore, next, it) }
                if (original != null) {
                    return WordRevision(typed, original, start, between, next, correctedFrom = original)
                }
                if (between == " ") {
                    phraseRevision(subtype, index, typed, textBefore, start, between, next)?.let { return it }
                }
            }
        }
        // Not the second half of a word: "south-east Asia".
        fun firstOfName(word: String): String? = NamesOfTwoWords.firstWord(
            index.fold(word), index.fold(next),
            wordsBefore(textBefore, index, NamesOfTwoWords.WORDS_BEFORE - 1, stopAtLineBreak = true),
        ).takeUnless { textBefore.endsWith('-') }
        suspend fun takesCapital(word: String, inName: String): Boolean =
            prefs.correction.autoCapitalization.get() && takesCapitalsOf(word, inName) &&
                mayTakeCapitals(inName, textBefore) && !inCodeSpan(textBefore) &&
                !isLowercaseWordInAnotherLanguage(index.fold(word), subtype)
        val start = if (content.offset >= 0) content.offset + textBefore.length else -1
        val inName = firstOfName(typed)
        var capitalizedNext: String? = null
        val revised = if (inName != null) {
            if (!takesCapital(typed, inName)) return null
            inName
        } else if (nextWritten != null && !TouchTrace.wasFullyTyped(composing)) {
            // Picked from the strip or restored, the composing word is none that Space corrects.
            return null
        } else if (index.fold(typed) in ApostrophePairs.PAIRS) {
            if (!apostrophesDecide) return null
            return apostropheRevisionOf(subtype, index, typed, textBefore, start, between, next)
        } else {
            // A capital the list gave it is not the user's: `hus` stands there as `Hus`.
            val keyed = TouchTrace.finishedAsKeyed(typed) ?: typed
            if (keyed.equals("kn", ignoreCase = true) && next.equals("the", ignoreCase = true)) return null
            val limit = ListedSlips.limit(prefs.correction.autoCorrectStrength.get(), keyed)
            slipOf(subtype, index, keyed, TouchTrace.finishedPointsFor(typed), textBefore, next, limit)
                ?.takeIf { isEnough(subtype, index, keyed, it, textBefore) }
                ?.let { spelledLike(keyed, index.canonical[it.word] ?: it.word) }
                ?: unlistedSlipOf(subtype, index, typed, textBefore, next)
        }?.let { word ->
            // "ner jersey" only becomes a name once the spelling of the first word is clear.
            val first = firstOfName(word)
            when {
                first == null || word != first && !takesCapital(word, first) -> word
                next.first().isUpperCase() -> first
                nextWritten != null || !TouchTrace.wasFullyTyped(composing) -> word
                else -> {
                    capitalizedNext = NamesOfTwoWords.lastWord(listOf(index.fold(word)), index.fold(next))
                        ?.takeIf { takesCapital(next, it) }
                    if (capitalizedNext != null) first else word
                }
            }
        } ?: return null
        val asHeld = content.textBeforeSelection.substring(textBefore.length, untilGap.length)
        val written = smallIfTypedSmall(revised, typed)
        return WordRevision(
            typed = asHeld,
            revised = if ('’' in asHeld) written.replace('\'', '’') else written,
            start = start,
            between = between,
            next = next,
            capitalizedNext = capitalizedNext,
        )
    }

    /** Let one more typed word settle the start of a quote or a return to English. */
    private suspend fun languageChange(
        subtype: Subtype, index: LowerIndex, typed: String, before: String, start: Int, next: String,
        original: String?,
    ): WordRevision? {
        val languages = packs.otherLanguages ?: return null
        if (original != null) {
            // "Voice" can be Portuguese "voce". A correction from those exact keys must still stand.
            val following = index.fold(next)
            val frequency = index.freq[following] ?: 0
            // A two-letter slip and a listed English word need a common reading together.
            val pair = frequency < CLEAR_FIX_MIN_FREQ && languages.sameLanguage(
                original, next, requireCommonSecond = original.length == 2 && frequency >= AUTOCORRECT_MIN_FREQ,
            )
            if (!pair) {
                // A weak guess at the first word of a new sentence may have interrupted the previous language.
                if ((index.freq[index.fold(typed)] ?: 0) >= CLEAR_FIX_MIN_FREQ || before.isBlank() ||
                    !startsSentence(before) || !languages.continuesInSameLanguage(before, original, next) ||
                    bigramsFor(subtype).countOf("${index.fold(typed)} $following") != 0L
                ) return null
            }
            if (isProtectedToken(original, before) || inCodeSpan(before)) return null
            if (original.equals(typed, ignoreCase = true) &&
                (!original.all { it.isLowerCase() } || startsSentence(before))
            ) return null
            return WordRevision(typed, original, start, " ", next, correctedFrom = original)
        }
        // German "im Sommer" and English "I'm happy" can follow the same German sentence.
        if (before.isBlank() || !startsSentence(before) || TouchTrace.finishedAsKeyed(typed) != typed ||
            prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS
        ) return null
        val choice = englishFixFor(typed, subtype, index) ?: return null
        val following = index.fold(next)
        if (choice == typed || (index.freq[following] ?: 0) < CLEAR_FIX_MIN_FREQ ||
            !languages.isOneOfThem(typed, before) || languages.sameLanguage(typed, next, allowEnglish = true) ||
            bigramsFor(subtype).countOf("${index.fold(choice)} $following") < 10L ||
            isProtectedToken(typed, before) || inCodeSpan(before) || isUsersOwnSpelling(typed, subtype) ||
            host.tookBack("en", typed, choice)
        ) return null
        return WordRevision(typed, choice, start, " ", next)
    }

    /** A table fix such as "evry" to "every" has no saved decision to weigh again. */
    private suspend fun veryOrEvery(
        subtype: Subtype, original: String, before: String, written: String, next: String, index: LowerIndex,
    ): String? {
        if (!original.equals("evry", ignoreCase = true) && !original.equals("veery", ignoreCase = true)) return null
        if (prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS ||
            hasCapitalInSentence(original, before)
        ) return null
        val previous = if (startsSentence(before)) null else {
            wordsBefore(before, index, 1, stopAtLineBreak = true).lastOrNull()
        }
        val choice = PhraseContext.veryOrEvery(previous, index.fold(written), index.fold(next), bigramsFor(subtype))
            ?: return null
        if (host.tookBack("en", written, choice) || host.tookBack("en", original) ||
            isUsersOwnSpelling(original, subtype) || isUsersOwnSpelling(written, subtype)
        ) return null
        return spelledLike(written, choice)
    }

    /**
     * Reweigh only real-word substitutions. The original taps must explain the exact change Space
     * made, and the following word must put it well below the same threshold. The editor separately
     * checks the original spelling and position before applying the reversal.
     */
    private suspend fun reconsider(
        subtype: Subtype,
        index: LowerIndex,
        written: String,
        before: String,
        next: String,
        replaced: Pair<String, FloatArray>,
    ): String? {
        val (original, points) = replaced
        val typed = index.fold(original)
        val changed = index.fold(written)
        if (typed == changed || typed.length < 3 || typed !in index.freq || changed !in index.freq ||
            typed in ApostrophePairs.PAIRS || isProtectedToken(original, before) ||
            AutoCommitGate.isTaboo(typed) || OffensiveWords.neverOffered(typed) ||
            !next.all { it.isLetter() } || index.fold(next) !in index.freq
        ) return null
        val slips = listedSlipsOver(subtype, index)
        val history = placeAfter(before, index)
        val limit = ListedSlips.limit(prefs.correction.autoCorrectStrength.get(), typed)
        val lead = leadsOf(slips, typed, points, history).firstOrNull { it.word == changed } ?: return null
        if (lead.nats <= limit) return null
        if (MixUps.keepTyped(typed, changed, history, index.fold(next))) return original
        val stillFits = slips.afterNextWord(typed, listOf(lead), history, index.fold(next), limit - 2.0)
        return original.takeIf { stillFits == null }
    }

    private suspend fun phraseRevision(
        subtype: Subtype, index: LowerIndex, typed: String, before: String, start: Int,
        between: String, next: String, last: String? = null,
    ): WordRevision? {
        val first = typed.lowercase()
        var correctedFrom: String? = null
        val ordinary = when (first) {
            "there", "their", "they're" -> PhraseContext.theirForm(first, before, next, last, bigramsFor(subtype))
            "to", "too" -> ToOrToo.choose(first, before, next, last, bigramsFor(subtype)) ?: return null
            "in", "on" -> {
                if (start < 0 || !TouchTrace.wasFullyTyped(last ?: next)) return null
                // Look back far enough to keep "we have the part on order to replace it".
                val left = if (next == "order" && last == "to") {
                    wordsBefore(before, index, 4, stopAtLineBreak = true)
                } else placeAfter(before, index)
                InOrOn.choose(first, left, next, last) ?: return null
            }
            "whys" -> Contractions.whyIs(before, next) ?: return null
            "out", "our", "then", "them", "good", "food" -> {
                if (start < 0 || !TouchTrace.wasFullyTyped(last ?: next)) return null
                val left = placeAfter(before, index)
                val pairs = bigramsFor(subtype)
                when (first) {
                    "out", "our" -> OutOrOur.choose(first, left, next, last, pairs)
                    "then", "them" -> ThenOrThem.choose(first, left, next, last, pairs)
                    else -> GoodOrFood.choose(first, left, next, last, pairs)
                } ?: return null
            }
            "of", "if" -> {
                if (!TouchTrace.wasTypedForContext(last ?: next)) return null
                val left = placeAfter(before, index, if (first == "if") 3 else 2)
                if (first == "of" && last == null && MixUps.needsHave(left, next)) {
                    "have"
                } else {
                    if (start < 0) return null
                    IfOrOf.choose(first, left, next, last, bigramsFor(subtype), trigramsFor(subtype))
                        ?: return null
                }
            }
            "who've", "what've", "how've" -> {
                if (!TouchTrace.wasFullyTyped(last ?: next) ||
                    !PhraseContext.endsInEver(first, next.lowercase(), last?.lowercase(), bigramsFor(subtype))
                ) return null
                val original = typed.replace("'", "")
                if (isUsersOwnSpelling(original, subtype) || host.tookBack("en", original)) return null
                correctedFrom = original
                Contractions.questionOffer(original.lowercase()) ?: return null
            }
            else -> return null
        }
        val choice = ordinary ?: PhraseContext.atSentenceEnd(first, before, next, last, bigramsFor(subtype))
            ?: return null
        if (prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS ||
            !standsAlone(before) || isProtectedToken(typed, before) || inCodeSpan(before) ||
            hasCapitalInSentence(typed, before) || host.tookBack("en", typed, choice) || isUsersOwnSpelling(typed, subtype)
        ) return null
        return WordRevision(
            typed, spelledLike(typed, choice), start, between, last ?: next, onlyAtSentenceEnd = ordinary == null,
            correctedFrom = correctedFrom,
        )
    }

    /**
     * [revisionBefore] for the word two back, the last one of [textBefore], where the one behind it, [middle] with its
     * spaces, leaves two readings open. The next word can settle "were all going" or "kn the bus".
     */
    private suspend fun revisionLeftOpen(
        subtype: Subtype,
        index: LowerIndex,
        content: EditorContent,
        textBefore: String,
        middle: String,
        next: String,
    ): WordRevision? {
        val untilGap = textBefore.trimEnd(' ')
        if (untilGap.length == textBefore.length) return null
        val typed = untilGap.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
        val first = index.fold(typed)
        when (first) {
            "were", "well", "we'll", "shed", "she'd", "shell", "she'll", "kn", "you're", "their", "there", "they're",
            "to", "too", "in", "on", "your", "its", "it's", "id", "wed", "wherever", "whenever", "who've", "what've",
            "how've", "if", "of", "good", "food", "them", "then", "out", "our" -> Unit
            else -> return null
        }
        val second = index.fold(middle.trimEnd())
        val before = untilGap.dropLast(typed.length)
        val between = textBefore.substring(untilGap.length) + middle
        val start = if (content.offset >= 0) content.offset + before.length else -1
        fun restore(plain: String): WordRevision {
            val original = spelledLike(typed, plain)
            return WordRevision(typed, original, start, between, next, correctedFrom = original)
        }
        if (between == " of " && (first == "id" || first == "shed" || first == "wed")) {
            val form = MixUps.missedWould(first, placeAfter(before, index), next) ?: return null
            if (start < 0 || !TouchTrace.wasFullyTyped(next) || !standsAlone(before) ||
                inCodeSpan(before) || isProtectedToken(typed, before) || (typed != first && typed != "Id") ||
                prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS ||
                isUsersOwnSpelling(typed, subtype) || isUsersOwnSpelling("of", subtype) ||
                host.tookBack("en", typed, form) || host.tookBack("en", "of", "have")
            ) return null
            return WordRevision("$typed of", spelledLike(typed, form) + " have", start, " ", next)
        }
        if (first == "wherever" || first == "whenever") {
            // "Whereve you been" needs "where've". Never revise a typed or picked "wherever".
            if (between != " $second " && between != " I ") return null
            val form = Contractions.questionWithHave(first, second, index.fold(next)) ?: return null
            if (!TouchTrace.wasFullyTyped(next) || inCodeSpan(before) || isProtectedToken(typed, before) ||
                prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS
            ) return null
            val revised = spelledLike(typed, form)
            val original = revised.replace("'", "")
            if (isUsersOwnSpelling(original, subtype) || host.tookBack("en", original)) return null
            return WordRevision(typed, revised, start, between, next, correctedFrom = original)
        }
        val acceptsI = first.endsWith("'ve") || first == "of" || first == "them"
        val middleMatches = between == " $second " || between == " I " && acceptsI
        if (middleMatches && (TouchTrace.wasFullyTyped(next) ||
            (first == "if" || first == "of") && TouchTrace.wasTypedForContext(next))
        ) {
            if (first == "of" && IfOrOf.restoreIf(wordsBefore(before, index, 3, stopAtLineBreak = true), second, next)) {
                return restore("if")
            }
            if (first == "too" && ToOrToo.restoreTo(second, next)) {
                return restore("to")
            }
            phraseRevision(subtype, index, typed, before, start, between, second, next)?.let { return it }
        }
        if (apostrophesDecide) {
            ApostrophePairs.plainAgain(first, before, second, next)?.let { plain ->
                return restore(plain)
            }
        }
        if ((first == "you're" || first == "it's") &&
            PhraseContext.possessive(first, before, second, index.fold(next), bigramsFor(subtype))
        ) {
            val plain = if (first == "you're") "your" else "its"
            return restore(plain)
        }
        val revised = when {
            // Only the noun distinguishes "on the bus" from "in the car". Compare both triples.
            first == "kn" && second == "the" -> {
                val limit = ListedSlips.limit(prefs.correction.autoCorrectStrength.get(), typed)
                val slip = slipOf(subtype, index, typed, null, before, second, limit) ?: return null
                if (slip.word != "in" && slip.word != "on") return null
                if (!isEnough(subtype, index, typed, slip, before)) return null
                val chance = wordChances(index)
                val noun = index.fold(next)
                val on = chance.after(listOf("on", second))(noun)
                val inside = chance.after(listOf("in", second))(noun)
                spelledLike(typed, when {
                    on > inside + 1.0 -> "on"
                    inside > on + 1.0 -> "in"
                    else -> slip.word
                })
            }
            apostrophesDecide && ApostrophePairs.isLeftOpen(first, second) ->
                return apostropheRevisionOf(subtype, index, typed, before, start, between, next)
            else -> return null
        }
        return WordRevision(typed, revised, start, between, next)
    }

    /** A word the list lacks as the corrector weighed it last, and how each reading is written in its place. */
    private class WeighedWord(
        val word: String,
        val before: String,
        val outcome: CorrectionDecision.Outcome,
        /** How much surer than elsewhere it has to be here, in nats ([isShouting]). */
        val lead: Double,
        val firstName: Boolean,
        val written: (String) -> String?,
    )

    /** Keep a first name after a greeting or introduction unless the correction has strong support. */
    private fun looksLikeFirstName(
        outcome: CorrectionDecision.Outcome,
        before: CharSequence,
        index: LowerIndex,
    ): Boolean {
        val decision = outcome.decision ?: return false
        val typed = outcome.typed
        // Adjacent keys can get the TOUCH label even for a centred tap or no tap positions.
        if (decision.path != AutoCommitGate.Path.SPELLING && decision.path != AutoCommitGate.Path.TOUCH ||
            outcome.clearTypoOf != null ||
            !englishLeftAsTyped.firstName(typed.folded) || isMisspelling(typed.folded)
        ) return false
        val reading = outcome.readings.firstOrNull { it.text == decision.lead } ?: return false
        val slips = reading.slips
        if (reading.own != null || slips.tapsAgree ||
            slips.swapped + slips.leftSingle + slips.typedTwice > 0
        ) return false
        val bothNames = isListedName(decision.lead, index)
        val text = before.toString().trimEnd(' ', '\t').removeSuffix(",")
        val previous = wordsBefore(text, index, 3, stopAtLineBreak = true)
        if (!NameContext.fits(typed.word, previous, bothNames)) return false
        if (bothNames || typed.word[0].isUpperCase()) return true
        // Allow a missing letter in "hey cloe the door" and very common words in "hello, thia is".
        // "My name is thia" and "happy birthday thia" give us more to go on.
        return decision.lead.length <= typed.folded.length &&
            (previous.size > 1 || index.placeOf(decision.lead) !in 0 until 50)
    }

    /** The word weighed last, and the one before it, which stays while the letters of the next one are typed. */
    @Volatile
    private var weighedWords: List<WeighedWord> = emptyList()

    private fun note(weighed: WeighedWord) {
        weighedWords = listOf(weighed) + weighedWords.filter { it.before != weighed.before }.take(1)
    }

    /**
     * What [typed], a word the list lacks after [textBefore], is to become now that [next]
     * follows it: the corrector's sum ([CorrectionDecision]) with what the next word says added to it. `takn` in "has
     * takn over" was as likely "talk" before "over" came. If Space already chose [written], require stronger
     * evidence to replace that exact choice.
     */
    private suspend fun unlistedSlipOf(
        subtype: Subtype,
        index: LowerIndex,
        typed: String,
        textBefore: String,
        next: String,
        written: String? = null,
    ): String? {
        if (index.fold(typed) in index.freq) return null
        val nextWord = index.fold(next.substringBefore(' '))
        if (!nextWord.all { it.isLetter() || it == '\'' }) return null
        // The field is read only so far back, and the text moves on by the letters typed since.
        val weighed = weighedWords.firstOrNull {
            it.word == typed && it.before.takeLast(SAME_PLACE) == textBefore.takeLast(SAME_PLACE)
        } ?: return null
        // Keep a name or a learned word even when the next word fits a different spelling.
        // "Thanks timo for your help" contains the common pair "time for" only after a wrong change.
        if (weighed.firstName || weighed.outcome.slipOdds < CorrectionOdds.LEARNED_BELOW) return null
        val prior = weighed.outcome.decision ?: return null
        val strength = prefs.correction.autoCorrectStrength.get()
        if (written != null) {
            // "hwo are" could be "how are" or "who are". Keep an established pair. Only revisit a
            // choice this same decision made, never a contraction, a name, or a personal spelling.
            if (strength == AutoCorrectStrength.CAUTIOUS || prior.lead != index.fold(written) ||
                !prior.isTakenAt(strength, weighed.lead) || isListedName(prior.lead, index) ||
                weighed.written(prior.lead) != written ||
                bigramsFor(subtype).countOf("${prior.lead} $nextWord") > 0L
            ) return null
        }
        val before = wordsBefore(textBefore, index, 1, stopAtLineBreak = true)
        val chance = wordChances(index)
        val decision = weighed.outcome.withNextWord { words -> chance.after((before + words).takeLast(2))(nextWord) }
        if (decision?.isTakenAt(strength, lead = weighed.lead + CorrectionOdds.NEXT_WORD_LEAD) != true) return null
        if (written != null) {
            // "wnat are" gives "what" much stronger support than "want" had on its own.
            val other = decision.lead
            val previous = if (startsSentence(textBefore)) null else before.lastOrNull()
            if (other == prior.lead || decision.confidence < prior.confidence + CorrectionOdds.SECOND_CHOICE_LEAD ||
                !other.all { it.isLetter() } || other !in index.freq || isListedName(other, index) ||
                !PhraseContext.supportsChange(previous, prior.lead, other, nextWord, bigramsFor(subtype)) ||
                weighed.outcome.readings.any { it.own != null && (it.text == other || it.text == prior.lead) } ||
                isUsersOwnSpelling(typed, subtype) || isUsersOwnSpelling(written, subtype) ||
                host.tookBack(index.lang, written, other)
            ) return null
        }
        return if (host.tookBack(index.lang, typed)) null else weighed.written(decision.lead)
    }

    /**
     * What [typed], after [textBefore], was a slip of ([ListedSlips]), and how far that leads it, or null where it is
     * no more than [limit]. [taps] are where its taps landed. [next] is the next word, asked about at every letter of
     * it, or null where nothing follows yet.
     *
     * Of a word the list lacks, only whether it was a contraction (`dknt`): every other reading competes with that one
     * here, but is the corrector's to put in ([CorrectionReaders.decide]).
     */
    private suspend fun slipOf(
        subtype: Subtype,
        index: LowerIndex,
        typed: String,
        taps: FloatArray?,
        textBefore: String,
        next: String?,
        limit: Double,
    ): ListedSlips.Lead? {
        if (!mayBeSlip(subtype, index, typed, textBefore)) return null
        val folded = index.fold(typed)
        val before = placeAfter(textBefore, index)
        val slips = listedSlipsOver(subtype, index)
        fun List<ListedSlips.Lead>.asTyped() = filter { isCapitalOf(it.word, typed, textBefore) }
        val lead = if (next == null) {
            slips.atSpace(folded, slips.leads(folded, taps, before, over = limit).asTyped(), limit)
        } else {
            // Of two words Space makes of one (`inthe`), the first is the one that follows.
            val following = index.fold(next.substringBefore(' '))
            val leads = leadsOf(slips, folded, taps, before) + slips.mixUps(folded, before, following)
            val nextWord = following.takeIf { word -> word.all { it.isLetter() || it == '\'' } }
            slips.afterNextWord(folded, leads.asTyped(), before, nextWord, limit)
        } ?: return null
        if (MixUps.keepTyped(folded, lead.word, before, next?.lowercase())) return null
        return lead.takeIf { folded in index.freq || isContraction(it.word) }
    }

    /**
     * Whether [slip] leads [typed], after [textBefore], by enough to be written in its place: by the limit, which is
     * higher after words nobody knows, and unless this user means the word, having taken a change of it back or written
     * it before. Another ending of the same word has to lead by more ([ENDING_LEAD]), and its other spelling is never
     * written. All but the limit is asked only of a change about to be made, a few in a hundred words. Where it is not
     * enough the strip may still offer the word.
     */
    private suspend fun isEnough(
        subtype: Subtype,
        index: LowerIndex,
        typed: String,
        slip: ListedSlips.Lead,
        textBefore: String,
    ): Boolean {
        val limit = ListedSlips.limit(prefs.correction.autoCorrectStrength.get(), typed)
        if (slip.nats <= limit) return false
        val folded = index.fold(typed)
        if (Contractions.isUnclear(folded) || ListedSlips.isAfterItsNumber(folded, textBefore)) return false
        if (areSpellingsOfOneWord(folded, slip.word)) return false
        if (slip.nats <= limit + ENDING_LEAD && areEndingsOfOneWord(folded, slip.word)) return false
        if (host.tookBack(index.lang, folded, slip.word)) return false
        return slip.nats > limit + ListedSlips.UNKNOWN_BEFORE * unknownBefore(subtype, index, textBefore) &&
            !isMeantHere(listedSlipsOver(subtype, index), index, folded, slip.word, textBefore)
    }

    /**
     * What [word], a contraction but for its apostrophe that is no word itself (`im`), was a slip of after [before]
     * rather than that contraction: "interested im the" is "in the", which the words before and the taps say as they
     * do of two listed words. Null where the contraction is not led by enough.
     */
    private suspend fun wordRatherThan(subtype: Subtype, index: LowerIndex, word: String, before: String): String? {
        val folded = index.fold(word)
        if (folded in index.freq || !TouchTrace.wasFullyTyped(word) || word.first().isUpperCase()) return null
        if (!standsAlone(before) || host.isAddressField() || inCodeSpan(before)) return null
        val context = wordsBefore(before, index, 2, stopAtLineBreak = true)
        val leads = listedSlipsOver(subtype, index).leads(folded, TouchTrace.pointsFor(word), context)
        val contraction = leads.firstOrNull { it.word == Contractions.of(folded) } ?: return null
        val other = leads.filterNot { isContraction(it.word) }.maxByOrNull { it.nats } ?: return null
        val limit = ListedSlips.limit(prefs.correction.autoCorrectStrength.get(), word) +
            ListedSlips.UNKNOWN_BEFORE * unknownBefore(subtype, index, before)
        return other.word.takeIf { other.nats - contraction.nats > limit }
    }

    /**
     * What a word was most likely a slip of ([slipAtSpace]), how clearly that leads the word as typed, and whether it
     * is enough for Space to write it.
     */
    private class SlipAtSpace(val text: String, val nats: Double, val isEnough: Boolean)

    /**
     * What [word], typed between [before] and [after], the text behind the cursor, was more likely than itself: what it
     * was a slip of by where its taps landed and by the words before it ([slipOf]), or, for three plain words of the
     * pairs, its contraction ([apostropheAtSpace]). Null where [word] is the likeliest.
     *
     * Only a word typed letter by letter just now: a pasted, dictated or older one is not looked at because the cursor
     * stands behind it. Nor one whose letters go on behind the cursor. Where a word follows there on the same line, one
     * is being put into finished text, and the word is judged at once as it would be with the next one typed. Nothing
     * in a field for addresses, where `cant` may be a name.
     */
    private suspend fun slipAtSpace(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: String,
        after: String,
    ): SlipAtSpace? {
        if (!TouchTrace.wasFullyTyped(word) || goesOnBehind(after) || host.isAddressField()) return null
        val next = wordBehind(after)
        if (index.fold(word) in ApostrophePairs.PAIRS) {
            val contraction = if (next == null) {
                apostropheAtSpace(subtype, index, word, before)
            } else {
                apostropheRevisionOf(subtype, index, word, before, -1, " ", next)
                    ?.takeIf { it.allowsEnding(null) }?.revised
            }
            return contraction?.let { SlipAtSpace(it, Double.POSITIVE_INFINITY, isEnough = true) }
        }
        val slip = slipOf(subtype, index, word, TouchTrace.pointsFor(word), before, next, limit = 0.0) ?: return null
        val text = spelledLike(word, index.canonical[slip.word] ?: slip.word)
        val mustWait = next == null && MixUps.waitsForNextWord(index.fold(word))
        return SlipAtSpace(text, slip.nats, !mustWait && isEnough(subtype, index, word, slip, before))
    }

    /**
     * What a slip must lead [word], typed after [before], by to be likelier than that this is the beginning of [than],
     * a candidate of the strip. None is likelier than a word of the user's own, which is not in the list.
     */
    private suspend fun leadOver(
        than: SuggestionCandidate?,
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: String,
    ): Double {
        if (than == null) return Double.NEGATIVE_INFINITY
        if (than.isLearned) return Double.POSITIVE_INFINITY
        val longer = index.fold(than.text.toString())
        return listedSlipsOver(subtype, index).leadOfLonger(index.fold(word), longer, placeAfter(before, index)) -
            ListedSlips.FINISHED
    }

    /** [word] of the list as the two words English writes it as, or null ([EnglishTypingCorrections.apart]). */
    private fun apartIn(index: LowerIndex, word: String): String? =
        if (index.lang == "en") EnglishTypingCorrections.apart(word) else null

    /**
     * What else [word], a word of the list that Space keeps, may have been meant as, for the strip: the words it is
     * mixed up with ([MixUps.offeredFor]), whatever stands around it, and the likeliest it may be a slip of
     * ([ListedSlips]), where that is likelier than [third], what stands third in the strip, and the two likeliest where
     * nothing does. The other word needs no lead over the typed one: whoever wrote that one right does not look, and to
     * whoever did not, the strip held nothing else (`nappy`) or only longer words (`bee`). And the possessive a plural
     * may stand for.
     *
     * For a word that stood there already as well, after which nothing is typed: without its taps, and with no longer
     * word more likely. None of it where [slipAtSpace] says nothing, nor of a word the user kept from a change.
     */
    private suspend fun otherWordsFor(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: String,
        after: String,
        third: SuggestionCandidate?,
    ): List<String> {
        val folded = index.fold(word)
        if (folded !in index.freq || goesOnBehind(after) || host.isAddressField()) return emptyList()
        if (!mayBeSlip(subtype, index, word, before) || host.tookBack(index.lang, folded)) return emptyList()
        val isTyped = TouchTrace.wasFullyTyped(word)
        val taps = if (isTyped) TouchTrace.pointsFor(word) else null
        val context = placeAfter(before, index)
        val slips = listedSlipsOver(subtype, index)
        val next = wordBehind(after)?.let { index.fold(it) }
        fun List<ListedSlips.Lead>.offered() =
            filter { isCapitalOf(it.word, word, before) && it.word in index.freq && mayBringUp(it.word, index.lang) }
        val mixUp = slips.offeredMixUps(folded, context).offered()
        val least = if (isTyped) leadOver(third, subtype, index, word, before) else Double.NEGATIVE_INFINITY
        // Most of what a word may be a slip of is less likely than that, and need not be looked for at every letter.
        val over = if (next == null) maxOf(least, ListedSlips.LEAST_OFFERED) else ListedSlips.LEAST_OFFERED
        val slip = slips.leads(folded, taps, context, over).offered()
            .let { slips.byNextWord(folded, it, context, next, ListedSlips.LEAST_OFFERED) }
            .take(if (third == null) 2 else 1)
            .filter { it.nats > least }
        val others = (mixUp + slip).sortedByDescending { it.nats }.map { it.word }.distinct()
            .map { spelledLike(word, index.canonical[it] ?: it) }
        return listOfNotNull(ownersNameOf(word, context.lastOrNull(), index)) + others
    }

    /**
     * [word], a plural after [previous], as the one who owns what comes next, or null: "my mums car", "last weeks
     * game". Only where a noun follows such a word that people write about as an owner, and only as an offer.
     */
    private fun ownersNameOf(word: String, previous: String?, index: LowerIndex): String? {
        val stem = word.dropLast(1)
        val isPlural = word.endsWith('s') && !stem.endsWith('s') && stem.length >= 3 && index.fold(stem) in index.freq
        return if (isPlural && previous in BEFORE_AN_OWNER) "$stem's" else null
    }

    /**
     * Whether [word], typed after [before], may be taken for a slip of another word at all, written in small letters
     * but for a first capital ([isCapitalOf]): a word of the list, or one it lacks that is not meant as typed either
     * and no name. Never one the user or another of their languages holds, a spelling of chat or a swear word, a
     * part of a longer token (`log-on`), and nothing in code.
     */
    private suspend fun mayBeSlip(subtype: Subtype, index: LowerIndex, word: String, before: String): Boolean {
        val folded = index.fold(word)
        if (!folded.all { it.isLetter() } || SlipOdds.isLeftAlone(folded) ||
            ChatSpellings.isMeantAfter(before, folded)
        ) return false
        if (word.drop(1) != folded.drop(1) || !standsAlone(before)) return false
        if (folded in index.freq) {
            // A name typed small (`dan`, `jr`) is as good as any word; with its capital, it is meant, but where that is
            // the sentence's.
            if (index.canonical[folded] != folded && word != folded && !startsSentence(before)) return false
            // Slang of today the list has, and the tables are too old to know: `yeet` is no slip of "yet".
            if (englishLeftAsTyped.always(folded)) return false
        } else {
            if (word.length < UNLISTED_SLIP_MIN_LENGTH) return false
            if (!Contractions.isNear(folded) || word.first().isUpperCase() && !startsSentence(before)) return false
            if (staysAsTyped(word, before, index)) return false
        }
        if (inCodeSpan(before)) return false
        return !isInUserDictionary(word, subtype) && (learnedSnapshotFor(subtype)?.scoreOfKey(folded) ?: 0.0) <= 0.0 &&
            !isLowercaseWordInAnotherLanguage(folded, subtype)
    }

    /**
     * Whether [typed], as it begins, may have been meant as [word]: with a small letter, with the keyboard's own
     * capital at a sentence start, or with the pronoun's, `Id` for `I'd`. Any other capital after [before] is a name's.
     */
    private fun isCapitalOf(word: String, typed: String, before: String): Boolean =
        typed.first().isLowerCase() || word in englishPronounForms || startsSentence(before)

    /** [ListedSlips.isMeant] of [word], folded, after [textBefore], over that text and what the keyboard learned. */
    private suspend fun isMeantHere(
        slips: ListedSlips,
        index: LowerIndex,
        word: String,
        change: String,
        textBefore: String,
    ): Boolean = slips.isMeant(
        word, change,
        earlier = earlierPlaces(word, textBefore).map { placeAfter(it, index) },
        learned = if (prefs.wordLearningIsOn && coroutineContext[PrivateTyping] == null) {
            learnedBefore(word, index)
        } else emptyMap(),
    )

    /** The words this user wrote [word], folded, after, and how often each: the learned pairs it ends. */
    private suspend fun learnedBefore(word: String, index: LowerIndex): Map<String, Int> {
        return runCatching { host.learnedPairs(index.lang).before(word) }.getOrNull().orEmpty()
    }

    /** [ListedSlips] over the list, the tables and the keys as they are now. */
    private suspend fun listedSlipsOver(subtype: Subtype, index: LowerIndex): ListedSlips = ListedSlips(
        words = object : SlipOdds.Words {
            override val letters get() = index.alphabet
            override fun mayBeMeant(word: String) = index.canonical[word] == word && !SlipOdds.isNeverPutIn(word)
            override fun contractionOf(letters: String) = Contractions.of(letters)?.takeIf { it in index.freq }
            override fun isNearContraction(typed: String) = Contractions.isNear(typed)
        },
        placeOf = index::placeOf,
        chance = wordChances(index),
        keys = KeyProximityInfo.snapshot()?.let(::slipKeysOf),
    )

    private class SlipKeys(val layout: KeyProximityInfo.Layout, val keys: SlipOdds.Keys)

    /** Those of the layout on the screen, which every key asks for. */
    @Volatile
    private var lastSlipKeys: SlipKeys? = null

    private fun slipKeysOf(layout: KeyProximityInfo.Layout): SlipOdds.Keys =
        lastSlipKeys?.takeIf { it.layout === layout }?.keys
            ?: SlipOdds.Keys(layout).also { lastSlipKeys = SlipKeys(layout, it) }

    /** The word judged last, by everything its leads were worked out from. */
    private class JudgedWord(
        val word: String,
        val taps: List<Float>?,
        val before: List<String>,
        val leads: List<ListedSlips.Lead>,
    )

    @Volatile
    private var lastJudgedWord: JudgedWord? = null

    /**
     * [ListedSlips.leads] of [folded], kept until another word is asked about: every letter of the next word asks the
     * same again. Not worked out anew when the aim points move meanwhile, so that one word is judged once.
     */
    private fun leadsOf(
        slips: ListedSlips,
        folded: String,
        taps: FloatArray?,
        before: List<String>,
    ): List<ListedSlips.Lead> {
        val points = taps?.asList()
        lastJudgedWord?.takeIf { it.word == folded && it.taps == points && it.before == before }
            ?.let { return it.leads }
        return slips.leads(folded, taps, before).also { lastJudgedWord = JudgedWord(folded, points, before, it) }
    }

    /**
     * [word] as the user began to write it in [typed]: with its capital, and the pronoun of `I'll` and `I'd` with one
     * while auto-capitalisation is on.
     */
    private fun spelledLike(typed: String, word: String): String = when {
        word.lowercase() in englishPronounForms ->
            (if (typed.first().isUpperCase() || prefs.correction.autoCapitalization.get()) "I" else "i") +
                word.substring(1)
        typed.first().isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
        else -> word
    }

    /**
     * v3 (apostrophe pairs): the words around [word], a plain word of a pair typed after [before] and followed by
     * [after] — the spaces and the next word, or nothing at Space — where the pairs may weigh it at all
     * ([ApostrophePairs.contextOf]), or null. In English, with the pairs' table read; never a token written so on
     * purpose (rule 1) or a word in a code span, never one of the user's own words or a word of another of their
     * languages (`hell` in German); and only typed as the keyboard treats a typed word, in lower case or capitalised at
     * a sentence start, so that a name in mid-sentence is left alone (rules 2, 5 and 6).
     */
    private suspend fun apostropheContextOf(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: String,
        after: String,
    ): ApostrophePairs.Context? {
        val plain = index.fold(word)
        if (!tuning.apostrophePairs || index.lang != "en" || plain !in ApostrophePairs.PAIRS) return null
        if (isProtectedToken(word, before) || inCodeSpan(before)) return null
        val context = ApostrophePairs.contextOf(before, word, after)?.takeIf { it.eligible } ?: return null
        if (isInUserDictionary(word, subtype) || isLowercaseWordInAnotherLanguage(plain, subtype)) return null
        return context
    }

    /**
     * v3 (apostrophe pairs): the contraction of [typed], a plain word of a pair after [textBefore], as it is to be
     * written now that [next] follows it after [between], where the words around it favour the contraction clearly
     * enough ([ApostrophePairs.changesWithNext]), or null. Asked at every key press of [next]: a few lookups.
     */
    private suspend fun apostropheRevisionOf(
        subtype: Subtype,
        index: LowerIndex,
        typed: String,
        textBefore: String,
        start: Int,
        between: String,
        next: String,
    ): WordRevision? {
        val context = apostropheContextOf(subtype, index, typed, textBefore, between + next) ?: return null
        val windows = englishApostrophes ?: return null
        val plain = index.fold(typed)
        val pairs = if (plain == "shed" || plain == "shell") bigramsFor(subtype) else null
        val atWordEnd = ApostrophePairs.changesWithNext(plain, context, windows, pairs)
        val contraction = ApostrophePairs.PAIRS.getValue(plain)
        if (!atWordEnd) {
            if (plain != "your" && plain != "its" || !standsAlone(textBefore) ||
                prefs.correction.autoCorrectStrength.get() == AutoCorrectStrength.CAUTIOUS
            ) return null
            val following = context.r1 ?: return null
            val gap = if (context.r2 == null) " " else " $following "
            if (between != gap || next != (context.r2 ?: following) ||
                !PhraseContext.endsWithContraction(plain, context, bigramsFor(subtype), index) ||
                host.tookBack("en", typed, contraction)
            ) return null
        }
        return WordRevision(
            typed, spelledLike(typed, contraction), start, between, next, onlyAtSentenceEnd = !atWordEnd,
        )
    }

    /**
     * The contraction Space writes in place of [word], one of the three plain words that are hardly ever meant as such
     * ([ApostrophePairs.changesAtSpace]): "I cant", also at the end of a message, where no next word comes. Or null.
     */
    private suspend fun apostropheAtSpace(subtype: Subtype, index: LowerIndex, word: String, before: String): String? {
        val plain = index.fold(word)
        val context = apostropheContextOf(subtype, index, word, before, after = "") ?: return null
        val windows = englishApostrophes ?: return null
        if (!ApostrophePairs.changesAtSpace(plain, context, windows)) return null
        return spelledLike(word, ApostrophePairs.PAIRS.getValue(plain))
    }

    /**
     * v3 (apostrophe pairs): whether the strip shows [word]'s contraction first, at Space or while [word] is typed after
     * [before] ([ApostrophePairs.leadsStrip]), or null where the pairs do not weigh [word] ([apostropheContextOf]).
     */
    private suspend fun apostropheLeadsStrip(
        subtype: Subtype,
        index: LowerIndex,
        word: String,
        before: String,
    ): Boolean? {
        val context = apostropheContextOf(subtype, index, word, before, after = "") ?: return null
        val windows = englishApostrophes ?: return null
        return ApostrophePairs.leadsStrip(index.fold(word), context, windows)
    }

    /** Frequency-sorted (descending) word list for [subtype]'s dictionary language, cached per language. */
    private suspend fun rankedWordsFor(subtype: Subtype): List<String> {
        val lang = dictLangFor(subtype) ?: return emptyList()
        packedWordsFor(lang)?.let { return it.ranked }
        val data = wordDataFor(subtype)
        if (data.isEmpty()) return emptyList()
        return rankedWordsByLang.withLock { cache ->
            cache[lang] ?: run {
                val ranked = data.entries.sortedByDescending { it.value }.map { it.key }
                cache[lang] = ranked
                ranked
            }
        }
    }

    /**
     * The fold keys of [rankedWordsFor], positionally aligned with it, or null when the language's fold is
     * a plain lowercase and prefix matching can compare the words directly.
     *
     * Prefix completion is the one place that works on the *stored* spellings rather than the folded index,
     * so an Arabic writer typing ان or a French writer typing ho would otherwise miss أنا and hôte.
     * Precomputed once per language because folding 79,000 words on every keystroke is not an option.
     */
    private suspend fun rankedFoldKeysFor(subtype: Subtype, ranked: List<String>): List<String>? {
        val lang = dictLangFor(subtype)?.takeIf { DictFold.hasNonTrivialFold(it) } ?: return null
        return rankedFoldKeysByLang.withLock { cache ->
            // Takes the very list it will be indexed alongside, and rebuilds on a length mismatch: a
            // dictionary finishing its download between the two lookups would otherwise leave the caller
            // indexing one list by the other's positions.
            cache[lang]?.takeIf { it.size == ranked.size }
                ?: ranked.map { DictFold.foldKey(lang, it) }.also { cache[lang] = it }
        }
    }

    private val prefixOrderByLang = guardedByLock { mutableMapOf<String, Pair<List<String>, PrefixOrder>>() }

    /**
     * [ranked] sorted by spelling as well, so the completion walk can find a rare prefix's words without
     * reading the whole list (issue #381). Built once per language, for the very list it was given.
     */
    private suspend fun prefixOrderFor(subtype: Subtype, ranked: List<String>, rankedKeys: List<String>?): PrefixOrder? {
        val lang = dictLangFor(subtype) ?: return null
        packedWordsFor(lang)?.takeIf { it.ranked === ranked }?.let { return it.prefixOrder }
        return prefixOrderByLang.withLock { cache ->
            cache[lang]?.takeIf { it.first === ranked }?.second
                ?: ListPrefixOrder(ranked, rankedKeys).also { cache[lang] = ranked to it }
        }
    }

    // --- Spell check / autocorrect core (issue #127 follow-up) --------------------------------------

    private val lowerIndexByLang = guardedByLock { mutableMapOf<String, LowerIndex>() }

    private val mixedCaseByLang = guardedByLock { mutableMapOf<String, Set<String>>() }

    /**
     * The words [lang]'s dictionary stores small although a corpus writes them with a capital mid-sentence at
     * least half the time — `ben`, `terry`, `frank`, and `north` from North Carolina (#476). Too often small
     * to be capitalised when typed, too often a name for a dictation to take a provider's capital off them.
     * Measured by tools/glide-dict/recase.py --mixed into `ime/dict/<lang>_case_mixed.txt` (English's new words, brands
     * and names in small letters among them, are added by english_words.py --mixed): English and
     * Croatian (rijeka, luka, hrvatska, sabor) first, then German (Essen, Zeit, Liebe, which its list writes
     * small for the verbs) and thirteen more whose lists wrote names small (#480: João, Danmark, Paris).
     * Empty for every other language. The file ships in the APK for a downloaded list too, so it needs no
     * download of its own.
     */
    private suspend fun mixedCaseFor(lang: String): Set<String> = mixedCaseByLang.withLock { cache ->
        cache.getOrPut(lang) {
            runCatching { host.assetText("ime/dict/${lang}_case_mixed.txt") }.getOrNull()
                ?.lineSequence()?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
                .orEmpty()
        }
    }

    // Lexicographically sorted word list per language, used by the beam decoder to prune partial paths that
    // are no longer a prefix of any real word (issue #242). Shares its strings with the LowerIndex, so this
    // costs one array of references per language and no duplicated character data.
    private val prefixIndexByLang = guardedByLock { mutableMapOf<String, TouchBeamDecoder.PrefixIndex>() }

    private suspend fun prefixIndexFor(subtype: Subtype): TouchBeamDecoder.PrefixIndex? {
        val lang = dictLangFor(subtype) ?: return null
        packedWordsFor(lang)?.let { return it.prefixIndex }
        val index = lowerIndexFor(subtype)
        if (index.freq.isEmpty()) return null
        return prefixIndexByLang.withLock { cache ->
            cache[lang] ?: run {
                val words = index.freq.keys.toTypedArray().apply { sort() }
                // Each word's frequency beside it, so completions can rank a range without a lookup per entry.
                TouchBeamDecoder.PrefixIndex(words, IntArray(words.size) { index.freq.getValue(words[it]) })
            }.also { cache[lang] = it }
        }
    }

    private fun startDictionaryWatcher() {
        // When a dictionary finishes downloading, drop what was read so the active subtype starts using it
        // immediately (issue #127), and read it anew, so that its first word does not have to. Not for what was
        // installed before: that is what was read, if anything was. Started from create() rather than init:
        // launching a coroutine that touches this provider's fields during construction let `this` escape before
        // the object was safely published, so the IO thread could observe not-yet-initialized (null) caches
        // and crash on the first StateFlow emission (issue #193).
        val installedBefore = host.installedVersion.value
        ioScope.launch {
            host.installedVersion.dropWhile { it == installedBefore }.collectLatest {
                resolvedDictLang.clear()
                listIsDownloaded.clear()
                warmed.clear()
                // Also the raw word data, and which lists could not be read: since #265 that is remembered,
                // and the dictionary that just finished downloading would never be seen.
                wordDataByLang.withLock { it.clear() }
                unreadableLists.clear()
                rankedWordsByLang.withLock { it.clear() }
                rankedFoldKeysByLang.withLock { it.clear() }
                prefixOrderByLang.withLock { it.clear() }
                lowerIndexByLang.withLock { it.clear() }
                bigramsByLang.withLock { it.clear() }
                trigramsByLang.withLock { it.clear() }
                prefixIndexByLang.withLock { it.clear() }
                lastWarm?.let { (subtype, forTyping) ->
                    runCatching { warm(subtype, forTyping) }
                    if (forTyping) runCatching { warmOnceTyped(subtype) }
                }
            }
        }
    }

    private suspend fun lowerIndexFor(subtype: Subtype): LowerIndex =
        dictLangFor(subtype)?.let { lowerIndexForLang(it) } ?: LowerIndex.EMPTY

    private suspend fun lowerIndexForLang(lang: String): LowerIndex {
        packedWordsFor(lang)?.let { return it.index }
        val data = wordDataForLang(lang)
        if (data.isEmpty()) return LowerIndex.EMPTY
        return lowerIndexByLang.withLock { cache ->
            cache[lang] ?: LowerIndex.of(lang, data).also { cache[lang] = it }
        }
    }

    /**
     * The dictionary languages a typed word is accepted from: just the active subtype's, or — when
     * multilingual typing is on (issue #190) — every configured keyboard subtype's, so a bilingual's
     * second-language words aren't flagged as typos or autocorrected into the primary language.
     */
    private fun acceptedDictLangs(subtype: Subtype): List<String> {
        val active = dictLangFor(subtype)
        if (!prefs.suggestion.multilingualTyping.get()) return listOfNotNull(active)
        // A subtype without a dictionary contributes nothing rather than dragging English in (#265) —
        // otherwise turning multilingual typing on would quietly restore the fallback this removed.
        val langs = LinkedHashSet<String>().apply { active?.let { add(it) } }
        runCatching { host.keyboardSubtypes().forEach { s -> dictLangFor(s)?.let { langs.add(it) } } }
        return langs.toList()
    }

    /**
     * True if [lower] is an ordinary lowercase word in one of the user's *other* keyboard languages, so the
     * active language's noun capitalisation must stand aside (issue #190): an English "hand" typed with the
     * German subtype active should not become "Hand".
     */
    private suspend fun isLowercaseWordInAnotherLanguage(lower: String, subtype: Subtype): Boolean {
        val active = dictLangFor(subtype) ?: return false
        for (lang in acceptedDictLangs(subtype)) {
            if (lang == active) continue
            if (lowerIndexForLang(lang).canonical[lower]?.let { !hasCapital(it) } == true) return true
        }
        return false
    }

    /**
     * Which words a dictation may write small when it opens in the middle of a sentence (#476): those one
     * of the user's keyboard languages writes small, and none only with a capital. The dictionaries store a
     * word capitalised exactly when its lowercase spelling is wrong, so a German noun, a name or English `I`
     * keep their capital; a word no dictionary knows keeps it too.
     *
     * Only dictionaries that write some words with a capital have a say ([LowerIndex.knowsCase]): the
     * bundled English list used to store every word small, could not tell `again` from `tuesday`, and took
     * the capital off every name (emulator, 2026-11-11) until it was re-cased. English `I` keeps its
     * capital by the same rule that capitalises it when typed ([standaloneCapitalizationIn]), and a word as
     * usual with a capital as without keeps the provider's ([capitalAlsoUsualIn], [mixedCaseFor]), as do its
     * possessive and a compound it opens.
     *
     * Every configured keyboard language counts, not just the active one: a dictation is in whichever
     * language the user spoke. Each index is loaded once and then shared with typing.
     */
    suspend fun writtenSmallMidSentence(): (String) -> Boolean {
        val langs = LinkedHashSet<String>()
        runCatching { host.keyboardSubtypes().forEach { s -> dictLangFor(s)?.let { langs.add(it) } } }
        val indexes = langs.map { lowerIndexForLang(it) }.filter { it.freq.isNotEmpty() && it.knowsCase }
        val mixed = langs.map { mixedCaseFor(it) }
        return { word ->
            val lower = word.lowercase()
            fun spellingsOf(w: String) = indexes.mapNotNull { index ->
                index.formsOf(index.fold(w)).firstOrNull { it.equals(w, ignoreCase = true) }
            }
            fun keepsCapital(w: String) = mixed.any { w in it } ||
                langs.any { standaloneCapitalizationIn(w, it) != null || capitalAlsoUsualIn(w, it) } ||
                spellingsOf(w).any { hasCapital(it) }
            // A possessive follows its name (`Chuck's`), and a compound its first word (`English-speaking`).
            val stem = lower.removeSuffix("'s").removeSuffix("’s").substringBefore('-')
            spellingsOf(lower).isNotEmpty() && !keepsCapital(lower) && (stem.isEmpty() || stem == lower || !keepsCapital(stem))
        }
    }

    /**
     * True if [word] is spelled exactly so — accents included, case aside — in one of the user's *other*
     * keyboard languages (multilingual typing, #190). Unlike [isKnownWord] this does not answer on the fold
     * key: `slow` folds onto Polish słów, and is still an English word only as `slow`.
     */
    private suspend fun isWordInAnotherLanguage(word: String, subtype: Subtype): Boolean {
        val active = dictLangFor(subtype) ?: return false
        for (lang in acceptedDictLangs(subtype)) {
            if (lang == active) continue
            val index = lowerIndexForLang(lang)
            if (index.formsOf(index.fold(word)).any { it.equals(word, ignoreCase = true) }) return true
        }
        return false
    }

    /**
     * True if the user has made [word], spelled exactly so, their own: it is in their personal dictionary,
     * by hand or promoted there — which taking a restoration back twice with Backspace does (each counts
     * [WordLearningGate.REJECTION_WEIGHT]). The accent restoration answers to this before anything else,
     * or `game` would become gamę every time it was typed. Merely learned is not enough, the same rung as
     * for any correction: a word in the strip is "never known" ([WordLearningGate.Stage.SUGGESTED]).
     */
    private suspend fun isUsersOwnSpelling(word: String, subtype: Subtype): Boolean = isInUserDictionary(word, subtype)

    /**
     * True if [word] is a known word as written: [isKnownWord], minus the spellings that are known only
     * because their accents fold away (`game` for gamę). Those are exactly the ones word learning has to
     * see, or a restoration taken back could never be remembered.
     */
    private suspend fun isKnownAsWritten(word: String, subtype: Subtype): Boolean =
        isKnownWord(word, subtype) && accentlessSpellingOf(word, subtype) == null

    /** True if [word] is a known dictionary word in any accepted language, or in the user dictionary. */
    /**
     * v2: a rare dictionary entry that is one swapped pair away from a much commoner word, such as `teh`
     * beside `the`. The bundled English list carries a few typos like this, and treating them as known
     * meant they were never corrected. Words the user saved, and words of another enabled language, stay
     * known.
     */
    private suspend fun isListedTypo(word: String, subtype: Subtype, index: LowerIndex): Boolean {
        if (index.lang != "en" || word.length < 3) return false
        val folded = index.fold(word)
        // A name typed with the capital the list gives it, `Horus`, is no slip of "hours".
        if (word != folded && word == index.canonical[folded]) return false
        val own = index.freq[folded] ?: return false
        if (own >= LISTED_TYPO_MAX_FREQ || folded in NO_LISTED_TYPOS) return false
        val nearCommon = (0 until folded.length - 1).any { i ->
            folded[i] != folded[i + 1] && run {
                val swapped = folded.substring(0, i) + folded[i + 1] + folded[i] + folded.substring(i + 2)
                val target = index.freq[swapped] ?: 0
                target >= LISTED_TYPO_TARGET_MIN_FREQ && target - own >= LISTED_TYPO_GAP
            }
        }
        return nearCommon && !isInUserDictionary(word, subtype) &&
            !isLowercaseWordInAnotherLanguage(word.lowercase(), subtype)
    }

    /**
     * v2: a capitalised word in mid-sentence is most likely a name, and mixed case is deliberate. v3 (phase 3):
     * a word cut short is completed from three letters ([minLength]), as the corrector reads it from three. v3
     * (phase 4a): a title's full stop does not start a sentence ([startsSentence]).
     */
    private fun mayLeadWithSpelling(word: String, content: EditorContent, minLength: Int = 4): Boolean {
        if (word.length < minLength || word.drop(1).any { it.isUpperCase() }) return false
        if (!word.first().isUpperCase()) return true
        return startsSentence(content.textBeforeSelection.dropLast(word.length))
    }

    /**
     * v2: the string reader's best fix among the edits a typist makes (a missing letter, an extra letter
     * beside its neighbour, a doubled letter, two neighbours swapped, or one letter replaced by a near key
     * or by another vowel), when it is common and clearly more frequent than every other such fix. Fixes
     * that are not typing slips do not make a word ambiguous, so they are left out of the comparison. Every
     * language but English, which weighs these by [CorrectionDecision].
     */
    private fun clearSpellingFix(typed: String, candidates: List<String>, freq: Map<String, Int>): String? {
        val slips = candidates.filter { CorrectionReaders.isTypingSlip(typed, it, KeyProximityInfo::normSqDistance) }
        val top = slips.firstOrNull() ?: return null
        val topFreq = freq[top] ?: return null
        if (topFreq < CLEAR_FIX_MIN_FREQ) return null
        val runnerUp = slips.drop(1).maxOfOrNull { freq[it] ?: 0 } ?: 0
        if (topFreq - runnerUp < CLEAR_FIX_MARGIN) return null
        return top
    }

    private suspend fun isKnownWord(word: String, subtype: Subtype): Boolean {
        for (lang in acceptedDictLangs(subtype)) {
            val index = lowerIndexForLang(lang)
            if (index.freq.containsKey(index.fold(word))) return true
        }
        // A French elision is a word the language writes constantly and the word list does not hold — 13
        // apostrophe entries in 68,605 — so asking the word list alone underlines `d'une` and `qu'il` as
        // misspellings while `c'est` passes, purely by which ones survived the generator's Hunspell pass.
        // It matters more now that the restoration commits them: correcting into a word the spell checker
        // then marks wrong would be the keyboard contradicting itself. The corpus is the same evidence the
        // restoration uses, so the two can never disagree about what a French word is.
        if (word.any { it == '\'' || it == '’' }) {
            val elisions = elisionsFor(subtype)
            if (elisions.isNotEmpty() &&
                ElisionEvidence.isAttested(elisions, ElisionEvidence.key(DictFold.foldKey(ELISION_LANG, word)))
            ) {
                return true
            }
        }
        return isInUserDictionary(word, subtype)
    }

    /**
     * The accented spellings [word] stands for, when it is known only because its accents were folded
     * away — `zycie` for życie, `hote` for hôte — or null when it is a word as written (issue #451).
     *
     * [isKnownWord] answers on the fold key, which is right for the keyboard's own lookups and wrong for
     * the spell checker: it called `zycie` correct, so the one Polish text it should have marked passed.
     * Only for the languages that fold accents ([DictFold.foldsAccents]): Arabic folds too, but a vowelled
     * مَدْرَسَة is correct Arabic, and underlining it is what its fold exists to stop. A word written this way
     * in any other accepted language, or in the user's own dictionary, is a word.
     */
    private suspend fun accentlessSpellingOf(word: String, subtype: Subtype): List<String>? {
        val spellings = ArrayList<String>()
        for (lang in acceptedDictLangs(subtype)) {
            val index = lowerIndexForLang(lang)
            val forms = index.formsOf(index.fold(word))
            if (forms.isEmpty()) continue
            if (!DictFold.foldsAccents(lang) || forms.any { it.equals(word, ignoreCase = true) }) return null
            // Only what the restoration would offer: `kompozycją` is a correct word the list lacks, not
            // a misspelling of `kompozycja`.
            forms.filterTo(spellings) { AccentRestoration.keepsTypedAccents(word, it) }
        }
        if (spellings.isEmpty() || isInUserDictionary(word, subtype)) return null
        return spellings.distinct()
    }

    /** Dictionary words closest to (a misspelling of) [word], ranked by frequency. */
    private fun correctionsFor(
        folded: String,
        index: LowerIndex,
        prefixIndex: TouchBeamDecoder.PrefixIndex?,
        maxCount: Int,
        contextScore: (cand: String) -> Double,
    ): CorrectionReaders.StringReading = CorrectionReaders.byEditDistance(
        folded = folded,
        freq = index.freq,
        alphabet = index.alphabet,
        prefixIndex = prefixIndex,
        maxCount = maxCount,
        allowDistance2 = true,
        sqDistance = keyDistances(index.lang),
        contextScore = contextScore,
    )

    // --- Next-word prediction (issue #245) ----------------------------------------------------------

    @Volatile
    private var lastContinuations: LearnedContinuations? = null

    /** A new sighting replaces only the affected rows. Reuse the ranking of an unchanged row. */
    private suspend fun learnedAfter(previous: String, lang: String): LearnedContinuations? {
        if (!prefs.wordLearningIsOn || coroutineContext[PrivateTyping] != null) return null
        val words = runCatching { host.learnedPairs(lang).after(previous) }.getOrNull().orEmpty()
        if (words.isEmpty()) {
            lastContinuations = null
            return null
        }
        lastContinuations?.let { if (it.matches(words, lang)) return it }
        return LearnedContinuations(words, lang).also { lastContinuations = it }
    }

    /**
     * Likely continuations of the word before the cursor, for the moment when nothing is being composed —
     * the one case where the strip used to be empty even though the bigram tables were already in memory.
     *
     * Deliberately returns nothing when there is no previous word to condition on. The Smartbar swaps
     * between candidates and the quick actions purely on whether candidates exist, so predicting on an empty
     * field would permanently hide the clipboard/GIF/history row; requiring a previous word keeps that row
     * as it is today whenever the keyboard is opened fresh.
     *
     * Never eligible for auto-commit: these are offers about a word the user has not started typing, so
     * nothing may be inserted without a tap.
     */
    private suspend fun nextWordPredictions(
        subtype: Subtype,
        content: EditorContent,
        maxCandidateCount: Int,
        isPrivateSession: Boolean,
    ): List<SuggestionCandidate> {
        if (!prefs.suggestion.nextWordPrediction.get()) return emptyList()
        if (!isAtPredictionPoint(content.textBeforeSelection, content.phantomSpacePending)) return emptyList()
        val index = lowerIndexFor(subtype)
        val isEnglish = index.lang == "en"
        val context = previousWordsOf(content, index, 2, stopAtLineBreak = true)
        val prevWord = context.lastOrNull()
            ?: return if (isEnglish) {
                WordsAfterMark.after(content.textBeforeSelection).take(maxCandidateCount)
                    .map { nextWord(it, withPronoun(index.canonical[it] ?: it, index.lang), index) }
            } else {
                emptyList()
            }
        val bigrams = bigramsFor(subtype)
        val history = if (isPrivateSession || host.isAddressField() ||
            isEnglish && (!mayChangeUnasked(content.textBeforeSelection) || inCodeSpan(content.textBeforeSelection))
        ) null else learnedAfter(prevWord, index.lang)
        val learnedPairs = history?.ranked.orEmpty().take(maxCandidateCount).map { it.key }
        val saved = if (isEnglish && learnedPairs.isNotEmpty()) userVocabularyFor(subtype) else null
        // Two words of context before one (issue #334). Measured on held-out text, this is the only
        // thing that helps where most predictions are asked for: after "the", "to", "of" — 46 % of all
        // prediction points — a five-times-larger bigram table is worth *exactly nothing*, because
        // those pairs are all in it already and "the" cannot tell "in the" from "at the". The trigram
        // answers about half the time; where it does not, the bigram table is unchanged from before.
        val trigrams = trigramsFor(subtype)
        val deepPrefix = if (context.size >= 2) context.joinToString(" ") else null
        val deepPairs = if (deepPrefix != null && !trigrams.isEmpty) {
            trigrams.topContinuations(deepPrefix, maxCandidateCount).filter { mayBringUp(it, index.lang) }
        } else {
            emptyList()
        }
        val corpusPairs = bigrams.topContinuations(prevWord, maxCandidateCount).filter { mayBringUp(it, index.lang) }

        // A folded table merges `z moją` and `z moja`; it also kept how the corpus wrote the word there.
        fun written(candidate: String): String? =
            deepPrefix?.let { trigrams.spellingOf("$it $candidate")?.first }
                ?: bigrams.spellingOf("$prevWord $candidate")?.first

        // English is written with straight apostrophes here. Its tables hold curly ones too, and `you’re` took a place
        // of the strip beside "you're".
        fun List<String>.straight() = if (isEnglish) map { it.replace('’', '\'') } else this

        val predictions = mergePredictions(
            learnedPairs, phraseOffers(content, index) + deepPairs.straight(), corpusPairs.straight(), maxCandidateCount,
        )
        // A rare word may have just one continuation. Fill empty places only after merging
        // spellings, so two ways of writing the same word don't leave a gap.
        val offers = if (predictions.isEmpty() || isEnglish && predictions.size < minOf(3, maxCandidateCount)) {
            val common = rankedWordsFor(subtype).take(maxCandidateCount).map { index.fold(it) }
            val seen = predictions.mapTo(mutableSetOf()) { it.first }
            predictions + common.filter { it.isNotEmpty() && seen.add(it) }
                .take(maxCandidateCount - predictions.size).map { it to false }
        } else {
            predictions
        }
        return offers.map { (candidate, isLearned) ->
            val text = if (isLearned) {
                val spelling = history?.get(candidate)?.spelling ?: candidate
                saved?.spellingOf(spelling) ?: index.canonical[spelling] ?: spelling
            } else {
                index.spell(candidate, written(candidate))
            }
            nextWord(candidate, withPronoun(text, index.lang), index, isLearned)
        }.let { asLastOfName(it, typed = "", before = "${content.textBeforeSelection} ", subtype, index) }
    }

    /**
     * [offers] for the word after [before], the last word of a name of two spelled as in the name: `Maps` after
     * "google". Space would write that capital, and never sees a word taken from the strip. Not the word as [typed].
     */
    private suspend fun asLastOfName(
        offers: List<SuggestionCandidate>,
        typed: String,
        before: String,
        subtype: Subtype,
        index: LowerIndex,
    ): List<SuggestionCandidate> {
        if (index.lang != "en" || !prefs.correction.autoCapitalization.get() || inCodeSpan(before)) return offers
        val words = wordsBefore(before, index, NamesOfTwoWords.WORDS_BEFORE, stopAtLineBreak = true).ifEmpty { return offers }
        return offers.map { offer ->
            val text = offer.text.toString()
            val inName = NamesOfTwoWords.lastWord(words, index.fold(text))
            val takesCapital = inName != null &&
                !text.equals(typed, ignoreCase = true) && takesCapitalsOf(text, inName) &&
                mayTakeCapitals(inName, before) && !isLowercaseWordInAnotherLanguage(index.fold(text), subtype)
            if (takesCapital && offer is WordSuggestionCandidate) offer.copy(text = inName) else offer
        }
    }

    /** [text] as an offer for the next word, [key] in the list. */
    private fun nextWord(key: String, text: String, index: LowerIndex, isLearned: Boolean = false) =
        WordSuggestionCandidate(
            text = text,
            confidence = (index.freq[key] ?: 0) / 255.0,
            isEligibleForAutoCommit = false,
            sourceProvider = this,
            isLearned = isLearned,
        )

    /**
     * [word] as the strip offers it: the English pronoun with its capital, which the list has in small letters. A word
     * taken from the strip is finished, so the Space that would write the capital ([standaloneCapitalization]) never
     * sees it.
     */
    private fun withPronoun(word: String, lang: String): String =
        standaloneCapitalizationIn(word, lang)?.takeIf { prefs.correction.autoCapitalization.get() } ?: word

    /**
     * Whether the keyboard may bring [word], of the list of [lang], up by itself: as a completion, a correction, a next
     * word or the reading of a swipe. Not a swear word or a slur ([OffensiveWords]), which a user has to type, in full
     * or with a slip that leaves no doubt ([OffensiveTypos]), or to have among their own words: those are offered from
     * there. For a less certain typo, [withLastOffer] can add a swear word for the user to tap. Only English has
     * such a list.
     */
    private fun mayBringUp(word: String, lang: String?): Boolean = lang != "en" || !OffensiveWords.neverOffered(word)

    // --- Touch-decoded corrections (issue #242) -----------------------------------------------------

    /**
     * Corrections decoded from where the user's fingers actually landed (see [CorrectionReaders.byTouch]) on the keys
     * of [layout], as folded keys, or null when that is not possible — no tap evidence for this exact word, no
     * captured key geometry, or the beam found nothing.
     */
    private suspend fun touchCorrectionsFor(
        word: String,
        subtype: Subtype,
        index: LowerIndex,
        maxCount: Int,
        contextScore: (cand: String) -> Double,
        layout: KeyProximityInfo.Layout?,
    ): CorrectionReaders.TouchReading? {
        val points = TouchTrace.pointsFor(word) ?: return null
        if (layout == null) return null
        val prefixIndex = prefixIndexFor(subtype) ?: return null
        val reading = CorrectionReaders.byTouch(
            points = points,
            typed = word,
            folded = index.fold(word),
            freq = index.freq,
            alphabet = index.alphabet,
            prefixIndex = prefixIndex,
            layout = layout,
            maxCount = maxCount,
            contextScore = contextScore,
        ) ?: return null
        return reading
    }

    /**
     * Longer words a half-typed word with a slip in it probably belongs to (issue #381): from the taps on the keys of
     * [layout] where there are any, and from the typed string always — see [CorrectionReaders.completions].
     */
    private suspend fun completionsFor(
        word: String,
        subtype: Subtype,
        index: LowerIndex,
        maxCount: Int,
        contextScore: (cand: String) -> Double,
        layout: KeyProximityInfo.Layout?,
    ): List<String> {
        val prefixIndex = prefixIndexFor(subtype) ?: return emptyList()
        val folded = index.fold(word)
        val points = TouchTrace.pointsFor(word)
        val byTouch = if (points != null && layout != null) {
            CorrectionReaders.completionsByTouch(points, word, folded, prefixIndex, layout, maxCount, contextScore)
        } else {
            emptyList()
        }
        val byString = CorrectionReaders.completionsByString(
            folded, prefixIndex, index.alphabet, maxCount, keyDistances(index.lang), contextScore,
        )
        return CorrectionReaders.completions(byTouch, byString).map { apartIn(index, it) ?: index.canonical[it] ?: it }
    }

    // --- German umlaut / ß restoration (issue #219) -------------------------------------------------

    /** True when [subtype] types German, so the umlaut/ß restoration below applies. */
    private fun isGermanSubtype(subtype: Subtype): Boolean =
        subtype.primaryLocale.language.equals("de", ignoreCase = true)

    /**
     * ASCII / umlaut-less spellings of [word] a German typist might have meant: single vowels a/o/u →
     * ä/ö/ü, the spelled-out digraphs ae/oe/ue → ä/ö/ü, and (when [allowSharpS]) ss → ß. Bounded so a long
     * word doesn't explode combinatorially. Only the caller's dictionary decides which of these are real.
     */
    private fun germanSpellingVariants(word: String, allowSharpS: Boolean): List<String> {
        val out = LinkedHashSet<String>()
        // First read ae/oe/ue as the umlaut the user spelled out (all occurrences at once), then run the
        // single-vowel + ß expansion on both that collapsed form and the raw one.
        val digraph = word
            .replace("ae", "ä").replace("Ae", "Ä").replace("AE", "Ä")
            .replace("oe", "ö").replace("Oe", "Ö").replace("OE", "Ö")
            .replace("ue", "ü").replace("Ue", "Ü").replace("UE", "Ü")
        // The collapsed digraph form itself is a candidate (ueber → über); the expansion below only adds
        // further single-vowel / ß substitutions on top of it.
        if (digraph != word) out.add(digraph)
        for (base in linkedSetOf(word, digraph)) expandGermanVariants(base, allowSharpS, out)
        out.remove(word)
        return out.toList()
    }

    /** Adds every umlaut / ß substitution combination of [base] (bounded) to [out]. */
    private fun expandGermanVariants(base: String, allowSharpS: Boolean, out: MutableSet<String>) {
        // Each site: (index, replacement, consumed length). ss consumes two chars, an umlaut vowel one.
        val sites = ArrayList<Triple<Int, String, Int>>()
        var i = 0
        while (i < base.length) {
            if (allowSharpS && i + 1 < base.length && base[i] == 's' && base[i + 1] == 's') {
                sites.add(Triple(i, "ß", 2)); i += 2; continue
            }
            when (base[i]) {
                'a' -> sites.add(Triple(i, "ä", 1))
                'o' -> sites.add(Triple(i, "ö", 1))
                'u' -> sites.add(Triple(i, "ü", 1))
                'A' -> sites.add(Triple(i, "Ä", 1))
                'O' -> sites.add(Triple(i, "Ö", 1))
                'U' -> sites.add(Triple(i, "Ü", 1))
            }
            i++
        }
        if (sites.isEmpty() || sites.size > MAX_UMLAUT_SITES) return
        val n = sites.size
        for (mask in 1 until (1 shl n)) {
            if (out.size >= MAX_GERMAN_VARIANTS) return
            val sb = StringBuilder(base)
            // Apply the highest-index sites first so earlier indices stay valid when ss (2) becomes ß (1).
            for (b in n - 1 downTo 0) {
                if ((mask shr b) and 1 == 1) {
                    val (idx, repl, len) = sites[b]
                    sb.replace(idx, idx + len, repl)
                }
            }
            out.add(sb.toString())
        }
    }

    // --- The user's own words as correction targets (issue #318 follow-up) ------------------------

    /**
     * Everything the user added by hand for one language and locale, read once and kept in memory.
     *
     * A copy rather than a query, for two reasons. The corrector asks by *edit distance* and looks up a few
     * hundred candidate spellings per keystroke. And the strip used to ask the databases themselves three
     * times per keystroke — is this word the user's own, which of their words start with it, what is stored
     * behind it as a shortcut — which on a Galaxy A55 release build cost 25–70 ms per key press (issue #381):
     * a `LIKE '%word%'` scan of the keyboard's own dictionary each time, and a content-provider call into
     * another process for the system one.
     *
     * The copy is dropped when [DictionaryManager.userVocabularyVersion] moves, which counts every write to
     * either dictionary, and on [onPersonalVocabularyChanged]. Before #381 it was dropped by the latter
     * alone, which the settings screens never call, so a word added there reached the corrector only after
     * a restart.
     */
    private class UserVocabulary(
        val version: Int,
        /** Fold key → stored spelling, for the corrector's edit-distance lookups. */
        val byFold: Map<String, String>,
        /** Every stored spelling with its fold key, in storage order, for completions. */
        val words: List<Pair<String, String>>,
        /** Every stored spelling, lowercased and with straight apostrophes: is a typed word the user's own? */
        val lowercase: Set<String>,
        /** Shortcut, lowercased → what is stored behind it, in storage order. */
        val shortcuts: Map<String, List<String>>,
    ) {
        /**
         * How the user spells [word], whatever its case here: as it is, if they stored it so too. Null if they have
         * stored neither it nor, for a possessive, the name in it.
         */
        fun spellingOf(word: String): String? {
            if (word.lowercase() !in lowercase) {
                return if (word.endsWith("'s")) spellingOf(word.dropLast(2))?.plus("'s") else null
            }
            val stored = words.filter { it.second.equals(word, ignoreCase = true) }.map { it.second }
            return stored.lastOrNull { it == word } ?: stored.lastOrNull()
        }
    }

    private val userVocabularyByLocale = guardedByLock { mutableMapOf<String, UserVocabulary>() }

    override suspend fun onPersonalVocabularyChanged() {
        lastContinuations = null
        userVocabularyByLocale.withLock { it.clear() }
    }

    // An exact match may protect what the user already typed in private. Never offer a private completion.
    private suspend fun userVocabularyFor(subtype: Subtype, exactMatch: Boolean = false): UserVocabulary? {
        if (!exactMatch && coroutineContext[PrivateTyping] != null) return null
        val lang = dictLangFor(subtype) ?: return null
        val dm = runCatching { host.userDictionary() }.getOrNull() ?: return null
        runCatching { dm.load() }
        // Read before the query, so a write that lands while the copy is being built makes the next
        // keystroke build it again rather than keep a copy that already missed it.
        val version = dm.version
        val key = "$lang|${subtype.primaryLocale.localeTag()}"
        return userVocabularyByLocale.withLock { cache ->
            cache[key]?.takeIf { it.version == version } ?: run {
                // A database that is locked now can be read at the next key. Until then the words are those read last,
                // and what was read of it now, nothing, is not kept.
                val entries = runCatching { dm.allFor(subtype.primaryLocale) }.getOrElse { return@withLock cache[key] }
                val byFold = HashMap<String, String>()
                val words = ArrayList<Pair<String, String>>(entries.size)
                val lowercase = HashSet<String>()
                val shortcuts = LinkedHashMap<String, MutableList<String>>()
                for (entry in entries) {
                    val word = entry.word.trim()
                    if (word.isEmpty()) continue
                    val folded = DictFold.foldKey(lang, word)
                    byFold[folded] = word
                    words.add(folded to word)
                    lowercase.add(word.lowercase().replace('’', '\''))
                    entry.shortcut?.takeIf { it.isNotBlank() }?.let { shortcut ->
                        val expansions = shortcuts.getOrPut(shortcut.lowercase()) { ArrayList() }
                        if (word !in expansions) expansions.add(word)
                    }
                }
                UserVocabulary(version, byFold, words, lowercase, shortcuts)
            }.also { cache[key] = it }
        }
    }

    private suspend fun personalWordsFor(subtype: Subtype): Map<String, String> =
        userVocabularyFor(subtype)?.byFold.orEmpty()

    /**
     * The user's own words one edit away from [word] — theirs to be corrected *into*, which no amount of
     * dictionary data can do for them.
     *
     * This closes the gap the maintainer found: a personal word was offered as a prefix completion and
     * protected from autocorrect, but it was invisible to the corrector, because `correctionsFor` filters
     * candidates against the bundled dictionary index and nothing else. So typing a name slightly wrong
     * produced no offer at all, and the word was never marked or committed by space the way a dictionary
     * word is.
     *
     * Distance 1 only, and returned as ordinary correction candidates so the existing auto-commit gate
     * decides whether any of them may be swapped in silently. That gate is the whole safety argument
     * here: every word added to a correction candidate set is a word that correctly typed input can now
     * be rewritten *into* — the lesson from #242, where a bigger dictionary measured negative for exactly
     * that reason.
     */
    private suspend fun personalCorrectionsFor(
        word: String,
        subtype: Subtype,
        index: LowerIndex,
    ): List<String> {
        val personal = personalWordsFor(subtype)
        val learned = learnedSnapshotFor(subtype)
        if (personal.isEmpty() && (learned == null || learned.isEmpty)) return emptyList()
        val folded = index.fold(word)
        val minScore = WordLearningGate.scoreFloorFor(WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS)
        val out = LinkedHashSet<String>()
        for (edit in EditDistance.edits1(folded, index.alphabet)) {
            if (edit == folded) continue
            personal[edit]?.let { out.add(it) }
            learned?.wordForKey(edit, minScore)?.let { out.add(it) }
            if (out.size >= CORRECTION_MAX) break
        }
        return out.toList()
    }

    /**
     * "power-OpAmp" confirms the spelling of "OpAmp" when it is already a suggestion in its own
     * right. Count at most one more use, with the same capitals. Never add a part as a new word.
     */
    private fun wordsForCorrection(learned: LearnedSnapshot?): List<Pair<String, Double>> {
        if (learned == null) return emptyList()
        val offered = WordLearningGate.scoreFloorFor(WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS)
        val proven = WordLearningGate.scoreFloorFor(WordLearningGate.SIGHTINGS_FOR_PROMOTION)
        val words = learned.entriesStartingWith("", offered, Int.MAX_VALUE)
        if (words.none { (word, score) -> score < proven && OwnWords.isMixedCase(word) }) return words
        val evidence = mutableMapOf<String, Double>()
        learned.forEachCompound { compound, score ->
            for (part in compound.split('-')) if (OwnWords.isMixedCase(part)) {
                evidence[part] = maxOf(evidence[part] ?: 0.0, score.coerceAtMost(1.0))
            }
        }
        if (evidence.isEmpty()) return words
        return words.map { entry ->
            val score = evidence[entry.first]
            if (score == null || entry.second >= proven) entry else entry.first to entry.second + score
        }
    }

    /** The user's own words, and the dictionary and learned words they were made from. */
    private class OwnWordsOf(val vocabulary: UserVocabulary?, val learned: LearnedSnapshot?, val words: OwnWords)

    @Volatile
    private var ownWords: OwnWordsOf? = null

    /**
     * The user's own words as English's corrector weighs them ([CorrectionDecision]), made again only when one was
     * added, learned or forgotten.
     */
    private suspend fun ownWordsFor(subtype: Subtype, index: LowerIndex): OwnWords {
        val vocabulary = userVocabularyFor(subtype)
        val learned = learnedSnapshotFor(subtype)
        ownWords?.takeIf { it.vocabulary === vocabulary && it.learned === learned }?.let { return it.words }
        val words = OwnWords.of(
            added = vocabulary?.words.orEmpty(),
            learned = wordsForCorrection(learned),
            fold = index::fold,
        )
        ownWords = OwnWordsOf(vocabulary, learned, words)
        return words
    }

    /** The learned-word snapshot for [subtype], or null when learning is off / there is no dictionary. */
    private suspend fun learnedSnapshotFor(subtype: Subtype): LearnedSnapshot? =
        dictLangFor(subtype)
            ?.takeIf { prefs.wordLearningIsOn && coroutineContext[PrivateTyping] == null }
            ?.let { lang -> runCatching { host.learnedSnapshot(lang) }.getOrNull() }

    private suspend fun isInUserDictionary(word: String, subtype: Subtype): Boolean =
        userVocabularyFor(subtype, exactMatch = true)?.lowercase?.contains(word.trim().lowercase().replace('’', '\'')) == true

    /**
     * The same, but for the slips of the commonest words there are, chosen by hand ([EnglishTypingCorrections]), typed
     * in small letters: only what the user stored in small letters keeps those from being corrected. A Teh among their
     * contacts is written with a capital, and `teh` is far more often "the" all the same. Not so the rest of the
     * misspellings: somebody who knows a Cleary may well write to `cleary`.
     */
    private suspend fun isOwnAsTyped(word: String, subtype: Subtype): Boolean {
        if (!isInUserDictionary(word, subtype)) return false
        return word.any { it.isUpperCase() } || !EnglishTypingCorrections.isCommonSlip(word) ||
            userVocabularyFor(subtype, exactMatch = true)?.spellingOf(word) == word
    }

    override val providerId = ProviderId

    override suspend fun create() {
        // Here we initialize our provider, set up all things which are not language dependent.
        // Start the dictionary-download watcher only now — after the provider is fully constructed and
        // safely published — so the collector never sees uninitialized caches (issue #193).
        startDictionaryWatcher()
    }

    /**
     * Finds out anew which word list serves [subtype]'s language, so that one downloaded since the last activation is
     * picked up, and starts downloading one that is missing. No table is read here, and no database opened: this is all
     * the spell checker asks for, whose first word reads the word list by itself, and nothing but that.
     */
    override suspend fun preload(subtype: Subtype) = withContext(Dispatchers.IO) {
        resolvedDictLang.clear()
        listIsDownloaded.clear()
        maybeDownloadDict(subtype)
    }

    /** The languages whose tables [warm] and [warmOnceTyped] have read, or have tried to ([isWarm]). */
    private val warmed = ConcurrentHashMap<String, Unit>()

    override fun isWarm(subtype: Subtype): Boolean = warmed.containsKey(normalizeLang(subtype.primaryLocale.language))

    /** What [warm] was last asked for, and has to read again once a download has emptied the caches; null if never. */
    @Volatile
    private var lastWarm: Pair<Subtype, Boolean>? = null

    /** The language a letter was last typed in, for [warmOnceTyped]; empty before the first. */
    private val typedIn = MutableStateFlow("")

    override val isIncomplete: Boolean get() = packs.hasFailed || unreadableLists.isNotEmpty()

    /**
     * Two things side by side, the tables ([warmTables]) and what is the user's own: that one opens two databases and
     * asks another process for the system's dictionary, which takes a time of its own on the first start of the day.
     * [suggest] waits for both.
     */
    override suspend fun warm(subtype: Subtype, forTyping: Boolean) {
        lastWarm = subtype to forTyping
        // Another try for what could not be read before. No lock is taken for it: the language typed before this one
        // may hold it for seconds yet, reading a list that cannot be stopped half-way.
        packs.retryFailed()
        unreadableLists.clear()
        try {
            withContext(Dispatchers.IO) {
                if (forTyping) {
                    launch { warmOwnWords(subtype) }
                    warmTables(subtype)
                } else {
                    wordDataFor(subtype)
                }
            }
        } finally {
            if (forTyping && !hasContextAsText(subtype)) markWarm(subtype)
        }
    }

    /**
     * The word pairs and triples of a language that has them as text. They take two or three times as long as its word
     * list, and only a word that follows another asks for them: so they wait for the first letter, and somebody who
     * only dictates does not have them read at every start. English has them packed, and [warm] reads them.
     */
    override suspend fun warmOnceTyped(subtype: Subtype) {
        if (!hasContextAsText(subtype)) return
        typedIn.first { it == normalizeLang(subtype.primaryLocale.language) }
        try {
            withContext(Dispatchers.IO) { inOrder({ bigramsFor(subtype) }, { trigramsFor(subtype) }) }
        } finally {
            markWarm(subtype)
        }
    }

    private fun hasContextAsText(subtype: Subtype): Boolean = dictLangFor(subtype).let { it != null && it != "en" }

    /** Not where a switch of language ended the reading. Where it failed, though, there is nothing left to wait for. */
    private suspend fun markWarm(subtype: Subtype) {
        if (currentCoroutineContext().isActive) warmed[normalizeLang(subtype.primaryLocale.language)] = Unit
    }

    /**
     * The tables [suggest] and [revisionBefore] ask for, in the order the typist needs them: what corrects the first
     * word, then what the words before it say.
     */
    private suspend fun warmTables(subtype: Subtype) = coroutineScope {
        inOrder(
            { prefixIndexFor(subtype) },
            {
                val ranked = rankedWordsFor(subtype)
                prefixOrderFor(subtype, ranked, rankedFoldKeysFor(subtype, ranked))
            },
        )
        // The languages typed beside this one, whose lists every word is looked up in as well. Beside the rest and not
        // after it: one that is read from text takes longer than all there is for English.
        launch {
            for (lang in acceptedDictLangs(subtype)) {
                ensureActive()
                lowerIndexForLang(lang)
            }
        }
        if (dictLangFor(subtype) != "en") return@coroutineScope
        inOrder(
            { packs.fixes },
            { packs.leftAsTyped },
            { packs.otherLanguages },
            // Both come with the list that ships; one that was downloaded has them made of its words.
            { prefixIndexFor(subtype)?.letters },
            { lowerIndexFor(subtype).placeOf("") },
            { packs.context },
            { phrases },
            { longSpellings(subtype, lowerIndexFor(subtype)) },
            // In a job of its own, not waited for: the pairs are skipped until this one is in ([englishApostrophes]).
            { if (tuning.apostrophePairs) readApostropheTables() },
        )
    }

    /**
     * Reads one table after the other, because one takes several times its size while its text is read. A switch of
     * language stops this between two of them; the one being read is finished and kept.
     */
    private suspend fun inOrder(vararg tables: suspend () -> Unit) {
        for (read in tables) {
            currentCoroutineContext().ensureActive()
            read()
        }
    }

    /** The user's dictionaries and, while learning is on, what was learned from the user's typing. */
    private suspend fun warmOwnWords(subtype: Subtype) {
        val lang = dictLangFor(subtype) ?: return
        // First, since it may take words out of both. It waits for the word list, which is being read anyway.
        runCatching { forgetAccentlessLearnedWords(subtype) }
        userVocabularyFor(subtype)
        learnedSnapshotFor(subtype)
        // The two of them as English's corrector weighs them.
        if (lang == "en") {
            ownWordsFor(subtype, lowerIndexFor(subtype))
            if (prefs.wordLearningIsOn) stripChoices
        }
        if (!prefs.wordLearningIsOn) return
        if (prefs.suggestion.nextWordPrediction.get()) runCatching { host.learnedPairs(lang) }
    }

    /**
     * What the keyboard learned long ago and never saw again expires here (issue #318), with learning and suggestions
     * switched off as well: that only deletes.
     */
    override suspend fun tidy(subtype: Subtype) = withContext(Dispatchers.IO) {
        dictLangFor(subtype)?.let { lang -> runCatching { host.pruneLearned(lang) } }
        Unit
    }

    /**
     * Once per language that folds its accents: forgets the words the keyboard learned only because it
     * could not see them (issue #451).
     *
     * Before Polish folded, `czesc` was a word the dictionary did not know, typed again and again by
     * everyone who writes without diacritics — exactly what word learning exists to pick up, and from the
     * third time on it sat in the personal dictionary. With the fold it is cześć without its accents, and a
     * personal-dictionary entry is what tells the restoration a spelling is meant ([isUsersOwnSpelling]).
     * Left alone, the vocabulary the keyboard built would be what keeps it from restoring exactly that
     * user's commonest words. Seen on the emulator: two sightings under the previous release were enough.
     *
     * A word the user added by hand has no learned row and stays where it is; one the keyboard promoted
     * leaves the personal dictionary with its row, as forgetting it from the strip does
     * (`NlpManager.forgetLearnedWord`). Afterwards the same spelling can only come back by taking a
     * restoration back twice, which is meant.
     */
    private suspend fun forgetAccentlessLearnedWords(subtype: Subtype) {
        val lang = dictLangFor(subtype)?.takeIf { DictFold.foldsAccents(it) } ?: return
        val index = lowerIndexForLang(lang)
        // Not before the word list is there: it is what tells an accent-less spelling from a word.
        if (index.freq.isEmpty()) return
        // To its end, whatever language is switched to meanwhile: once the learned rows are gone, nothing says any more
        // which words of the personal dictionary have to follow them.
        withContext(NonCancellable) {
            val forgotten = host.forgetLearnedWordsOnce(lang, "accentless_forgotten") { entry ->
                val forms = index.formsOf(index.fold(entry.word))
                forms.isNotEmpty() && forms.none { it.equals(entry.word, ignoreCase = true) } &&
                    forms.any { AccentRestoration.keepsTypedAccents(entry.word, it) }
            } ?: return@withContext
            val promoted = forgotten.filter { it.promoted }
            if (promoted.isNotEmpty()) {
                val dao = runCatching { DictionaryManager.default().florisUserDictionaryDao() }.getOrNull()
                for (entry in promoted) {
                    runCatching {
                        dao?.queryExactFuzzyLocale(entry.word, subtype.primaryLocale)?.forEach { dao.delete(it) }
                    }
                }
                onPersonalVocabularyChanged()
            }
            if (forgotten.isNotEmpty()) {
                flogInfo { "forgot ${forgotten.size} accent-less learned $lang words (${promoted.size} promoted)" }
            }
        }
    }

    private suspend fun mayUseListedFix(word: String, before: String, subtype: Subtype, index: LowerIndex): Boolean =
        !isAmongItsLike(word, before, index) && !isOwnAsTyped(word, subtype) &&
            !isLowercaseWordInAnotherLanguage(word.lowercase(), subtype)

    /** Use the same spelling and case for a known slip on the keyboard and in Android's spell checker. */
    private fun englishFixFor(word: String, subtype: Subtype, index: LowerIndex): String? {
        if (index.lang != "en") return null
        val table = englishCorrections
        return EnglishTypingCorrections.correctionFor(
            word, subtype.primaryLocale.language, prefs.correction.autoCapitalization.get(),
            table.fixes, table.lowerCaseOnly,
        )?.let { smallIfTypedSmall(it, word) }
    }

    override suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): SpellingResult {
        val trimmed = word.trim()
        // Pasted text can include long strings without spaces. Don't build a set of edits for those.
        if (trimmed.length !in 2..WordRun.MAX_LENGTH || !isDictionaryJudgeable(trimmed)) {
            return SpellingResult.validWord()
        }
        // No dictionary for this language (#265): say nothing rather than underline every word of it.
        if (lowerIndexFor(subtype).freq.isEmpty()) return SpellingResult.unspecified()
        val fixes = inSession(isPrivateSession) {
            spellingFixesFor(trimmed, subtype, precedingWords, maxSuggestionCount)
        }
        return if (fixes == null) SpellingResult.validWord() else SpellingResult.typo(fixes.toTypedArray())
    }

    /**
     * What the spell checker underlines [word] for: the words it may have been, none where nothing is close, or null
     * where it is right as it stands. Apart from [spell], whose results only exist on a device.
     */
    internal suspend fun spellingFixesFor(
        word: String,
        subtype: Subtype,
        precedingWords: List<String>,
        maxCount: Int,
    ): List<String>? {
        val index = lowerIndexFor(subtype)
        // The system can ask whether to underline a word without asking for any suggestions.
        if (index.lang == "en" && '-' in word) {
            host.pickedAfterUndo("en", word)?.let { chosen ->
                return if (maxCount > 0) listOf(spelledLike(word, chosen)) else emptyList()
            }
        }
        if (isKnownWord(word, subtype)) return accentlessSpellingOf(word, subtype)?.take(maxCount.coerceAtLeast(0))
        val before = precedingWords.joinToString("") { "$it " }
        if (staysAsTyped(word, before, index)) return null
        if (index.lang == "en" && '-' in word &&
            NameContext.hyphenated(index.fold(word.substringBefore('-')), index.fold(word.substringAfter('-')))
        ) return null
        if (maxCount <= 0 && (index.lang != "en" || !NameContext.fits(word, precedingWords))) {
            return emptyList()
        }
        if (index.lang != "en") {
            val prevWord = precedingWords.lastOrNull()
                ?.takeLastWhile { DictFold.isWordChar(it) || it == '\'' }
                ?.let { index.fold(it) }?.takeIf { it.isNotEmpty() }
            val context = bigramContextScore(prevWord, if (prevWord != null) bigramsFor(subtype) else NgramIndex.EMPTY)
            return correctionsFor(index.fold(word), index, prefixIndexFor(subtype), maxCount, context)
                .words.map { index.canonical[it] ?: it }
        }

        val typed = word.replace('’', '\'')
        val text = before.replace('’', '\'')
        val folded = index.fold(typed)
        val initial = typed.firstOrNull()?.isUpperCase() == true
        val capitals = initial && typed.length > 1 && typed.all { it.isUpperCase() || it == '\'' }
        val lookup = if (capitals) folded else typed
        val fromTable = englishFixFor(lookup, subtype, index) ?: Contractions.spellingFor(folded)
        val direct = fromTable?.takeIf { fix ->
            !isProtectedToken(lookup, text) && !inCodeSpan(text) &&
                (!hasCapitalInSentence(lookup, text) || mayReplaceName(lookup, fix, index)) &&
                !isAmongItsLike(typed, text, index) && fix.split(' ').none { AutoCommitGate.isTaboo(it) }
        }
        val swearing = clearTypoOf(typed, subtype, precedingWords, index)
        // A spell check can run before the keyboard opens. A word on its own needs only the word list.
        val previous = wordsBefore(text, index, 2, stopAtLineBreak = true)
        val prefix = prefixIndexFor(subtype)
        val order = EnglishSpellingOrder(
            folded, previous, wordChances(index, withContext = previous.isNotEmpty()), keyDistances("en"),
            index, title = initial && typed.drop(1).none { it.isUpperCase() }, capitals = capitals,
        )
        val reading = correctionsFor(folded, index, prefix, maxOf(1, maxCount), order::score)
        val preferred = swearing ?: direct
        // A greeting or introduction can explain a word the dictionary cannot match. Check
        // for a match even if Android only asks for the underline.
        if (preferred == null && reading.words.isEmpty() && NameContext.fits(word, precedingWords) &&
            (initial || prefix != null && prefix.letters.meanLog(folded) >= NameContext.MIN_LETTER_SCORE)
        ) return null
        if (maxCount <= 0) return emptyList()
        val options = if (preferred == null) order.fill(reading, prefix, maxCount) else reading.words
        val fixes = options.map { index.canonical[it] ?: it }.filter { mayBringUp(it, "en") }
        val better = if (swearing == null && direct != null && text.isNotEmpty()) {
            fixes.firstOrNull()?.takeIf { order.prefer(index.fold(it), index.fold(direct)) }
        } else null
        return (listOfNotNull(better, preferred) + fixes).distinctBy { it.lowercase() }.take(maxCount).map { fix ->
            val written = if (capitals) fix.uppercase() else smallIfTypedSmall(withFirstCapital(fix, initial), typed)
            if ('’' in word) written.replace('\'', '’') else written
        }
    }

    /**
     * The swear word that [word], after [precedingWords], is a clear slip of ([OffensiveTypos]), as the corrector finds
     * it, or null. Of all the spell checker offers only this needs it to be clear, and only near one of these words are
     * the tables read that say so.
     */
    private suspend fun clearTypoOf(
        word: String,
        subtype: Subtype,
        precedingWords: List<String>,
        index: LowerIndex,
    ): String? {
        val before = precedingWords.joinToString("") { "$it " }
        if (!OffensiveTypos.isNear(index.fold(word), keyDistances(index.lang))) return null
        if (isProtectedToken(word, before)) return null
        val context = wordsBefore(before, index, 2)
        return decisionOn(
            subtype, index, word, before, context, contextScoreFor(subtype, context), layout = null,
            own = ownWordsFor(subtype, index), isName = hasCapitalInSentence(word, before), rules = Rules(),
        )?.clearTypoOf?.let { asWritten(it.text, index) }
    }

    // --- Where a word ends (issue #318, round 3) ------------------------------------------------------

    override fun continuesWord(composingWord: String, char: Char): Boolean =
        WordRun.continuesRun(composingWord, char)

    // --- Words a language always capitalises (issue #333) ---------------------------------------------

    /**
     * English writes its first-person pronoun with a capital wherever it stands, and it is the only
     * one-letter word in any of our languages that does.
     *
     * Not expressible in the dictionary, which is where every other capitalisation here comes from
     * (see the noun block in [suggest]): `en.json` stores `i` in lowercase at frequency 254 and has no
     * `I` entry at all — correctly, because a lone lowercase `i` is right in "i.e.", in a roman
     * numeral and in an identifier. The dictionary describes the word; this describes the sentence it
     * stands in, and the caller supplies that context by only asking at a space.
     *
     * Strictly English. Polish `i` means *and*, Italian `i` is a plural article; both are among the
     * commonest words in those languages, and capitalising them would be a visible regression rather
     * than a fix. The language is the active subtype's, and beyond that what the text before says: many who
     * write Polish and English do so on the English keyboard ([OtherLanguages]).
     */
    override fun standaloneCapitalization(word: String, before: String, subtype: Subtype): String? =
        standaloneCapitalizationIn(word, subtype.primaryLocale.language)
            ?.takeUnless { word == "i" && PackageCommand.isShortInstall(before) }
            ?.takeUnless { packs.otherLanguagesIfRead?.isOneOfThem(word, before) == true }

    /**
     * The composing region, widened to keep an e-mail or web address in one piece (issue #318).
     *
     * The break iterator does the work it always did; [WordRun.runStart] then asks how far left the run
     * at the cursor really reaches. Two cases, and the second is the one that is easy to miss: when the
     * text ends on `@` or on a dot inside a domain, the iterator reports no word at all (`WORD_NONE`),
     * which would clear the composing region mid-address and throw away the word the learner is waiting
     * for. So a run found by the backward walk stands on its own, without the iterator's blessing.
     */
    override suspend fun determineLocalComposing(
        subtype: Subtype,
        textBeforeSelection: CharSequence,
        breakIterators: BreakIteratorGroup,
        localLastCommitPosition: Int,
    ): EditorRange {
        val base = super<SuggestionProvider>.determineLocalComposing(
            subtype, textBeforeSelection, breakIterators, localLastCommitPosition,
        )
        val end = textBeforeSelection.length
        val boundary = if (base.isValid) base.start else end
        val wordStart = if (subtype.primaryLocale.language == "en") {
            Contractions.startOfSlip(textBeforeSelection, boundary)
        } else boundary
        val start = WordRun.runStart(textBeforeSelection, wordStart)
        return when {
            base.isValid -> if (start < base.start) EditorRange(start, base.end) else base
            start < end -> EditorRange(start, end)
            else -> base
        }
    }

    /**
     * [content] with [word], the composing one, in small letters, where it is in capitals only because everything
     * around it is ([isShouted]) or because it is stressed ([isStressed]), or null. What would be done about it in
     * small letters is then done, in capitals. English only.
     */
    private suspend fun inSmallLettersIfShouted(
        word: String,
        subtype: Subtype,
        content: EditorContent,
    ): EditorContent? {
        if (!word.first().isUpperCase()) return null
        val index = lowerIndexFor(subtype)
        val before = content.textBeforeSelection.removeSuffix(word)
        if (index.lang != "en") return null
        val isLoud = isShouted(word, before) { index.canonical[it] == it } ||
            isStressed(word, before) { index.freq.containsKey(it) }
        if (!isLoud) return null
        val small = word.lowercase()
        // The place of every letter in the text stays what it was.
        if (small.length != word.length) return null
        return content.copy(text = before + small + content.text.substring(before.length + word.length))
    }

    /**
     * [candidate], found for the word [typed] in capitals as if it were in small letters. The user's own words and what
     * they stored behind a shortcut stay as they are stored: capitals would break a web address, and a learned word
     * would be learned anew in them.
     */
    private fun inCapitals(candidate: SuggestionCandidate, typed: String): SuggestionCandidate {
        if (candidate !is WordSuggestionCandidate) return candidate
        if (candidate.isLearned || candidate.text.any { !DictFold.isWordChar(it) && it !in " '’-" }) {
            return candidate.copy(isEligibleForAutoCommit = false)
        }
        val text = candidate.text.toString().uppercase()
        // The capital of a name is there already.
        return candidate.copy(text = text, isEligibleForAutoCommit = candidate.isEligibleForAutoCommit && text != typed)
    }

    private suspend fun offerSpellingVariants(
        subtype: Subtype,
        content: EditorContent,
        index: LowerIndex,
        word: String,
        autoCorrectOn: Boolean,
        out: MutableMap<String, SuggestionCandidate>,
        cased: (String) -> String,
    ) {
        // German umlaut/ß restoration (issue #219) runs FIRST, so the correct spelling leads the strip and a
        // non-word is auto-committed even when the ASCII form prefixes real words (fur→für). Because this
        // fills [out], the generic edit-distance autocorrect below stands aside for these words, so a plain
        // substitution never wins over the umlaut form (Madchen→Mädchen, not Machen). Dictionary-driven, so
        // only real words are produced; a validly-typed word is never swapped, only offered (schon→schön).
        // ß-restoration is off for Swiss German (de-CH), which has no ß.
        if (isGermanSubtype(subtype) && word.length >= 3) {
            val allowSharpS = !subtype.primaryLocale.country.equals("CH", ignoreCase = true)
            val variants = germanSpellingVariants(word, allowSharpS).mapNotNull { v ->
                index.freq[v.lowercase()]?.let { f -> Triple(v, f, index.canonical[v.lowercase()] ?: v) }
            }
            if (variants.isNotEmpty()) {
                val prevWord = previousWordOf(content, index)
                val bigrams = if (prevWord != null) bigramsFor(subtype) else NgramIndex.EMPTY
                val ctx = bigramContextScore(prevWord, bigrams)
                val ranked = variants.sortedByDescending { (v, f, _) -> ln((f + 1).toDouble()) + ctx(v.lowercase()) }
                val typedIsWord = index.freq.containsKey(word.lowercase())
                // Keep the typed word tappable, left-most, to bypass the restoration (issue #150).
                out[word.lowercase()] = WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                )
                ranked.forEachIndexed { i, (_, f, canonical) ->
                    val text = cased(canonical)
                    out.putIfAbsent(
                        text.lowercase(),
                        WordSuggestionCandidate(
                            text = text,
                            confidence = f / 255.0,
                            // Auto-swap only the top variant of a NON-word; a validly typed word stays the
                            // user's choice and the variant is merely offered.
                            isEligibleForAutoCommit =
                                i == 0 && autoCorrectOn && !typedIsWord && f >= AUTOCORRECT_MIN_FREQ,
                            sourceProvider = this,
                        ),
                    )
                }
            }
        }

        // Spelling restoration for the folding languages (issue #265, extended to French in #306). The
        // base keyboard carries only ا, ي and the plain letters; أ إ آ ى ک ی hide behind long presses, so
        // people type the bare form and the review that prompted this asked for exactly that to be fixed —
        // "correcting text when there's a writing error", where in Arabic most writing errors *are* these
        // variants. French is the same shape with different letters: é è ê ç à sit behind long presses too,
        // and hote for hôte is the same kind of miss as ان for أن.
        //
        // Because the dictionary was filtered through Hunspell, it holds only correct spellings: ان is not
        // in it, أن is; hote is not, hôte is. So a typed form whose fold key exists but whose own spelling
        // does not is a spelling to restore, and every dictionary word sharing that key is a legitimate
        // reading — أن، إن، آن all go in the strip, most frequent first, rather than the keyboard guessing
        // which was meant.
        //
        // **This block is what keeps the fold from costing more than it gives**, and the French case shows
        // why it cannot be skipped: isKnownWord answers on the fold key, so hote counts as known, and the
        // correction path below — which is gated on !isKnown — never sees it. Without this, hôte would
        // appear only as an ordinary prefix completion and never be committed automatically, exactly the
        // failure the German noun block further down exists to undo.
        //
        // Correctly spelled words are untouched by construction: `forms.none { it == word }` is false for
        // ou, a, cote and every other word that is itself in the dictionary, so the block never fires on
        // them. It only ever offers something for a spelling the language does not have.
        //
        // Length 2 rather than the 3 the German and apostrophe blocks use: Arabic's most-written words are
        // two letters (من، في، ما), and فى → في is exactly the fix being asked for. It suits French as
        // well — ca → ça is worth having, while ou and a are real words and never reach here.
        if (DictFold.hasNonTrivialFold(index.lang) && word.length >= 2) {
            val key = index.fold(word)
            val forms = index.formsOf(key)
            // What the previous word says about the accents (issue #451), for the languages where that
            // was measured: Polish `czesc` is `część` after `jedna` and `cześć` on its own, and `ze` is
            // `że` after `wiem`. See [AccentRestoration].
            val evidence = if (forms.isNotEmpty() && index.lang in AccentRestoration.LANGS) {
                previousWordOf(content, index)?.let { prev ->
                    val bigrams = bigramsFor(subtype)
                    bigrams.spellingOf("$prev $key")?.let { (spelling, count) ->
                        AccentRestoration.Evidence(spelling, count, bigrams.countOf("$prev $key"))
                    }
                }
            } else {
                null
            }
            // Compared in the casing the word was typed in: a sentence-initial `Ek` or `Je` *is* the
            // dictionary's `ek` and `je`. Compared as stored, it read as a spelling to restore, and the
            // strip held `Ek` as a correction of `Ek` — harmless until the next word's suggestions were
            // late (the first words after Afrikaans loaded, on the emulator): the space then took the
            // stale `Ek` and wrote it over `praat`.
            val typedIsForm = forms.any { it == word || cased(it) == word }
            // A spelling the user has made their own — put in the personal dictionary, or promoted there by
            // taking the restoration back — is never restored again.
            val ownSpelling = forms.isNotEmpty() && isUsersOwnSpelling(word, subtype)
            val rival = if (typedIsForm && !ownSpelling) AccentRestoration.rival(word, forms, evidence) else null
            if (rival != null) {
                // A correct word the sentence would spell differently: offered beside it, and swapped in
                // on Space only when the corpus leaves next to no doubt. The typed word stays left-most.
                val (form, mayReplace) = rival
                val freq = wordDataFor(subtype)[form] ?: index.freq[key] ?: 0
                // Under its own key, not [TYPED_WORD_KEY]'s: it is a dictionary word, and the completions
                // below would otherwise list it a second time.
                out[word.lowercase()] = WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                )
                out.putIfAbsent(
                    form.lowercase(),
                    WordSuggestionCandidate(
                        text = cased(form),
                        confidence = freq / 255.0,
                        isEligibleForAutoCommit = mayReplace && autoCorrectOn && freq >= AUTOCORRECT_MIN_FREQ,
                        sourceProvider = this,
                    ),
                )
            }
            // A word the user's other keyboard language writes exactly so is theirs (#190): with English
            // beside Polish, `slow` and `sad` must not become słów and sąd.
            val restorations =
                if (forms.isNotEmpty() && !typedIsForm && !ownSpelling && !isWordInAnotherLanguage(word, subtype)) {
                    AccentRestoration.restorations(index.lang, word, forms, evidence)
                } else {
                    emptyList()
                }
            // The usual floor for a silent swap, except where the restoration was measured without one.
            val restoreFloor =
                if (index.lang in AccentRestoration.LANGS) AccentRestoration.MIN_FREQ else AUTOCORRECT_MIN_FREQ
            if (restorations.isNotEmpty()) {
                // Keep the typed spelling tappable and left-most so the restoration can be bypassed (#150).
                out[TYPED_WORD_KEY + key] = WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                )
                // Each spelling reports its own frequency, not the key's — they are ordered by it, so
                // showing them all at the most frequent one's confidence would flatten that order away.
                val data = wordDataFor(subtype)
                restorations.forEachIndexed { i, form ->
                    val freq = data[form] ?: index.freq[key] ?: 0
                    out.putIfAbsent(
                        form.lowercase(),
                        WordSuggestionCandidate(
                            text = cased(form),
                            confidence = freq / 255.0,
                            // Only the first spelling — the sentence's choice, else the most frequent —
                            // may be swapped in silently, and only if it is common enough to be worth
                            // overriding what was actually typed.
                            isEligibleForAutoCommit = i == 0 && autoCorrectOn && freq >= restoreFloor,
                            sourceProvider = this,
                        ),
                    )
                }
            }
        }
    }

    private suspend fun offerApostrophes(
        subtype: Subtype,
        content: EditorContent,
        index: LowerIndex,
        word: String,
        before: String,
        autoCorrectOn: Boolean,
        out: MutableMap<String, SuggestionCandidate>,
        cased: (String) -> String,
    ) {
        // Apostrophe/contraction restoration (issue #212): "whats"→"what's", "cant"→"can't", "dont"→"don't",
        // "im"→"I'm". The apostrophe-less form is often itself a dictionary word (so the generic correction
        // path below skips it), yet the apostrophe form is usually what was meant and more common. Offered at
        // the front of the strip as a tap suggestion — not auto-committed, so a genuine "ill"/"well" is never
        // silently turned into "i'll"/"we'll".
        //
        // French gets nothing at all out of that loop and needs the most: elisions are 4 % of everything
        // written in the language, and the word list holds 13 apostrophe entries in 68,605 words, because
        // the generator's Hunspell pass splits on the apostrophe and keeps only what follows it. So the
        // forms are rebuilt from a prefix and a known suffix — and rebuilding is exactly as able to produce
        // "n'on" from "non" as "j'aime" from "jaime", since "on" is a word and `n'` is a prefix. The corpus
        // is what tells the two apart, and it decides both whether a form is offered at all and whether it
        // may be taken silently; [ElisionEvidence] carries the measurements.
        // v2: English also restores two-letter forms (im → I'm); the margin below keeps that conservative.
        val apostropheMinLength = if (index.lang == "en") 2 else 3
        if (word.length >= apostropheMinLength && word.none { it == '\'' || it == '’' }) {
            val typedFreq = index.freq[index.fold(word)] ?: 0
            // Corpus key → its frequency on the dictionary's 128..255 scale and the spelling to show.
            // Insertion order is the order they reach the strip.
            val forms = LinkedHashMap<String, Pair<Int, String>>()
            (1 until word.length)
                .map { word.substring(0, it) + "'" + word.substring(it) }
                .mapNotNull { v -> index.fold(v).let { k -> index.freq[k]?.let { f -> f to (index.canonical[k] ?: v) } } }
                .filter { it.first > typedFreq }
                .sortedByDescending { it.first }
                .forEach { (freq, canonical) ->
                    forms.putIfAbsent(ElisionEvidence.key(index.fold(canonical)), freq to canonical)
                }

            // French elisions, rebuilt because the word list does not hold them, and kept only when the
            // corpus is on record as writing them. The frequency shown is the suffix's — the full form has
            // none of its own — which is also what orders them among themselves.
            val corpus = elisionsFor(subtype)
            var rebuilt = false
            if (corpus.isNotEmpty()) {
                frenchElisionSplits(word)
                    .mapNotNull { (prefix, suffix) ->
                        val suffixKey = index.fold(suffix)
                        val canonical = index.canonical[suffixKey] ?: return@mapNotNull null
                        val display = "$prefix'$canonical"
                        val key = ElisionEvidence.key(index.fold(display))
                        if (ElisionEvidence.isAttested(corpus, key)) Triple(key, index.freq[suffixKey] ?: 0, display)
                        else null
                    }
                    .sortedByDescending { it.second }
                    .forEach { (key, freq, display) ->
                        if (forms.putIfAbsent(key, freq to display) == null) rebuilt = true
                    }
            }

            // What may be swapped in silently. Only a single unambiguous reading, and only when the corpus
            // is lopsided enough to say the apostrophe-less spelling was a slip rather than a word
            // ([ElisionEvidence.DOMINANCE]). Every other language stays tap-only, because "ill", "well" and
            // "its" are exactly as common as the contractions they would be rewritten into.
            val frenchKey = forms.keys.singleOrNull()?.takeIf {
                autoCorrectOn && index.lang == ELISION_LANG &&
                    ElisionEvidence.mayReplace(corpus, ElisionEvidence.key(index.fold(word)), it)
            }
            // v2: English restores the apostrophe on Space when the dictionary makes the apostrophe form
            // clearly the commoner one (dont → don't, youre → you're), except for bare forms that are
            // often meant as typed. The strongest form must also stand clear of any second one.
            // v3: never over the misspelling table's fix, which may already hold the slot (see [englishCorrections]).
            // v3 (phase 3): nor when the words before expect the bare form more than the apostrophe one: "closed
            // on mondays" is a plural, whatever the two spellings' frequencies say, and the capital is left to
            // the noun rule below.
            // v3 (phase 4a): nor, for a word that is one as typed, a contraction after an article or a possessive,
            // where none can stand (rule 3: "his wont"), or a possessive (rule 4: `apples`, `mondays`). Both are
            // still offered in the strip. Rule 4 holds for a word the list leaves out too: `iphones`, `gpus` and `ubers`
            // are missing from it, and their possessives are not.
            // v3 (apostrophe pairs): of the pairs' plain words, only `cant` and `wont` get this far, the others being bare
            // words or rarer as contractions. Once the pairs' table is read, those weigh them ([slipAtSpace]), like
            // the other eight.
            val leftToPairs = apostrophesDecide && index.fold(word) in ApostrophePairs.PAIRS
            val englishKey = if (autoCorrectOn && index.lang == "en" && word.lowercase() !in ENGLISH_BARE_WORDS &&
                !leftToPairs && out.values.none { it.isEligibleForAutoCommit }
            ) {
                val ranked = forms.entries.toList()
                val previous = previousWordsOf(content, index, 2, stopAtLineBreak = true)
                ranked.firstOrNull()?.takeIf { (_, top) ->
                    // "Why's" and "whys" are close in the dictionary. At the start of a question
                    // the contraction wins. Keep the plural in "the whys and hows" and "5 whys".
                    val opensQuestion = top.second == "why's" && (previous.lastOrNull() in BEFORE_WHY_IS ||
                        startsSentence(before) || before.trimEnd().lastOrNull() == ',')
                    (top.first - typedFreq >= CONTRACTION_MARGIN || opensQuestion) &&
                        (ranked.getOrNull(1)?.value?.first ?: 0) < top.first
                }?.takeIf { (_, top) ->
                    val ctx = contextScoreFor(subtype, previous)
                    ctx(index.fold(top.second)) >= ctx(index.fold(word))
                }?.takeIf { (_, top) ->
                    // Only for a word that is one as typed. Rule 3 leaves `'s` alone: after "her" it is often a
                    // contraction ("tell her what's new"), and a possessive is rule 4's.
                    val form = index.fold(top.second)
                    val contractionAfterArticle =
                        previous.lastOrNull() in ARTICLES_AND_POSSESSIVES && !form.endsWith("'s")
                    // For a word the list leaves out, nothing where it is meant as typed ([staysAsTyped]): no
                    // possessive for a plural (rule 4, `iphones` but not `companys`), no `li'l` for `lil`. And no rare
                    // form that is neither a contraction nor a name (`d'or`).
                    if (typedFreq == 0) {
                        !staysAsTyped(word, before, index) && !isOfOneLetter(form) &&
                            (top.first >= APOSTROPHE_FORM_MIN_FREQ || isContraction(form) || isNameInO(form))
                    } else {
                        val key = index.fold(word)
                        !isPossessiveOf(key, form) && !contractionAfterArticle &&
                            !ChatSpellings.isMeantAfter(before, key)
                    }
                }?.key
            } else null
            val autoCommitKey = frenchKey ?: englishKey
            // An English word the list leaves out is shown too where nothing is put in its place (`iphones`): the forms
            // below fill the strip, and the corrector then adds it no more.
            val unlisted = index.lang == "en" && typedFreq == 0 && forms.isNotEmpty()
            if (rebuilt || autoCommitKey != null || unlisted) {
                // Keep the typed spelling tappable and left-most, so an elision can be refused before it is
                // taken and a real word is never pushed out of the strip by one (issue #150). Under its own
                // plain key, like the German restoration above, so the completion walk does not add it twice.
                out.putIfAbsent(
                    word.lowercase(),
                    WordSuggestionCandidate(
                        text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                    ),
                )
            }
            forms.forEach { (key, entry) ->
                val (freq, canonical) = entry
                // English "I" contractions are stored lowercase in the dictionary; show them capitalised.
                val display = if (canonical.startsWith("i'")) "I" + canonical.substring(1) else cased(canonical)
                out.putIfAbsent(
                    display.lowercase(),
                    WordSuggestionCandidate(
                        text = display, confidence = freq / 255.0,
                        isEligibleForAutoCommit = key == autoCommitKey, sourceProvider = this,
                    ),
                )
            }
        }
    }

    override suspend fun suggest(
        subtype: Subtype,
        content: EditorContent,
        maxCandidateCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): List<SuggestionCandidate> {
        if (isPrivateSession && coroutineContext[PrivateTyping] == null) {
            return inSession(true) { suggest(subtype, content, maxCandidateCount, allowPossiblyOffensive, true) }
        }
        // Word completion: prefix-match the word being composed against the dictionary, most frequent
        // first (issue #127 follow-up).
        val word = content.composingText
        // English is read with straight apostrophes throughout, as its list and its tables are written. Whoever typed a
        // curly one gets it back in whatever is offered.
        if ('’' in content.text && dictLangFor(subtype) == "en") {
            val straight = content.copy(text = content.text.replace('’', '\''))
            val offered = suggest(subtype, straight, maxCandidateCount, allowPossiblyOffensive, isPrivateSession)
            return if ('’' in word) offered.map(::withCurlyApostrophe) else offered
        }
        // Nothing being composed: offer likely continuations of the previous word instead (issue #245).
        if (word.isEmpty()) return nextWordPredictions(subtype, content, maxCandidateCount, isPrivateSession)
        // What [warmOnceTyped] waits for.
        typedIn.value = normalizeLang(subtype.primaryLocale.language)
        inSmallLettersIfShouted(word, subtype, content)?.let { quiet ->
            return suggest(subtype, quiet, maxCandidateCount, allowPossiblyOffensive, isPrivateSession)
                .map { inCapitals(it, word) }.distinctBy { it.text.toString() }
        }

        val wantCapitalized = word.first().isUpperCase()
        // The pronoun takes its capital in the strip as at Space, but not in `@i`.
        val isPronoun = word == "i" && !isTag(content.textBeforeSelection.removeSuffix(word))
        fun cased(dictWord: String): String = withFirstCapital(dictWord, wantCapitalized)
            .let { if (isPronoun && it == word) withPronoun(it, subtype.primaryLocale.language) else it }

        // Dedup by lowercase key, preserving order: German umlaut/ß restoration first (so it leads the
        // strip), then the user's personal dictionary, then the main dictionary ranked by frequency.
        val out = LinkedHashMap<String, SuggestionCandidate>()
        val index = lowerIndexFor(subtype)
        // v3 (phase 4a): a token written that way on purpose is changed by no rule at Space (rule 1), and in English a
        // capitalised word in mid-sentence, most likely a name, only by a change of case or by a word that is no
        // name's spelling (rules 2, 5 and 6, see [mayReplaceName]).
        val before = content.textBeforeSelection.removeSuffix(word)
        // Nor any word in a code span, in English: to whoever writes "run `cta", that is a name in code. Nor one in a
        // text of another language.
        val isNoEnglish = index.lang == "en" && (inCodeSpan(before) || isInAnotherLanguage(word, before, index))
        val protection = WordProtection(word, before, index, isNoEnglish)
        val untouchable = protection.untouchable
        if (untouchable && index.lang == "en") {
            Contractions.offerForBreak(word)?.let { contraction ->
                val typed = WordSuggestionCandidate(text = word, confidence = 1.0, sourceProvider = this)
                if (isNoEnglish || !standsAlone(before) || goesOnBehind(content.textAfterSelection)) {
                    return listOf(typed).take(maxCandidateCount)
                }
                val capital = wantCapitalized ||
                    (prefs.correction.autoCapitalization.get() && contraction.startsWith("i'"))
                val offer = WordSuggestionCandidate(
                    text = withFirstCapital(contraction, capital), confidence = 1.0, sourceProvider = this,
                )
                return listOf(typed, offer).take(maxCandidateCount)
            }
        }
        val nameInSentence = protection.nameInSentence
        // The user's own words take part in English's decision, and the last filter below has to know the same ones,
        // even when another is learned meanwhile.
        val ownWords = if (index.lang == "en") ownWordsFor(subtype, index) else OwnWords.NONE
        // Whether Space may swap a fix in *silently* — and nothing more. Every fix below is offered in the
        // strip either way; this only ever decides `isEligibleForAutoCommit` (issue #381). It used to gate
        // the fixes themselves, so switching autocorrect off — which the setting describes as "fix typos
        // when you type a space" — also emptied the strip on every typo: `helwo` showed nothing at all,
        // one letter away from `hello`. The people who turn it off are the ones who fix by tapping.
        val autoCorrectOn = prefs.suggestion.autoCorrect.get()
        // What the English corrector puts in the word's place, once it has.
        var decided: String? = null
        var splitOrDistantGuess: SuggestionCandidate? = null
        // Two words with a slip among them, where Space would write those.
        var joinedWithSlips: SuggestionCandidate? = null
        // The swear word the typed one is perhaps a slip of, and the word likelier than it, if any ([OffensiveTypos]).
        var swearWord: SuggestionCandidate? = null
        var likelierThanIt: String? = null
        // Where no word is learned, none is remembered for it either.
        val mayBeLearned = !isPrivateSession && prefs.wordLearningIsOn

        // The bundled frequency list contained common misspellings (including "teh" and "dont") before v3.
        // Resolve a small set of clear English errors before the known-word gate, while respecting
        // deliberately saved words and other active languages. Keep the original tappable and undoable.
        // v3: and the bundled table of common misspellings, whose misspellings the word list never holds.
        val englishFix = englishFixFor(word, subtype, index)
        // v3 (phase 4a, rule 2): like every other rule, the table leaves a name in mid-sentence alone, unless its fix
        // is no name's spelling: `Wendsday` is still `Wednesday`. And a word of another language among others of it
        // (`adres`, `deine`).
        val useEnglishFix = englishFix != null && !untouchable &&
            (!nameInSentence || mayReplaceName(word, englishFix, index)) &&
            mayUseListedFix(word, before, subtype, index)
        var tapFix = if (!autoCorrectOn && useEnglishFix) englishFix else null
        if (autoCorrectOn && useEnglishFix) {
            val typed = WordSuggestionCandidate(text = word, confidence = 1.0, sourceProvider = this)
            // "hsi" usually means "his" but can also start "Hsi-men".
            val fix = WordSuggestionCandidate(
                text = englishFix, confidence = 1.0, isEligibleForAutoCommit = true, sourceProvider = this,
                onlyAtWordEnd = NameContext.startsName(index.fold(word)),
            )
            // v3: a misspelling no word of the list begins with is answered at once, as before — the fix has
            // to be ready when a quick Space arrives, not after the whole pass below.
            val folded = index.fold(word)
            // A saved choice may have disabled this fix or supplied a different one.
            if ((prefixIndexFor(subtype)?.rangeOf(folded) ?: -1L) < 0L && !ownWords.anyLongerThan(folded) &&
                (!mayBeLearned || stripChoices.preferred(folded) == null)
            ) {
                if (protection.breaksCompound(englishFix, ownWords)) {
                    return listOf(typed, notTaken(fix)).take(maxCandidateCount)
                }
                if (mayBeLearned) slipOddsSeen.note(folded, RecentSlipOdds.CERTAIN)
                return listOf(typed, fix).take(maxCandidateCount)
            }
            // One that begins a word (`witho`, on the way to `without`) leads the strip rather than being all of
            // it, so the completions stay. The fix keeps the auto-commit slot and nothing below takes it: the
            // corrector stands aside on `slotClaimed`, the noun capitalisation and the English apostrophe
            // restoration on an eligible candidate already in [out], and nothing else below is ever eligible
            // for an English word.
            out[word.lowercase()] = typed
            out[englishFix.lowercase()] = fix
        }

        if (isGermanSubtype(subtype) || DictFold.hasNonTrivialFold(index.lang)) {
            offerSpellingVariants(subtype, content, index, word, autoCorrectOn, out, ::cased)
        }
        offerApostrophes(subtype, content, index, word, before, autoCorrectOn, out, ::cased)

        // Noun capitalisation (issue #242 follow-up). German capitalises every noun, but typing one
        // lowercase produced no correction at all: the case-folded index reports "haus" as a known word, so
        // the whole correction path below is skipped and "Haus" only ever appeared as an ordinary prefix
        // completion, which is never auto-committed. Roughly 31 % of typed German words are affected.
        //
        // The dictionary itself says which words these are: tools/glide-dict/generate.py stores a word
        // capitalised exactly when the case oracle rejects its lowercase spelling, i.e. for genuine nouns.
        // Words that are valid lowercase ("essen", "laufen", "recht", "sie") are stored lowercase and are
        // therefore left alone here, which is what keeps this from mangling ordinary text.
        //
        // Deliberately hangs off the existing "Auto-capitalization" preference rather than adding its own:
        // anyone who types in all-lowercase on purpose has already turned that off, since it would otherwise
        // capitalise every sentence start too.
        //
        // English names, abbreviations and brands go the same way, capitals inside the word included
        // ([takesCapitalsOf]). A Backspace takes such a capital back for the session only. Whoever always writes the
        // word another way (`nasa`, or `Nasa`) says so by storing it that way in the personal dictionary. In English,
        // the strip alone offers them where they do not belong ([mayTakeCapitals]), and for a word typed with a big
        // first letter that is as good a spelling: `Dupont`, `Isis`. A name takes them before an ending as well
        // (`dan's`), which the list has for one name in seven only. And a name only the user has, from the contacts or
        // added by hand, takes its capital as those of the list do ([isOwnName]).
        if (prefs.correction.autoCapitalization.get() && word.length >= 2) {
            val lower = index.fold(word)
            // The last word of a name of two is an ordinary word by itself: "Google maps", "south Africa".
            val lastOfName = if (index.lang == "en") {
                NamesOfTwoWords.lastWord(
                    wordsBefore(before, index, NamesOfTwoWords.WORDS_BEFORE, stopAtLineBreak = true), lower,
                )
            } else null
            val ending = if (index.lang == "en" && lastOfName == null && lower !in index.canonical) {
                nameEndingOf(lower, index)
            } else ""
            val stem = lower.removeSuffix(ending)
            val listed = lastOfName ?: index.canonical[stem]
            val own = if (index.lang == "en" && lastOfName == null && (listed == null || hasCapital(listed))) {
                userVocabularyFor(subtype)?.spellingOf(word.dropLast(ending.length))
                    ?.takeIf { listed != null || isOwnName(it, subtype, index) }
            } else null
            val canonical = (own ?: listed)?.plus(ending)
            if (canonical != null && takesCapitalsOf(word, canonical) &&
                !isLowercaseWordInAnotherLanguage(stem, subtype)
            ) {
                val asGood = wantCapitalized && own == null &&
                    englishLeftAsTyped.withBigLetter(stem.removeSuffix("'s"), nameInSentence)
                val belong = index.lang != "en" || !asGood && mayTakeCapitals(canonical, before) &&
                    !inCodeSpan(before) && (own != null || !NamesOfTwoWords.isWordAfter(before, stem))
                // Keep the typed spelling tappable and left-most so the capitalisation can be bypassed
                // (issue #150). It shares its case-folded key with the capitalised form, so it goes in under
                // a key that no dictionary word can produce.
                out[TYPED_WORD_KEY + lower] = WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                )
                out[lower] = WordSuggestionCandidate(
                    text = canonical,
                    confidence = (index.freq[stem] ?: 0) / 255.0,
                    // Not when a restoration above already claimed the slot. This rule carries no
                    // frequency threshold of its own — the dictionary's capitalisation *is* the evidence,
                    // which is the right weight for a German noun and the wrong one for a name that
                    // happens to spell an elision: fr.json holds `Jaime`, so `jaime` was capitalised into
                    // somebody's name rather than restored to `j'aime`, which the corpus attests 450 times
                    // and the name not at all. First claim wins, and the apostrophe block's is the one
                    // backed by a measurement.
                    //
                    // A claim on this very slot for this very spelling is not another claim, though: in a
                    // folding language the restoration above reaches a capitalised word first (`afrikaans`
                    // folds onto Afrikaans) and proposes exactly what this block would. Counting that
                    // proposal against itself replaced it with one that could never be taken, so `france`
                    // and Afrikaans `engels` stayed lowercase while German `haus` became Haus.
                    isEligibleForAutoCommit = autoCorrectOn && belong && out.none { (key, candidate) ->
                        candidate.isEligibleForAutoCommit && !(key == lower && candidate.text.toString() == canonical)
                    },
                    sourceProvider = this,
                    // An apostrophe typed next may be that of a contraction with a slip in it: `doj't` is no "DOJ't".
                    // And a word that only the name gives its capital may go on as another.
                    onlyAtWordEnd = lastOfName != null && lastOfName != index.canonical[lower] ||
                        index.lang == "en" && isNearContractionStem(lower, index),
                )
            }
        }

        // v3 (phase 3): the months that are words as well ([isNameAfter]). The word list stores `may` and `march` small,
        // because that is how they are mostly written, so the rule above never sees them; the word before decides.
        // Taken through the slot of Space rather than the standalone capital, because only this path sees the words
        // before — the backspace undo is the same either way — and never over a claim already made.
        if (index.lang == "en" && prefs.correction.autoCapitalization.get() && word.length >= 2 &&
            word.none { it.isUpperCase() } && out.values.none { it.isEligibleForAutoCommit }
        ) {
            val lower = index.fold(word)
            val previous = previousWordsOf(content, index, 1, stopAtLineBreak = true).lastOrNull()
            if (isNameAfter(previous, lower) && !isLowercaseWordInAnotherLanguage(lower, subtype)) {
                val capital = lower.replaceFirstChar { it.uppercaseChar() }
                // The typed spelling stays tappable and left-most (issue #150), under the key the noun rule uses.
                out[TYPED_WORD_KEY + lower] = WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                )
                out[lower] = WordSuggestionCandidate(
                    text = capital,
                    confidence = (index.freq[lower] ?: 0) / 255.0,
                    isEligibleForAutoCommit = autoCorrectOn && mayTakeCapitals(capital, before) && !inCodeSpan(before),
                    sourceProvider = this,
                    // v3 (phase 4a, rule 7): the word before speaks for this word only once the word has ended.
                    onlyAtWordEnd = true,
                )
            }
        }

        // Whether the composed word is valid in any of the user's keyboard languages (multilingual, #190);
        // computed up front because it also decides whether to reserve strip slots for spelling fixes.
        val isKnown = isKnownWord(word, subtype) && !isListedTypo(word, subtype, index)
        // Whether this word is a candidate for a spelling fix at all. One value rather than the same
        // conditions written twice, because the block that corrects and the slots reserved *for* correcting
        // have to agree — the digit rule (issue #309) was easy to add to one of them and forget in the other.
        //
        // English judges a word from two letters on: `jn` and `ot` are slips of the commonest words there are. Two
        // letters are most often the beginning of a word, though, and what it may become is what the strip is for: only
        // the word Space would take joins it ([isBrief]).
        val isBrief = word.length < 3
        val mayCorrect = !isKnown && word.length >= (if (index.lang == "en") 2 else 3) && isDictionaryJudgeable(word)
        // Reserve a few slots for edit-distance corrections so a typo's fix isn't crowded out by prefix
        // completions of that typo (issue #212). Only when we'd actually correct.
        val completionCap = if (mayCorrect && !isBrief) {
            (maxCandidateCount - CORRECTION_RESERVE).coerceAtLeast(1)
        } else {
            maxCandidateCount
        }

        // The learned vocabulary, read once: the strip needs it below, and the ordering of the personal
        // words needs it right here.
        val learnedSnapshot = learnedSnapshotFor(subtype)

        // The user's own words that extend what is being typed. They used to go into the strip right here,
        // ahead of everything the dictionary had to offer, so a single typed letter put a contact's surname
        // in front of the word everybody writes (issue #264). They are merged into the ranked walk below
        // instead, at USER_DICTIONARY_RANK_FREQ — which means they surface exactly when the prefix has
        // narrowed the common words away, and never before.
        //
        // They all share that one rank, so the order *among* them used to be whatever the database
        // returned — which is how a name typed every day could sit behind one typed twice (issue #318,
        // round 3). Sorting by the sighting count fixes that without moving the band: nothing changes
        // relative to the dictionary, only the user's own words are put in the order they earned. A word
        // typed into the dictionary by hand has no count and stays at the front, because teaching a word
        // deliberately still outranks anything we merely noticed.
        val userVocabulary = userVocabularyFor(subtype)
        val foldedWord = index.fold(word)
        val personal = userVocabulary?.words.orEmpty()
            .filter { (folded, _) -> folded.startsWith(foldedWord) }
            .map { (_, stored) -> stored }
            .distinctBy { it.lowercase() }
            .sortedByDescending { text ->
                val score = learnedSnapshot?.scoreOfKey(index.fold(text)) ?: 0.0
                if (score > 0.0) score else Double.MAX_VALUE
            }

        // What the user stored behind this exact word as a *shortcut* — an e-mail address behind "mail",
        // say. Deliberately exempt from the prefix filter above and offered first, because an expansion
        // is the opposite of a completion: it looks nothing like what was typed, and typing the shortcut
        // in full is as deliberate as a user gets. Never auto-committed — "mail" is also an ordinary word,
        // and space must not swap it for an address in the middle of a sentence.
        val shortcutExpansions = userVocabulary?.shortcuts?.get(word.lowercase()).orEmpty()
        for (expansion in shortcutExpansions) {
            if (out.size >= maxCandidateCount) break
            out.putIfAbsent(
                expansion.lowercase(),
                WordSuggestionCandidate(
                    text = expansion,
                    confidence = USER_DICTIONARY_RANK_FREQ / 255.0,
                    isEligibleForAutoCommit = false,
                    sourceProvider = this,
                    isLearned = true,
                ),
            )
        }
        var personalTaken = 0

        // The words this keyboard picked up on its own (issue #318). Only from the second sighting — one
        // is remembered and nothing more — and always marked, so the strip can say where they came from.
        // A promoted word arrives through [personal] above instead, but is still marked here: it is no
        // less the user's word for having graduated into the dictionary.
        val learned = learnedSnapshot
            ?.entriesStartingWith(
                prefix = index.fold(word),
                minScore = WordLearningGate.scoreFloorFor(WordLearningGate.SIGHTINGS_FOR_SUGGESTIONS),
                limit = LEARNED_MAX,
            )
            .orEmpty()
        var learnedTaken = 0
        fun isLearnedWord(text: String): Boolean =
            learnedSnapshot != null && learnedSnapshot.scoreOfKey(index.fold(text)) > 0.0

        /** Puts the personal words in as soon as the dictionary walk has dropped to [freq] or below. */
        fun addPersonalDownTo(freq: Int) {
            while (personalTaken < personal.size && USER_DICTIONARY_RANK_FREQ >= freq && out.size < completionCap) {
                val text = personal[personalTaken++]
                out.putIfAbsent(
                    text.lowercase(),
                    WordSuggestionCandidate(
                        text = text,
                        confidence = USER_DICTIONARY_RANK_FREQ / 255.0,
                        sourceProvider = this,
                        isLearned = isLearnedWord(text),
                    ),
                )
            }
        }

        /**
         * The same for the words picked up automatically — but each at its own rank rather than at one
         * shared band, so how often a word has been typed decides where it lands (issue #318, round 3).
         * The list arrives sorted by score, so the ranks only fall and the first one that is too low ends
         * the run.
         */
        fun addLearnedDownTo(freq: Int) {
            while (learnedTaken < learned.size && out.size < completionCap) {
                val (stored, score) = learned[learnedTaken]
                val rank = learnedRankFor(score)
                if (rank < freq) break
                learnedTaken++
                val text = cased(stored)
                out.putIfAbsent(
                    text.lowercase(),
                    WordSuggestionCandidate(
                        text = text,
                        confidence = rank / 255.0,
                        sourceProvider = this,
                        isLearned = true,
                    ),
                )
            }
        }

        // A finished address, offered as typed (discussion #445). The typed word only ever reached the strip
        // beside a correction (issues #150, #241), and an address is never corrected (see
        // [isDictionaryJudgeable]) — so it never appeared at all, and there was nothing to long-press to
        // put it in the personal dictionary. Left-most, never auto-committed: it is what is already there.
        // Not when the user's own copy of it is coming anyway, from the dictionary or the learned words.
        if (WordRun.isAddressLike(word) && !isKnown && learned.none { (stored, _) -> stored.equals(word, ignoreCase = true) }) {
            out.putIfAbsent(
                word.lowercase(),
                WordSuggestionCandidate(
                    text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                ),
            )
        }

        // Look up the letters already typed *within* each history. A common history can have
        // thousands of endings. The most common few often share no letters with what was typed.
        // Only promote dictionary matches. Below, a nonempty strip also tells the corrector that
        // the dictionary can complete this word. A prediction alone must never change that decision.
        val longerContext = phraseOffers(content, index)
        val contextWords = previousWordsOf(content, index, 2, stopAtLineBreak = true)
        val foldedTyped = foldedWord
        val ownSpellings = if (index.lang == "en") userVocabulary else null
        fun preferredSpelling(text: String) = if (hasCapital(text)) ownSpellings?.spellingOf(text) else null
        val ctxPrevWord = contextWords.lastOrNull()
        if (ctxPrevWord != null && foldedTyped.isNotEmpty()) {
            val ctxBigrams = bigramsFor(subtype)
            val ctxTrigrams = trigramsFor(subtype)
            // Two words of evidence outrank one, but only when the exact triple is common enough to be
            // a fact about the language rather than an accident of the corpus.
            val deepPrefix = if (contextWords.size >= 2 && !ctxTrigrams.isEmpty) contextWords.joinToString(" ") else null
            val deep = if (deepPrefix != null) {
                val max = if (index.lang == "en") CONTEXT_COMPLETION_MAX else 1
                strongCompletions(ctxTrigrams, deepPrefix, foldedTyped, max, index.freq::containsKey)
            } else {
                emptyList()
            }
            val blessed = if (ctxBigrams.isEmpty) {
                emptyList()
            } else {
                ctxBigrams.topContinuations(ctxPrevWord, CONTEXT_COMPLETION_SCAN, foldedTyped)
                    .filter { index.freq.containsKey(it) }
            }
            val phrase = longerContext.firstOrNull { it.startsWith(foldedTyped) }
            val pairs = if (blessed.size > 1 && index.lang == "en" && foldedTyped.length >= 2) {
                wordChances(index).rankCompletions(contextWords, blessed)
            } else {
                blessed
            }
            // Leave room for personal words. When a likely completion is already a whole word,
            // reserve the third place for the usual comparison of completions and fixes (a pan → plan).
            val limit = when {
                personal.isNotEmpty() || learned.isNotEmpty() -> 1
                index.lang == "en" && foldedTyped.length >= 3 &&
                    (foldedTyped == deep.firstOrNull() || pairs.indexOf(foldedTyped) in 0..1) -> 2
                else -> CONTEXT_COMPLETION_MAX
            }
            for (continuation in orderContextCompletions(deep, pairs, limit, phrase)) {
                if (out.size >= completionCap) break
                if (continuation != foldedTyped && !mayBringUp(continuation, index.lang)) continue
                // In the spelling the corpus used after these words, not the language's commonest one.
                val written = (if (continuation in deep) deepPrefix else null)
                    ?.let { ctxTrigrams.spellingOf("$it $continuation")?.first }
                    ?: ctxBigrams.spellingOf("$ctxPrevWord $continuation")?.first
                val spelling = index.spell(continuation, written)
                val text = cased(preferredSpelling(spelling) ?: spelling)
                out.putIfAbsent(
                    text.lowercase(),
                    WordSuggestionCandidate(
                        text = text,
                        confidence = (index.freq[continuation] ?: 0) / 255.0,
                        isEligibleForAutoCommit = false,
                        sourceProvider = this,
                    ),
                )
            }
        }

        // A checkpoint for the next keystroke (issue #381): NlpManager cancels this computation as soon as
        // one arrives, but the stages below are plain loops that would otherwise run to the end regardless.
        currentCoroutineContext().ensureActive()

        val data = wordDataFor(subtype)
        // Prefix matching happens on the stored spellings, so an Arabic writer typing ان or a French
        // writer typing ho would miss أنا and hôte. Where the fold changes the lookup spelling, compare
        // the precomputed fold keys instead; everywhere else this is the same comparison it always was.
        val ranked = rankedWordsFor(subtype)
        val rankedKeys = rankedFoldKeysFor(subtype, ranked)
        val foldedPrefix = if (rankedKeys != null) index.fold(word) else ""

        // At a fresh sentence start only reorder ordinary dictionary completions. Leave shortcuts,
        // spelling fixes and personal words where they are.
        val rankOpening = out.isEmpty() && index.lang == "en" && word.length >= 2 && !untouchable &&
            personal.isEmpty() && learned.isEmpty() && contextWords.isEmpty() && startsSentence(before)

        /** Offers the dictionary word at [rank] if it extends the prefix; false once the strip is full. */
        fun offerCompletion(rank: Int, dictWord: String): Boolean {
            if (out.size >= completionCap) return false
            val matches = if (rankedKeys != null) {
                rankedKeys[rank].startsWith(foldedPrefix)
            } else {
                dictWord.startsWith(word, ignoreCase = true)
            }
            if (!matches) return true
            if (!mayBringUp(dictWord, index.lang) && !dictWord.equals(word, ignoreCase = true)) return true
            val freq = data[dictWord] ?: 0
            addPersonalDownTo(freq)
            addLearnedDownTo(freq)
            if (out.size >= completionCap) return false
            // A name the user spells another way than the list goes by their spelling.
            val own = preferredSpelling(dictWord)
            val text = cased(own ?: apartIn(index, dictWord) ?: dictWord)
            out.putIfAbsent(
                text.lowercase(),
                WordSuggestionCandidate(
                    text = text,
                    confidence = freq / 255.0,
                    sourceProvider = this,
                ),
            )
            return true
        }

        // A rare prefix — and every prefix with a slip in it is one — matches almost nothing, so walking the
        // ranked list meant reading all of it on every keystroke (issue #381). Its matches are found by
        // binary search instead, then offered in the same rank order. A common prefix keeps the walk: its
        // matches sit among the first few hundred words, and collecting thousands of them would cost more.
        val rareMatches = prefixOrderFor(subtype, ranked, rankedKeys)
            ?.ranksStartingWith(if (rankedKeys != null) foldedPrefix else word, limit = DENSE_PREFIX_MATCHES)
        if (rareMatches != null) {
            for (rank in rareMatches) if (!offerCompletion(rank, ranked[rank])) break
        } else {
            for ((rank, dictWord) in ranked.withIndex()) if (!offerCompletion(rank, dictWord)) break
        }
        // Nothing (or too little) in the dictionary extends this prefix: the user's own words are all that
        // is left to offer, so they go in rather than being dropped for want of a rank to sit at.
        addPersonalDownTo(0)
        addLearnedDownTo(0)
        if (rankOpening && out.size > 1) {
            val order = wordChances(index).rankCompletions(WordChance.SENTENCE_START, out.keys)
            for (key in order) out[key] = out.remove(key)!!
        }

        // Spelling fixes for an unknown word — now surfaced even when there are prefix completions of the
        // typo (issue #212), so a missing apostrophe/hyphen or other slip is offered (whats → what's)
        // instead of only word extensions. English weighs every word the typed one may stand for against leaving it as
        // it is ([CorrectionDecision]). Elsewhere auto-commit stays conservative: only the top distance-1 fix and
        // only when nothing else already filled the strip, so intentional input and words-in-progress aren't
        // swapped. Distance 2 is a suggestions-only fallback when distance 1 finds nothing (too uncertain to
        // swap in silently). #190: never correct a word valid in any
        // configured language, #309: never one that carries a digit.
        if (mayCorrect) {
            currentCoroutineContext().ensureActive()
            val hadCandidatesBefore = out.isNotEmpty() // German restoration and/or prefix completions
            val english = index.lang == "en"
            // English weighs context as a share of what follows the words before, every other language, until it is
            // measured, by the raw pair count.
            val context = if (english) contextWords else emptyList()
            val ctx: (String) -> Double = if (english) {
                contextScoreFor(subtype, context)
            } else {
                val prevWord = previousWordOf(content, index)
                bigramContextScore(prevWord, if (prevWord != null) bigramsFor(subtype) else NgramIndex.EMPTY)
            }
            // The keys as this key press reads them, once, so that the touch reading, the completions and the decision
            // all measure against the same ones, in English as on a phone held upright.
            val tapKeys = KeyProximityInfo.snapshot()?.let { if (english) it.heldUpright else it }
            // English weighs them with the rest ([OwnWords]).
            val personalFixes = if (english) emptyList() else personalCorrectionsFor(word, subtype, index)
            // A restoration above (umlaut, spelling, apostrophe) that already claimed the slot keeps it:
            // [NlpManager.getAutoCommitCandidate] takes the first eligible candidate, so a second one is
            // never committed — it is only drawn bold, which is a lie about what Space is going to take.
            // The dictionary fixes below already follow this rule against the personal ones.
            val slotClaimed = out.values.any { it.isEligibleForAutoCommit }
            val strength = prefs.correction.autoCorrectStrength.get()
            val decision: AutoCommitGate.Decision?
            // The fixes for the strip, best first. The first is what Space takes, if it takes one at all.
            val corrections: List<String>
            val allowLead: Boolean
            var keepName = false
            // Whether it leads by too little for a word alone on its line, which Enter then does not take. Outside
            // English nothing says how far it leads, so none leads far enough there: a German keyboard would change one
            // right name in twenty.
            val leadIsThin: Boolean
            // Those of the fixes that are written as the user writes them.
            var ownFixes = emptyMap<String, OwnWords.Entry>()
            // The swear word the typed one is a clear slip of, the only one that may stand among them.
            var clearTypoOf: String? = null
            if (english) {
                // A contact named like a word of the list is written as the list writes it, with the typed capital, but
                // for a name the list has, too: that is spelled as they spell it (`Mckenzie`).
                fun asTheyWrite(reading: Reading) = reading.asUserWrites
                    ?: reading.own?.takeIf {
                        it.spelled != index.canonical[reading.text] && isListedName(reading.text, index)
                    }
                fun written(reading: Reading) = asTheyWrite(reading)?.writtenFor(word) ?: asWritten(reading.text, index)
                val rules = Rules(
                    mayBecome = { reading ->
                        val isFree = !untouchable && !nameInSentence
                        !isOfOneLetter(reading.text) && (isFree || reading.split == null &&
                            (protection.mayReplace(written(reading), reading.own != null) ||
                                !untouchable && !addsApostrophe(word, reading.text)) ||
                            !untouchable && isPronounAndWord(word, reading.text))
                    },
                    isNamesSpelling = { protection.mayReplace(written(it), it.own != null) },
                    isContractionInS = { it.text.endsWith("'s") && isContraction(it.text) },
                )
                val outcome = decisionOn(
                    subtype, index, word, before, context, ctx, tapKeys, ownWords, nameInSentence, rules,
                )
                val nameInContext = autoCorrectOn && !slotClaimed && outcome != null &&
                    looksLikeFirstName(outcome, before, index)
                val extraLead = if (!slotClaimed && outcome?.decision != null && isShouting(before, index)) {
                    SHOUTED_LEAD
                } else 0.0
                outcome?.let {
                    onOutcome?.invoke(it)
                    if (mayBeLearned) slipOddsSeen.note(foldedTyped, it.slipOdds)
                    if (autoCorrectOn && !slotClaimed) {
                        note(WeighedWord(word, before, it, extraLead, nameInContext) { text ->
                            it.readings.firstOrNull { reading -> reading.text == text }
                                ?.let { reading -> asTheyWrite(reading)?.writtenFor(word) ?: cased(written(reading)) }
                        })
                    }
                }
                decision = outcome?.decision
                clearTypoOf = outcome?.clearTypoOf?.let(::written)
                // Capitals do not stand in its way, but a tag, a code span and a text of another language do.
                if (outcome?.offered != null && !isNoEnglish && !isProtectedToken(word.lowercase(), before)) {
                    swearWord = outcome.offered.let {
                        WordSuggestionCandidate(cased(written(it)), confidence = it.freq / 255.0, sourceProvider = this)
                    }
                    likelierThanIt = outcome.behind?.let { cased(written(it)) }
                }
                lastDecision = decision
                val strongLead = !slotClaimed && decision?.isTakenAt(strength, extraLead) == true
                keepName = nameInContext && strongLead
                allowLead = autoCorrectOn && strongLead && !keepName
                if (!autoCorrectOn && strongLead && tapFix == null && !untouchable && !nameInSentence) {
                    tapFix = outcome.readings.firstOrNull { it.text == decision.lead }?.let { cased(written(it)) }
                }
                leadIsThin = isAloneOnItsLine(before) &&
                    decision?.isTakenAt(strength, lead = CorrectionOdds.LONE_WORD_LEAD) != true
                // Below the bar, too, the likeliest word leads the strip, one tap away. What the typed letters only
                // begin is there already, among the completions.
                val (lead, others) = outcome?.readings.orEmpty().partition {
                    autoCorrectOn && strongLead && it.text == decision.lead
                }
                val offered = if (isBrief) lead else lead + others.filter { cased(written(it)).lowercase() !in out }
                corrections = offered.take(CORRECTION_MAX).map(::written)
                ownFixes = offered
                    .mapNotNull { reading -> asTheyWrite(reading)?.let { written(reading) to it } }.toMap()
            } else {
                decision = null
                // Preferred: decode from the actual tap positions (issue #242). Null whenever no usable tap
                // evidence exists — hardware keyboard, glide, pasted or dictated text, or a cursor jump that
                // desynced the trace.
                val touchCorrections = touchCorrectionsFor(word, subtype, index, CORRECTION_MAX, ctx, tapKeys)
                // And the reading of the string, always (issue #381). It used to run only when the beam found
                // nothing, so a beam that found *anything* hid it: every tap of `helwo` sits on a neighbour of
                // `growl`, and `hello` — one letter away — never reached the strip. It gets one slot of its own
                // but never the first, so what Space may take is decided exactly as before. Distance 2 still runs
                // only where the beam had nothing, because beside a beam it costs much and finds nothing.
                val stillWanted = currentCoroutineContext()
                val stringReading = CorrectionReaders.byString(
                    folded = index.fold(word),
                    freq = index.freq,
                    alphabet = index.alphabet,
                    prefixIndex = prefixIndexFor(subtype),
                    sqDistance = KeyProximityInfo::normSqDistance,
                    contextScore = ctx,
                    allowDistance2 = touchCorrections == null,
                    checkCancelled = { stillWanted.ensureActive() },
                )
                val merged = CorrectionReaders.merge(
                    touch = touchCorrections?.words.orEmpty().map { index.canonical[it] ?: it },
                    text = stringReading.words.map { index.canonical[it] ?: it },
                    maxCount = CORRECTION_MAX,
                )
                // What may be swapped in *silently* (the strip always shows everything either way).
                val topTouchCost = touchCorrections?.topCost
                val touchSupported = topTouchCost?.let { AutoCommitGate.allows(it, word.length, strength) } == true
                // v2: when the taps do not support the touch reading, a clear one-edit spelling fix (swapped,
                // missing, extra or doubled letter, a near key or a vowel) may lead instead and be taken on Space.
                // Never over one of the user's own words, a name in mid-sentence, or a mixed-case token.
                val clearFix = if (!touchSupported && !stringReading.distance1Empty && personalFixes.isEmpty() &&
                    mayLeadWithSpelling(word, content)
                ) {
                    clearSpellingFix(index.fold(word), stringReading.words, index.freq)
                        ?.let { index.canonical[it] ?: it }
                } else null
                corrections = if (clearFix != null) {
                    listOf(clearFix) + merged.filterNot { it.equals(clearFix, ignoreCase = true) }
                } else merged
                allowLead = autoCorrectOn && !slotClaimed && when {
                    clearFix != null -> true
                    // Decoded from the taps: act only when the fingers really were near that key. This replaces
                    // the `hadCandidatesBefore` gate, which suppressed 2.7 % of otherwise correct fixes merely
                    // because the typo prefixed some dictionary word — while a bare "a correction exists" rule
                    // would rewrite 30 % of correctly typed names.
                    topTouchCost != null -> touchSupported
                    // A dropped or doubled letter: the beam cannot see it and the taps say nothing either way,
                    // so keep the conservative classic rule.
                    touchCorrections != null -> !hadCandidatesBefore
                    else -> !hadCandidatesBefore && !stringReading.distance1Empty
                }
                leadIsThin = isAloneOnItsLine(before)
            }
            // And the longer words a half-typed word with a slip in it was probably on its way to (issue
            // #381): `dixt` is a prefix of nothing, so the walk above has nothing for `dictionary`, and every
            // fix is a whole word. Worked in behind the first fix, never eligible — an offer about a word the
            // user has not finished — and added after `hadCandidatesBefore` was read, so they cannot make
            // the corrector more timid either.
            currentCoroutineContext().ensureActive()
            val offers = CorrectionReaders.withCompletions(
                fixes = corrections,
                completions = if (isBrief) {
                    emptyList()
                } else {
                    completionsFor(word, subtype, index, maxCandidateCount, ctx, tapKeys)
                },
                freqOf = { ownFixes[it]?.freq ?: index.freq[index.fold(it)] ?: 0 },
            )
            // Keep the exact typed word tappable, left-most, to bypass the auto-correction (issue #150) —
            // and also when nothing will be auto-committed but the word is clearly finished rather than
            // half-typed (no dictionary word extends it). Otherwise a word like "Dads", which is left alone
            // precisely because it looks deliberate, never appears in the strip at all, so there is nothing
            // to long-press to teach it (issue #241).
            val showBoth = allowLead || keepName
            if (corrections.isNotEmpty() && (showBoth || !hadCandidatesBefore)) {
                out.putIfAbsent(
                    word.lowercase(),
                    WordSuggestionCandidate(
                        text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
                    ),
                )
            }
            // The user's own words go first among the corrections. They are not in the dictionary index,
            // so they carry no frequency of their own — they are ranked at the same band they occupy as
            // completions, which is what puts them ahead of a rare dictionary word one edit away.
            personalFixes.forEachIndexed { i, correction ->
                val text = cased(correction)
                out.putIfAbsent(
                    text.lowercase(),
                    WordSuggestionCandidate(
                        text = text,
                        confidence = USER_DICTIONARY_RANK_FREQ / 255.0,
                        isEligibleForAutoCommit = allowLead && i == 0,
                        sourceProvider = this,
                        isLearned = true,
                    ),
                )
            }
            val lead = corrections.firstOrNull()
            offers.forEach { correction ->
                val own = ownFixes[correction]
                // Never brought up, not even one tap away, unless it is one of the user's own words or the typed one is
                // a clear slip of it. As the lead it still blocks the others: Space then leaves the word as typed,
                // instead of writing a reading the taps speak against.
                if (own == null && correction != clearTypoOf && !mayBringUp(correction, index.lang)) return@forEach
                // v3 (phase 4a): the English pronoun keeps its capital wherever it stands (`u'll` → `I'll`), as the
                // apostrophe restoration and the standalone capital write it, and as the table does, only while
                // auto-capitalisation is on.
                val text = when {
                    own != null -> correction
                    index.lang != "en" || correction.lowercase() !in englishPronounForms -> cased(correction)
                    prefs.correction.autoCapitalization.get() -> "I" + correction.substring(1)
                    // The list spells them with their capital.
                    else -> cased(correction.lowercase())
                }
                // v3 (phase 7): two words typed as one count as the rarer of them.
                val freq = own?.freq ?: correction.split(' ').minOf { index.freq[index.fold(it)] ?: 0 }
                // Only when nothing of the user's own already took the auto-commit slot: two bold
                // candidates would be a lie about which one space is going to take. English's decision has asked
                // for a frequency of its own.
                val eligible = allowLead && correction == lead &&
                    personalFixes.isEmpty() && (english || freq >= AUTOCORRECT_MIN_FREQ)
                val candidate = WordSuggestionCandidate(
                    text = text,
                    confidence = freq / 255.0,
                    isEligibleForAutoCommit = eligible,
                    sourceProvider = this,
                    // v3 (phase 4a, rule 7): a word the letters only begin, or one far from them, waits for the word's
                    // end, as do two words typed as one.
                    onlyAtWordEnd = eligible && decision?.path?.waitsForTheEnd == true,
                    notAtLineBreak = eligible && leadIsThin,
                    isLearned = own != null,
                )
                // v3 (phase 3): an English lead the typed letters begin (`worr`, `worry`) is already in the strip as
                // a completion, and becomes the word Space takes.
                if (english && eligible) {
                    if (decision?.isJoinedWithSlips == true) joinedWithSlips = candidate
                    if (own == null) when (decision?.path) {
                        AutoCommitGate.Path.TWO_EDITS, AutoCommitGate.Path.SPLIT -> splitOrDistantGuess = candidate
                        else -> Unit
                    }
                    out[text.lowercase()] = candidate
                    decided = text
                } else {
                    out.putIfAbsent(text.lowercase(), candidate)
                }
            }
            // v3 (phase 3): and where Space will replace the typed word, that word goes in front and what replaces it
            // next to it. The walk above has often filled the strip with completions already, and both what will happen
            // and the way to refuse it have to be in sight (issue #150).
            // Give the competing spelling the same spot even when Space keeps the first name.
            if (english && showBoth) {
                val second = if (keepName) {
                    lead?.lowercase()
                } else {
                    out.entries.firstOrNull { it.value.isEligibleForAutoCommit }?.key
                }
                val front = listOfNotNull(word.lowercase(), second)
                    .mapNotNull { key -> out.remove(key)?.let { key to it } }
                val rest = LinkedHashMap(out)
                out.clear()
                out.putAll(front)
                out.putAll(rest)
            }
        }

        // A name with a dot inside it, `my.company` or `internal.domain` (discussion #445). The break
        // iterator already keeps it in one piece — a dot between letters joins a word in UAX#29 — but no
        // dictionary word starts with it and none is one edit away, so the strip stayed empty and there was
        // nothing to long-press. Offered as typed, and only when the strip would otherwise be empty: every
        // word that has anything better keeps exactly the strip it had, and a sentence that lost its space
        // after a full stop (`end.next`) merely gets a harmless offer of itself.
        if (out.isEmpty() && WordRun.isDottedName(word)) {
            out[word.lowercase()] = WordSuggestionCandidate(
                text = word, confidence = 1.0, isEligibleForAutoCommit = false, sourceProvider = this,
            )
        }

        // v3 (apostrophe pairs): a plain word of a pair (`were`, `its`) has its contraction lead the strip where the words
        // before favour it ([apostropheLeadsStrip]), and stand behind the word typed where they do not — the restoration
        // above offers `it's` first after any word, for being the commoner spelling. Not marked for Space here: from
        // the words before alone, changing the word would cost too many meant as typed, so the change waits for the
        // next word ([revisionBefore]), but for the three the block below settles ([apostropheAtSpace]). Only where
        // Space keeps the typed word.
        if (index.lang == "en" && !untouchable && out.values.none { it.isEligibleForAutoCommit }) {
            apostropheLeadsStrip(subtype, index, word, before)?.let { leads ->
                val canonical = ApostrophePairs.PAIRS.getValue(index.fold(word)).let { index.canonical[it] ?: it }
                // As the restoration above shows it: `I'll` with its capital.
                val display = if (canonical.startsWith("i'")) "I" + canonical.substring(1) else cased(canonical)
                val key = display.lowercase()
                val keys = out.keys.toList()
                val at = keys.indexOf(key)
                val typedAt = keys.indexOf(word.lowercase())
                if (leads) {
                    val first = out.remove(key) ?: WordSuggestionCandidate(
                        text = display,
                        confidence = (index.freq[index.fold(canonical)] ?: 0) / 255.0,
                        isEligibleForAutoCommit = false,
                        sourceProvider = this,
                    )
                    val rest = LinkedHashMap(out)
                    out.clear()
                    out[key] = first
                    out.putAll(rest)
                } else if (at >= 0 && typedAt > at) {
                    val behind = out.getValue(key)
                    val ordered = LinkedHashMap<String, SuggestionCandidate>()
                    for (k in keys) {
                        if (k == key) continue
                        ordered[k] = out.getValue(k)
                        if (k == keys[typedAt]) ordered[key] = behind
                    }
                    out.clear()
                    out.putAll(ordered)
                }
            }
        }

        // A word of the list that was most likely a slip of another one, `thr` for `the`, is known, so nothing above
        // looked at it. Space takes the other one here ([slipAtSpace]). The word ends only with the space, and half of
        // a longer word (`tou` of `touch`) reads like a slip as often as not, so the strip does not mark it before the
        // typing pauses, and keeps its first place as it is ([withSlipAtSpace]).
        //
        // And a word the list lacks that was a contraction (`dknt`, `cabt`). The corrector knows its letters alone
        // (`cabt` as `cant`), or counts the apostrophe as a second slip, so its choice yields to the contraction where
        // that leads every other reading. Not so a word of the user's own, a misspelling the table knows, or another
        // contraction (`itd` is `it'd`). Nor does the capital of a name stand in the way of the word a slip in small
        // letters was (`jr` for "it").
        //
        // Where Space keeps the word, what else it may have been is one tap away ([otherWordsFor]).
        var strip: List<SuggestionCandidate> = out.values.toList()
        val taken = strip.firstOrNull { it.isEligibleForAutoCommit }
        val mayYield = when {
            taken == null -> true
            foldedWord in index.freq -> taken.text.toString().equals(word, ignoreCase = true)
            else -> englishFix == null && !taken.isLearned && '\'' !in taken.text
        }
        if (index.lang == "en" && !untouchable && taken != null &&
            taken.text.toString().equals(Contractions.of(foldedWord), ignoreCase = true)
        ) {
            wordRatherThan(subtype, index, word, before)?.let { meant ->
                val fix = WordSuggestionCandidate(
                    text = spelledLike(word, index.canonical[meant] ?: meant),
                    confidence = (index.freq[meant] ?: 0) / 255.0,
                    isEligibleForAutoCommit = autoCorrectOn,
                    sourceProvider = this,
                    onlyAtWordEnd = true,
                    mayStillGrow = true,
                )
                strip = withSlipAtSpace(strip.map(::notTaken), word, fix)
            }
        }
        if (index.lang == "en" && !untouchable && mayYield) {
            val slip = slipAtSpace(subtype, index, word, before, content.textAfterSelection)
            if (slip != null) {
                val goesOn = strip.map { it.text.toString() }.any {
                    it.length > word.length && it.startsWith(word, ignoreCase = true) && it != slip.text
                }
                val fix = WordSuggestionCandidate(
                    text = slip.text,
                    confidence = (index.freq[index.fold(slip.text)] ?: 0) / 255.0,
                    isEligibleForAutoCommit = autoCorrectOn && slip.isEnough,
                    sourceProvider = this,
                    onlyAtWordEnd = true,
                    notAtFullStop = ListedSlips.staysAtFullStop(index.fold(word)),
                    notAtLineBreak = slip.nats < ListedSlips.ALONE_ON_ITS_LINE && isAloneOnItsLine(before),
                    mayStillGrow = foldedWord in index.freq || goesOn,
                )
                strip = when {
                    slip.isEnough -> withSlipAtSpace(strip.map(::notTaken), word, fix)
                    foldedWord in index.freq -> strip
                    taken == null && slip.nats > leadOver(strip.getOrNull(2), subtype, index, word, before) ->
                        withOffers(strip, word, listOf(fix))
                    else -> strip
                }
            }
            if (taken == null && slip?.isEnough != true) {
                val others = otherWordsFor(subtype, index, word, before, content.textAfterSelection, strip.getOrNull(2))
                strip = withOffers(
                    strip, word,
                    others.map {
                        WordSuggestionCandidate(
                            text = it, confidence = (index.freq[index.fold(it)] ?: 0) / 255.0, sourceProvider = this,
                        )
                    },
                )
            }
        }

        // Prefer an exact phrase over a distant spelling ("I'm onmyway" → "I'm on my way") or a split
        // missing its apostrophe ("itsthe" → "it's the"). Keep personal choices and single slips ahead of it.
        // Three words without a slip are likelier than two with one: "ihelpyou" is no "help you".
        val competing = strip.firstOrNull { it.isEligibleForAutoCommit && it !== joinedWithSlips }
        val maySplit = competing == null || competing === splitOrDistantGuess && mayYield &&
            prefs.correction.autoCorrectStrength.get() != AutoCorrectStrength.CAUTIOUS
        // Keep all the usual protections for a split, including the user's own words and repeated text.
        if (index.lang == "en" && mayCorrect && !untouchable && !nameInSentence && word.length in 4..30 &&
            mayChangeUnasked(before) &&
            foldedTyped !in index.freq && ownWords[foldedTyped] == null && !ownWords.anyLongerThan(foldedTyped) &&
            shortcutExpansions.isEmpty() && maySplit && swearWord == null &&
            !goesOnBehind(content.textAfterSelection) &&
            // Short runs can also be ordinary words in another language. Require some English nearby
            // when there are two words of context and no tap can confirm a missing space.
            (word.length >= 8 || contextWords.size < 2 || contextWords.any {
                (index.freq[it] ?: 0) >= 190 && !isListedName(it, index)
            }) && splitContextFor(subtype, index, word, before, contextWords) != null
        ) {
            val split = MissedSpaces.read(
                foldedTyped, index.freq, bigramsFor(subtype), trigramsFor(subtype),
                KeyProximityInfo.snapshot(), TouchTrace.pointsFor(word),
                before, englishApostrophes.takeIf { tuning.apostrophePairs }, competing != null,
            )
            if (split != null) {
                val fix = WordSuggestionCandidate(
                    text = cased(asWritten(split, index)), confidence = 0.9, sourceProvider = this,
                    isEligibleForAutoCommit = autoCorrectOn && !isKnownSpelling(word, before, index) &&
                        prefs.correction.autoCorrectStrength.get() != AutoCorrectStrength.CAUTIOUS,
                    onlyAtWordEnd = true,
                )
                if (competing == null || fix.isEligibleForAutoCommit) {
                    strip = withSlipAtSpace(strip.map(::notTaken), word, fix)
                }
            }
        }

        val previous = ctxPrevWord?.takeIf { mayBeLearned && before.endsWith(' ') }
        val canCompletePair = previous != null && prefs.suggestion.nextWordPrediction.get()
        if (index.lang == "en" && (word.length >= 2 || canCompletePair) && !untouchable &&
            shortcutExpansions.isEmpty() && swearWord == null && !host.isAddressField() && mayChangeUnasked(before)
        ) {
            val preferred = if (mayBeLearned) stripChoices.preferred(word) else null
            if (before.endsWith('-') && mayCorrect && preferred == null && !nameInSentence &&
                !goesOnBehind(content.textAfterSelection) && !inCodeSpan(before) &&
                strip.none { it.isEligibleForAutoCommit }
            ) {
                protection.compoundEnding(subtype, ownWords, strip, autoCorrectOn)?.let {
                    strip = withSlipAtSpace(strip, word, it)
                }
            }
            val question = Contractions.questionOffer(foldedTyped)
            if (question != null && preferred == null && !goesOnBehind(content.textAfterSelection)) {
                val offer = WordSuggestionCandidate(text = cased(question), confidence = 0.5, sourceProvider = this)
                strip = withOffers(strip, word, listOf(offer))
            }
            if ((preferred != null || word.length >= 10) &&
                !goesOnBehind(content.textAfterSelection) && !inCodeSpan(before)
            ) {
                // An undo still allows a tap, including when no ordinary suggestion matches the saved spelling.
                val chosen = preferred?.let { ownWords[it]?.spelled ?: index.canonical[it] }
                val extra = chosen ?: if (
                    mayCorrect && !nameInSentence && word.length in 10..24 && strip.none { it.isEligibleForAutoCommit } &&
                    foldedTyped !in index.freq && ownWords[foldedTyped] == null && !ownWords.anyLongerThan(foldedTyped) &&
                    !isKnownSpelling(word, before, index) && !host.tookBack("en", foldedTyped)
                ) {
                    longSpellings(subtype, index).suggest(foldedTyped, longerContext)?.let { index.canonical[it] }
                } else null
                if (extra != null && mayBringUp(extra.lowercase(), "en") && !AutoCommitGate.isTaboo(extra.lowercase()) &&
                    strip.none { it.text.toString().equals(extra, true) }
                ) {
                    val offer = WordSuggestionCandidate(
                        text = cased(extra), confidence = 0.5, sourceProvider = this,
                        isEligibleForAutoCommit = false,
                    )
                    strip = if (strip.isEmpty()) withSlipAtSpace(strip, word, offer) else withOffers(strip, word, listOf(offer))
                }
            }
            if (preferred != null && foldedTyped in stripChoices.suggestionOnly.value) {
                strip = strip.map {
                    if (it.isEligibleForAutoCommit && it.text.toString().equals(preferred, true)) notTaken(it) else it
                }
            } else if (preferred != null && autoCorrectOn && mayCorrect && !nameInSentence &&
                prefs.correction.autoCorrectStrength.get() != AutoCorrectStrength.CAUTIOUS &&
                ownWords[foldedTyped] == null && !beginsLongerWord(foldedTyped, subtype, index, ownWords) &&
                !goesOnBehind(content.textAfterSelection) && !host.tookBack("en", word) &&
                !isKnownSpelling(word, before, index) && !standsBefore(word, before) &&
                index.canonical[preferred]?.equals(preferred, ignoreCase = true) == true &&
                stripChoices.automatic(foldedTyped) == preferred &&
                TouchTrace.wasFullyTyped(word)
            ) {
                val fix = WordSuggestionCandidate(
                    text = cased(index.canonical[preferred] ?: preferred), confidence = 0.95, sourceProvider = this,
                    isEligibleForAutoCommit = true, onlyAtWordEnd = true,
                )
                // A competing automatic edit must lose its mark, even if it was listed first.
                strip = withSlipAtSpace(strip.map { if (it.isEligibleForAutoCommit) notTaken(it) else it }, word, fix)
            }
            val next = if (word.length >= 2 && content.textAfterSelection.startsWith(' ')) {
                wordBehind(content.textAfterSelection)?.lowercase()
            } else null
            if (preferred != null || previous != null || next != null) {
                val history = previous?.let { learnedAfter(it, index.lang) }
                // Predictions are tap-only. Add one after Space has made its decision, including
                // when eight common dictionary words already filled the strip.
                val match = if (canCompletePair && !goesOnBehind(content.textAfterSelection)) {
                    history?.completing(foldedTyped)
                } else null
                val offer = if (match != null && mayBringUp(match.key, "en")) {
                    val spelling = ownSpellings?.spellingOf(match.spelling)
                        ?: index.canonical[match.spelling] ?: match.spelling
                    nextWord(match.key, cased(spelling), index, isLearned = true)
                } else null
                val savedFirst = preferred != null && preferred != match?.key
                if (offer != null && !savedFirst) strip = withLearnedCompletion(strip, word, offer)
                if (word.length >= 2) {
                    val pairs = if (next == null) null else bigramsFor(subtype)
                    strip = rankAlternatives(
                        strip, word, preferred,
                        history = { history?.get(it)?.count ?: 0 },
                        following = { pairs?.countOf("$it $next") ?: 0L },
                    )
                }
                // Rank the saved spelling first. Another learned word can still take a free third place.
                if (offer != null && savedFirst) strip = withLearnedCompletion(strip, word, offer, preferred)
            }
            // Keep the original, the first two choices and any saved correction where they are.
            val third = strip.getOrNull(2)
            if (word.length >= 2 && preferred == null && !goesOnBehind(content.textAfterSelection) &&
                third?.isLearned != true && third?.isEligibleForAutoCommit != true &&
                !third?.text?.toString().equals(word, true)
            ) {
                val recent = if (!mayBeLearned) null else RecentSpelling.find(foldedTyped, before) {
                    it in index.freq && mayBringUp(it, "en") && !AutoCommitGate.isTaboo(it)
                }
                val extra = if (recent != null) {
                    recent.takeUnless {
                        third != null && RecentSpelling.keep(
                            foldedTyped, index.fold(third.text.toString()), recent, index.freq, previous, bigramsFor(subtype),
                        )
                    }
                } else if (mayCorrect && !nameInSentence && foldedTyped.length in 4..15 &&
                    ownWords[foldedTyped] == null && !beginsLongerWord(foldedTyped, subtype, index, ownWords) &&
                    !isKnownSpelling(word, before, index) && !host.tookBack("en", word)
                ) {
                    SpellingAlternatives.suggest(
                        foldedTyped, third?.let { index.fold(it.text.toString()) }, index, ctxPrevWord, bigramsFor(subtype),
                    )?.takeIf { mayBringUp(it, "en") && !AutoCommitGate.isTaboo(it) }
                } else null
                // With autocorrect off, offer the fix Space would have made behind the first two
                // completions. Leave recent words, familiar prefixes and strong alternatives in place.
                val addition = extra ?: tapFix?.takeIf { fix ->
                    val key = index.fold(fix)
                    recent == null && mayBringUp(key, "en") && !AutoCommitGate.isTaboo(key) &&
                        (third == null || SpellingAlternatives.canReplaceThird(
                            foldedTyped, index.fold(third.text.toString()), key, index,
                        ))
                }
                if (addition != null && strip.take(3).none { it.text.toString().equals(addition, true) }) {
                    val offer = strip.firstOrNull { it.text.toString().equals(addition, true) }
                        ?: WordSuggestionCandidate(
                            text = cased(index.canonical[addition] ?: addition), confidence = 0.5, sourceProvider = this,
                            isEligibleForAutoCommit = false,
                        )
                    strip = if (strip.isEmpty()) withSlipAtSpace(strip, word, offer) else withOffers(strip, word, listOf(offer))
                }
            }
        }

        swearWord?.let { strip = withLastOffer(strip, word, it, likelierThanIt) }

        return protection.finish(strip, subtype, maxCandidateCount, foldedTyped, ownWords, decided, mayBeLearned)
    }

    /** Apply the same checks while choosing a correction and before marking it for Space. */
    private inner class WordProtection(
        private val word: String,
        private val before: String,
        private val index: LowerIndex,
        private val isNoEnglish: Boolean,
    ) {
        val untouchable = isNoEnglish || isProtectedToken(word, before)
        val nameInSentence = index.lang == "en" && hasCapitalInSentence(word, before)

        /** Keep `right-hander` when only `handler` is familiar on its own. */
        suspend fun breaksCompound(fix: String, ownWords: OwnWords): Boolean {
            if (index.lang != "en" || !before.endsWith('-')) return false
            val written = before.dropLast(1).takeLastWhile { it.isLetterOrDigit() || it == '-' }
            val left = index.fold(written)
            val right = index.fold(word)
            if (NameContext.hyphenated(left, right)) return true
            // An earlier slip may have changed "taek" to "take". Keep "jun" intact so the
            // next revision can restore the name, after it checks that both parts came from keys.
            if (NameContext.endsName(right)) {
                val earlier = weighedBeforeHyphen(before.dropLast(written.length + 1), written, left)
                if (earlier != null && NameContext.hyphenated(index.fold(earlier.word), right)) return true
            }
            if (word.equals(fix, ignoreCase = true)) return false
            val whole = "$left-$right"
            if (whole in index.freq) return true
            return ownWords[whole] != null && !host.pickedAfterUndo("en", whole).equals("$left-$fix", ignoreCase = true)
        }

        /** Use the whole spelling only when one ending fits and the part has no fix of its own. */
        suspend fun compoundEnding(
            subtype: Subtype,
            ownWords: OwnWords,
            strip: List<SuggestionCandidate>,
            autoCorrectOn: Boolean,
        ): WordSuggestionCandidate? {
            if (word.length < 3 || word.any { it !in 'a'..'z' } || word in index.freq ||
                ownWords[word] != null || ownWords.anyLongerThan(word)
            ) return null
            val left = before.takeLastWhile { it.isLetter() || it == '-' }.lowercase()
            if (left.length < 2 || left.startsWith('-') || "--" in left) return null
            val prefix = prefixIndexFor(subtype) ?: return null
            val part = compoundPart(word, index, prefix, left = left) { candidate ->
                strip.any { it.text.toString().equals(candidate, ignoreCase = true) }
            } ?: return null
            if (staysAsTyped(word, before, index) || isRareForm(word, before) ||
                isWordInAnotherLanguage(word, subtype)
            ) return null
            return WordSuggestionCandidate(
                text = part, confidence = 0.9, sourceProvider = this@LatinLanguageProvider,
                isEligibleForAutoCommit = autoCorrectOn && TouchTrace.wasFullyTyped(word) &&
                    prefs.correction.autoCorrectStrength.get() != AutoCorrectStrength.CAUTIOUS,
                onlyAtWordEnd = true,
            )
        }

        fun mayReplace(fix: String, isOwn: Boolean): Boolean = when {
            // Capitals inside a word are there on purpose, and still the word may have a slip in it: `iPhoen`.
            // Or the one capital there is Shift, hit in place of the letter beside it: `thT` of "that".
            untouchable -> index.lang == "en" && !isNoEnglish && !isTag(before) &&
                (OwnWords.hasCapitalsOf(fix, word) || isShiftHitFor(fix, word))
            nameInSentence -> isOwn || isPronounAndWord(word, fix) || mayReplaceName(word, fix, index)
            else -> true
        }

        suspend fun finish(
            suggestions: List<SuggestionCandidate>,
            subtype: Subtype,
            maxCandidateCount: Int,
            foldedTyped: String,
            ownWords: OwnWords,
            decided: String?,
            mayBeLearned: Boolean,
        ): List<SuggestionCandidate> {
            var strip = suggestions
            // A word the user kept from one change was meant, so it becomes no third word either, whatever made that
            // likelier this time. A change of its case is still the same word.
            fun becomesAnother(candidate: SuggestionCandidate) =
                candidate.isEligibleForAutoCommit && !candidate.text.toString().equals(word, ignoreCase = true)
            if (index.lang == "en" && strip.any(::becomesAnother) && host.tookBack(index.lang, word)) {
                strip = strip.map { if (becomesAnother(it)) notTaken(it) else it }
            }

            // Two capitals or more were typed on purpose, so the strip goes on in them. What Space takes is as it was: in
            // capitals only among others ([isShouted]).
            if (index.lang == "en" && word.length > 1 && word.all { it.isUpperCase() }) {
                strip = strip.map { candidate ->
                    val goesOn = !candidate.isEligibleForAutoCommit && candidate.text.startsWith(word, ignoreCase = true)
                    if (goesOn) inCapitals(candidate, word) else candidate
                }.distinctBy { it.text.toString() }
            }

            val candidates = asLastOfName(strip.take(maxCandidateCount), word, before, subtype, index)
            if (candidates.none { it.isEligibleForAutoCommit }) return candidates
            // Over every path above, so that none can forget it: what the strip marks waits for a pause while the letters
            // may still go on to a word that needs no change. English only, whose words are all at hand here.
            val mayGrow = index.lang == "en" && beginsLongerWord(foldedTyped, subtype, index, ownWords)
            // Keep "rom" at the hyphen of "rom-com", but allow "from" in "come-rom-behind".
            val startsCompound = mayGrow && !before.endsWith('-') && candidates.any(::becomesAnother) &&
                prefixIndexFor(subtype)?.anyLongerThan("$foldedTyped-") == true
            // v3 (phase 4a, rules 1 and 5): and so is this. A token written on purpose is taken over by nothing at Space,
            // and a name in mid-sentence by nothing but a change of case, a word that is no name's spelling
            // ([mayReplaceName]), or what the corrector has decided on with the capital in mind ([Reading.isSmallForName]).
            val marked = candidates.map { candidate ->
                if (candidate !is WordSuggestionCandidate || !candidate.isEligibleForAutoCommit) return@map candidate
                val text = candidate.text.toString()
                val stays = !untouchable && (!nameInSentence || text.equals(word, ignoreCase = true) || text == decided) ||
                    mayReplace(text, isOwn = ownWords[index.fold(text)] != null)
                if (!stays || breaksCompound(text, ownWords)) return@map notTaken(candidate)
                val written = if (index.lang == "en") smallIfTypedSmall(text, word) else text
                candidate.copy(
                    text = written, mayStillGrow = candidate.mayStillGrow || mayGrow,
                    onlyAtWordEnd = candidate.onlyAtWordEnd || startsCompound ||
                        index.lang == "en" && written.equals(word, ignoreCase = true) && NameContext.startsName(foldedTyped),
                )
            }
            // Whatever rule would change the word, it is a slip to word learning, too. Not every field lets Space change it
            // (`FieldPolicy`), and what is left standing in a field for names is no word of the user's own for that.
            if (mayBeLearned && index.lang == "en" && marked.any(::becomesAnother)) {
                slipOddsSeen.note(foldedTyped, RecentSlipOdds.CERTAIN)
            }
            return marked
        }
    }

    /**
     * [text], which takes the place of [typed], without the capitals of a name where auto-capitalisation is off and none
     * was typed. `friday` stays small there, so `frisay` does not become "Friday". English only.
     */
    private fun smallIfTypedSmall(text: String, typed: String): String =
        if (prefs.correction.autoCapitalization.get() || hasCapital(typed)) text else text.lowercase()

    /** [candidate] as an offer of the strip that Space does not take. */
    private fun notTaken(candidate: SuggestionCandidate): SuggestionCandidate =
        if (!candidate.isEligibleForAutoCommit) {
            candidate
        } else {
            (candidate as? WordSuggestionCandidate)?.copy(isEligibleForAutoCommit = false) ?: candidate
        }

    private fun withCurlyApostrophe(candidate: SuggestionCandidate): SuggestionCandidate =
        if (candidate is WordSuggestionCandidate) {
            candidate.copy(text = candidate.text.toString().replace('\'', '’'))
        } else {
            candidate
        }

    /**
     * Whether [folded] may be the beginning of a longer word, of the list or of the user's [own], that its next letters
     * go on to. A word's own form with an apostrophe is no such word.
     */
    private suspend fun beginsLongerWord(folded: String, subtype: Subtype, index: LowerIndex, own: OwnWords): Boolean =
        own.anyLongerThan(folded) || prefixIndexFor(subtype)?.anyLongerThan(folded) == true

    /** Whether [word], after [before], has a capital that is its own and not a sentence's. */
    private fun hasCapitalInSentence(word: String, before: CharSequence): Boolean =
        word.first().isUpperCase() && !startsSentence(before, orMaybe = true)

    /**
     * Whether [fix] may take the place of [word], a capitalised word in mid-sentence and so most likely a name
     * (keyboards project, phase 4a, rules 2 and 5): when no name is spelt like it. That is a contraction (`Didnt` →
     * `Didn't`, `Whats` → `What's`, `Im` → `I'm`), or a word the list or the table writes with its own capital
     * that adds no apostrophe (`Wendsday` → `Wednesday`, `Lomdon` → `London`). Never a word written in lower
     * case or a possessive (`Whistlers` → `Whistles`, `Fergusons` → `Ferguson's`).
     */
    private fun mayReplaceName(word: String, fix: String, index: LowerIndex): Boolean {
        if (isContraction(fix.lowercase().replace('’', '\''))) return true
        if (addsApostrophe(word, fix)) return false
        val fromTable = englishCorrections.fixes[word.lowercase()]?.takeIf { it.equals(fix, ignoreCase = true) }
        return fromTable != null && hasCapital(fromTable) || isListedName(index.fold(fix), index)
    }

    /** Whether [fix] is [word] with a space behind the pronoun it begins with, whose capital it has: `Iget`. */
    private fun isPronounAndWord(word: String, fix: String): Boolean =
        word.startsWith('I') && fix.startsWith("i ", ignoreCase = true)

    /** Whether the list writes [folded] with a capital. */
    private fun isListedName(folded: String, index: LowerIndex): Boolean =
        index.canonical[folded]?.let(::hasCapital) == true

    private fun addsApostrophe(word: String, fix: String): Boolean {
        fun apostrophes(s: String) = s.count { it == '\'' || it == '’' }
        return apostrophes(fix) > apostrophes(word)
    }

    /** Whether [form], folded, is a contraction (`don't`, `I'm`, `what's`) and not a possessive or a name. */
    private fun isContraction(form: String): Boolean =
        form in englishPronounForms || CONTRACTION_ENDINGS.any { form.endsWith(it) } ||
            form.endsWith("'s") && form.dropLast(2) in CONTRACTION_S_STEMS

    /**
     * Whether [form] is [typed] made a possessive: `apple's` of `apples`, `monday's` of `mondays`, both folded
     * (keyboards project, phase 4a, rule 4). Not when the `'s` is a contraction (`what's`, `he's`), nor when the word
     * takes no plural `s` that [typed] could be ([UNCOUNTED_STEMS]).
     */
    private fun isPossessiveOf(typed: String, form: String): Boolean {
        if (!typed.endsWith("s") || !form.endsWith("'s")) return false
        val stem = form.dropLast(2)
        return stem + "s" == typed && stem !in CONTRACTION_S_STEMS && stem !in UNCOUNTED_STEMS
    }

    /**
     * Whether [form] is what belongs to a letter, or several of it: `b's`. Nobody who writes `bs` or `xs` means that,
     * though the list has it from texts about letters.
     */
    private fun isOfOneLetter(form: String): Boolean = form.length == 3 && form.endsWith("'s")

    /** Whether [form], folded, is a name like `o'brien`, and not `o'clock`'s kind or `o'er`. */
    private fun isNameInO(form: String): Boolean = form.startsWith("o'") && form.length > 5

    /**
     * Whether the English list leaves [word] out but shows it to be a plural: it holds the possessive of the same noun
     * (`iphone's`, `gpu's`, `tesla's`), and the noun takes a plain `s`. The strip still offers what the corrector
     * reads (`iphone's`, `iphone`), and Space leaves the word as typed. A noun whose plural is spelled another way
     * (`companys` beside `companies`, `womans` beside `women`) was not meant so. Nor is anything of three letters: the
     * abbreviations people write in the plural are known without it (`pcs`, `ids`), and `eas` is "was".
     */
    private fun isUnlistedPlural(word: String, index: LowerIndex): Boolean {
        val folded = index.fold(word)
        val noun = folded.dropLast(1)
        if (index.lang != "en" || noun.length < 3 || !isPossessiveOf(folded, "$noun's")) return false
        val pluralElsewhere = noun in IRREGULAR_NOUNS ||
            noun.endsWith("y") && index.freq.containsKey(noun.dropLast(1) + "ies") ||
            noun.endsWith("man") && index.freq.containsKey(noun.dropLast(2) + "en") ||
            PLURAL_IN_ES.any { noun.endsWith(it) } && index.freq.containsKey(noun + "es")
        return index.freq.containsKey("$noun's") && !pluralElsewhere
    }

    /**
     * Whether [word] is the possessive of a word the English list holds (`neighbour's`), as few of them are listed
     * themselves. A plural takes no `'s`: `weeks's` is a slip.
     */
    private fun isUnlistedPossessive(word: String, index: LowerIndex): Boolean {
        val folded = index.fold(word)
        val noun = folded.removeSuffix("'s")
        if (noun == folded || !index.freq.containsKey(noun)) return false
        val singular = noun.removeSuffix("s")
        val isPlural = singular != noun && !singular.endsWith('s') && index.canonical[noun] == noun &&
            index.freq.containsKey("$singular's")
        return !isPlural
    }

    /**
     * Whether [word] is another form of one of the user's [own] (`the Kowalczyks`, `configmap`) or of a word that is
     * written with capitals inside (`AirPod`).
     */
    private fun isFormOfOwn(word: String, index: LowerIndex, own: OwnWords): Boolean {
        val folded = index.fold(word)
        return own.holdFormOf(word, folded) ||
            OwnWords.isMixedCase(word) && OwnWords.formsOf(folded).any { index.freq.containsKey(it) }
    }

    /**
     * Whether [word] is everyday words of the list set together with capitals inside (`getValue`). A single letter is a
     * key pressed twice (`GitHHub`).
     */
    private fun isMadeOfWords(word: String, index: LowerIndex): Boolean = OwnWords.isMixedCase(word) &&
        OwnWords.partsOf(word).let { parts ->
            parts.size > 1 &&
                parts.all { it.length > 1 && (index.freq[index.fold(it)] ?: 0) >= CorrectionOdds.EVERYDAY }
        }

    /**
     * Whether [word], after [before], is one the English list lacks but is meant as typed: nothing takes its place at
     * Space and the spell checker does not underline it. The strip still offers what the corrector reads, two words
     * for one among it (`good luck`). That is
     *  - the plural of a noun the list holds ([isUnlistedPlural]);
     *  - a spelling of chat ([ChatSpellings]);
     *  - slang, a name, a foreign word or jargon people write more often than anybody hits it by mistake
     *    ([LeftAsTyped]);
     *  - a word Hunspell accepts ([isRareForm]), unless thumbs hit it by mistake more often than people mean it: the
     *    spell checker underlines `wold`, and `whens`, which Hunspell accepts as the plural of a noun;
     *  - one of those that are mostly a slip in plain English, where the text before is none ([isAmongOddWords]), as
     *    `habe` after "ich" and `jus` after "u" and "tryna", or where a capital in mid-sentence makes it a name
     *    (`Neve`), or may have made it one if the text were not all in capitals (`MR ROYER`);
     *  - a contraction of a word the list holds without it, or of a chat spelling (`why're`, `u'll`);
     *  - any word where the text is in another language ([isInAnotherLanguage]).
     *
     * A possessive is asked for as its noun (`zoya's`), and that of a name the list holds without it stays too
     * (`Kiran's`, no slip of "Iran's"). Not that of any listed noun, which English's corrector weighs
     * ([isUnlistedPossessive]): `tat's` is no tattoo.
     */
    private fun staysAsTyped(word: String, before: CharSequence, index: LowerIndex): Boolean =
        isFormMeant(word, before, index) || isKnownSpelling(word, before, index) ||
            index.lang == "en" && word.removeSuffix("'s").removeSuffix("’s").let {
                isRareForm(it, before) && !englishLeftAsTyped.amongOddWords(index.fold(it)) &&
                    Contractions.of(index.fold(it)) == null
            } || isInAnotherLanguage(word, before, index)

    /**
     * Whether [word] and the text [before] it are in another language than this keyboard's English ([OtherLanguages]).
     * There nothing is a slip because English lacks it, and an English word is most likely one of theirs.
     */
    private fun isInAnotherLanguage(word: String, before: CharSequence, index: LowerIndex): Boolean {
        if (index.lang != "en") return false
        val languages = packs.otherLanguages ?: return false
        val lower = index.fold(word)
        return when (languages.match(word, before)) {
            OtherLanguages.Match.NONE -> englishLeftAsTyped.amongOddWords(lower) && !isMisspelling(word) &&
                languages.followsCommonPair(before)
            OtherLanguages.Match.CURRENT -> true
            // Strong English typos may resume after punctuation. Keep known words of the previous language.
            OtherLanguages.Match.PREVIOUS_SENTENCE -> !isMisspelling(word) && Contractions.of(lower) == null &&
                (lower in index.freq || englishLeftAsTyped.always(lower) || englishLeftAsTyped.amongOddWords(lower))
        }
    }

    /** Of [staysAsTyped], a form of a word the list holds: a plural, the possessive of a name, a contraction. */
    private fun isFormMeant(word: String, before: CharSequence, index: LowerIndex): Boolean {
        if (index.lang != "en") return false
        val folded = index.fold(word)
        // The possessive of a plural, that of a name nobody listed, and "I think Theo'll", whose capital says that it
        // is no slip of "they'll".
        if (folded.endsWith("s'") && index.freq.containsKey(folded.dropLast(1))) return true
        if (hasCapitalInSentence(word, before)) {
            val ending = NAME_ENDINGS.firstOrNull { folded.endsWith(it) }
            if (ending == "'s" || ending != null && isListedName(folded.removeSuffix(ending), index)) return true
        }
        return isUnlistedPlural(word, index) || nameEndingOf(folded, index).isNotEmpty() ||
            isUnlistedContraction(folded, index)
    }

    /**
     * Whether [own], a word of the user's dictionary that the list lacks, is a name that is written with its capital
     * also where it is typed small. One picked up from typing may have its capital from a sentence it once began, and
     * three letters are too often something else.
     */
    private suspend fun isOwnName(own: String, subtype: Subtype, index: LowerIndex): Boolean =
        own.length >= OWN_NAME_MIN_LENGTH && hasCapital(own) &&
            (learnedSnapshotFor(subtype)?.scoreOfKey(index.fold(own.removeSuffix("'s"))) ?: 0.0) <= 0.0

    /**
     * What [folded], a word the list lacks, adds to a name it has: the `'s` of `dan's`, the `'ll` of `dan'll`, or
     * nothing. Nor is it a name where one slip makes a contraction of it: in small letters `gere's` is "here's".
     */
    private fun nameEndingOf(folded: String, index: LowerIndex): String {
        val ending = NAME_ENDINGS.firstOrNull { folded.endsWith(it) } ?: return ""
        val isName = isListedName(folded.removeSuffix(ending), index) &&
            EditDistance.edits1(folded, index.alphabet).none { it in index.freq && isContraction(it) }
        return if (isName) ending else ""
    }

    /** Whether [folded] is one slip from what a contraction the list holds has before its apostrophe: `doj`, `sje`. */
    private fun isNearContractionStem(folded: String, index: LowerIndex): Boolean =
        EditDistance.edits1(folded, index.alphabet).any {
            it in CONTRACTED_STEMS || it in CONTRACTION_S_STEMS || Contractions.hasStem(it)
        }

    /** Of [staysAsTyped], a spelling people are known to write: of chat, or of one of the tables' words. */
    private fun isKnownSpelling(word: String, before: CharSequence, index: LowerIndex): Boolean {
        if (index.lang != "en") return false
        val noun = word.removeSuffix("'s").removeSuffix("’s")
        val folded = index.fold(noun)
        return folded in ChatSpellings || ChatSpellings.isMeantAfter(before, folded) ||
            englishLeftAsTyped.always(folded) || englishLeftAsTyped.amongOddWords(folded) &&
            (hasCapitalInSentence(word, before) || isShouting(before, index) || isAmongItsLike(noun, before, index))
    }

    /** Whether the text [before] a word is all in capitals ([isShouting]), which then say nothing about the word. */
    private fun isShouting(before: CharSequence, index: LowerIndex): Boolean =
        isShouting(before) { index.canonical[it] == it }

    /**
     * Whether [word] is mostly a slip in plain English ([LeftAsTyped.amongOddWords]), and the text [before] is none.
     */
    private fun isAmongItsLike(word: String, before: CharSequence, index: LowerIndex): Boolean =
        index.lang == "en" && englishLeftAsTyped.amongOddWords(index.fold(word)) &&
            isAmongOddWords(before) { oddityOf(it, before, index) }

    /** What [word], one of the text [before] another word, says about the English of that text. */
    private fun oddityOf(word: WordBefore, before: CharSequence, index: LowerIndex): Oddity {
        val folded = index.fold(word.text)
        return when {
            folded in ChatSpellings -> Oddity.CHAT
            !englishLeftAsTyped.always(folded) && !englishLeftAsTyped.amongOddWords(folded) -> Oddity.NONE
            // A name, unless the capital is only the sentence's: "Ich habe".
            hasCapitalInSentence(word.text, before.subSequence(0, word.start)) &&
                !isProtectedToken(word.text, "") -> Oddity.NONE
            else -> Oddity.UNLISTED
        }
    }

    /**
     * Whether [folded] is a contraction the list lacks: of a question word or one that points (`why're`, `that've`), of
     * a chat spelling (`u'll`, no slip of "I'll"), or of another word it holds (`mum'll`). Such a word must not be one
     * slip from another that takes the same ending: `your're` and `the'll` are meant for "you're" and "they'll".
     */
    private fun isUnlistedContraction(folded: String, index: LowerIndex): Boolean {
        if (Contractions.isUnlistedForm(folded)) return true
        // "cant" and "shed" are words, but "cant've" and "shed've" have lost a mark.
        if ('\'' in folded && Contractions.apostropheSlip(folded) != null) return false
        val ending = CONTRACTION_ENDINGS.firstOrNull { it.startsWith("'") && folded.endsWith(it) } ?: return false
        val stem = folded.removeSuffix(ending)
        if (stem in CONTRACTED_STEMS || stem in CHAT_PRONOUNS) return true
        if (stem.length < CONTRACTED_FROM || stem !in index.canonical) return false
        return EditDistance.edits1(stem, index.alphabet).none { meant ->
            meant in CONTRACTED_STEMS || index.freq.containsKey(meant + ending)
        }
    }

    // --- Word learning (issue #318) ------------------------------------------------------------------

    /**
     * The best word the beam reads out of [points] for [word], with the excess tap distance it cost, or
     * null when there is no usable evidence.
     *
     * Deliberately *not* [touchCorrectionsFor]: that one exists to produce a ranked correction list and
     * mixes in length-changing edit-distance candidates that carry no positional evidence at all. Here
     * only the spatial reading is wanted, and its cost has to mean "how far were the fingers off", which
     * a synthesised edit-distance entry cannot answer.
     */
    private suspend fun beamReadingOf(
        word: String,
        subtype: Subtype,
        index: LowerIndex,
        points: FloatArray,
    ): Pair<String, Float>? {
        val layout = KeyProximityInfo.snapshot() ?: return null
        val prefixIndex = prefixIndexFor(subtype) ?: return null
        val beam = TouchBeamDecoder.decode(points, word, prefixIndex, layout, CorrectionReaders.BEAM_CANDIDATES)
        var best: TouchBeamDecoder.Candidate? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (candidate in beam) {
            val freq = index.freq[candidate.word] ?: continue
            val score = TouchScoring.score(freq, candidate.cost, 0.0)
            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best?.let { index.canonical[it.word].orEmpty().ifEmpty { it.word } to it.cost }
    }

    override suspend fun learnTypedWord(
        subtype: Subtype,
        word: String,
        origin: WordOrigin,
        tapPoints: FloatArray?,
        isPrivateSession: Boolean,
        weight: Int,
        trustedByUser: Boolean,
    ): LearnOutcome {
        val enabled = prefs.wordLearningIsOn
        // A sentence that ends on an address hands over `jannis@example.com.` — the dot stays inside the
        // run while it is being typed (issue #318) and has nothing to do with the address afterwards.
        val trimmed = WordRun.trimTrailingPunctuation(word.trim())
        // Cheap refusals first — the common case by far is a word the dictionary already knows, and this
        // runs at every word boundary.
        if (!enabled || origin != WordOrigin.TYPED || isPrivateSession) return LearnOutcome.NOTHING
        if (!WordLearningGate.isLearnableForm(trimmed)) return LearnOutcome.NOTHING
        val lang = dictLangFor(subtype) ?: return LearnOutcome.NOTHING
        val index = lowerIndexFor(subtype)
        // The list could not be read, so every word looks like one it lacks. None is learned for that: after three
        // sightings "the" would stand in the personal dictionary for good.
        if (index.freq.isEmpty()) return LearnOutcome.NOTHING
        val folded = index.fold(trimmed)
        // A word the vocabulary already holds is normally none of our business — with one exception: the
        // ones we put into the personal dictionary ourselves. Counting used to stop at promotion (and
        // [isKnownWord] consults the personal dictionary, so it stopped here), which left a name typed
        // every day indistinguishable from one typed three times in March — and the strip with nothing to
        // order the user's own words by (issue #318, round 3). Those sightings are that record, so they
        // keep accruing. The cheap in-memory test comes first: the personal-dictionary query behind
        // [isInUserDictionary] must not run for every ordinary word.
        val ourPromotedWord = if (!isKnownAsWritten(trimmed, subtype)) {
            false
        } else {
            val ours = (learnedSnapshotFor(subtype)?.scoreOfKey(folded) ?: 0.0) > 0.0 &&
                isInUserDictionary(trimmed, subtype)
            if (!ours) return LearnOutcome.NOTHING
            true
        }

        // An address gets no slip reasoning, and saying so out loud beats letting it run: neither witness
        // can see anything there. No dictionary word sits one edit from an eighteen-character string, and
        // the beam has no candidate to offer, so the test would answer "not a slip" for a mis-typed
        // address just as confidently as for a correct one. A gate that always says yes is not a gate —
        // what actually protects the vocabulary here is the ladder: an address typed wrong once sits at
        // one sighting, invisible to the strip, and decays away.
        // A promoted word does not face the gate again either: it passed once, it is in the user's
        // dictionary now, and re-judging it would let a stray beam reading silently drop the very
        // sightings that are supposed to record how much it is used.
        val english = index.lang == "en"
        val slipOdds = if (english) slipOddsSeen.of(folded) else null
        val slip = when {
            trustedByUser || ourPromotedWord || WordRun.isAddressLike(trimmed) -> false
            // Kept from a change before, it was meant: what the user put back once would else count that once and never
            // again.
            english && host.tookBack(index.lang, trimmed) -> false
            // With autocorrect off, or where the word ended before its answer was there, nobody has asked the table of
            // misspellings yet.
            english && (slipOdds == null || !prefs.suggestion.autoCorrect.get()) && isMisspelling(trimmed) -> true
            // Judged with nothing typed on the screen: a spelling the keyboard leaves alone is no slip.
            slipOdds == null && staysAsTyped(trimmed, before = "", index) -> false
            // The corrector has weighed the word a moment ago, with all it knows: the words before, the taps, the
            // look of it.
            slipOdds != null -> slipOdds >= CorrectionOdds.LEARNED_BELOW
            else -> {
                val reading = tapPoints?.let { beamReadingOf(trimmed, subtype, index, it) }
                WordLearningGate.looksLikeASlip(
                    typedWord = trimmed,
                    hadTapEvidence = tapPoints != null,
                    beamCorrection = reading?.first,
                    beamCost = reading?.second,
                    nearestKnownFreq = EditDistance.nearestKnownFrequency(folded, index.alphabet, index.freq),
                )
            }
        }
        val mayLearn = WordLearningGate.shouldLearn(
            enabled = true,
            isPrivateField = false,
            origin = origin,
            word = trimmed,
            isKnownWord = false,
            cheapCorrectionExists = slip,
        )
        if (!mayLearn) return LearnOutcome.NOTHING

        val entry = host.noteLearnedWord(trimmed, folded, lang, weight)
            ?: return LearnOutcome.NOTHING
        val score = WordLearningGate.decayedScore(entry.count, entry.lastUsed, System.currentTimeMillis() / 1000L)
        return LearnOutcome(
            learned = true,
            // As its row has it, which is not always how it was typed this time.
            word = entry.word,
            lang = lang,
            entryId = entry.id,
            readyForPromotion = !entry.promoted &&
                WordLearningGate.stageOf(score) == WordLearningGate.Stage.PROMOTED,
        )
    }

    override suspend fun learnPickedWord(subtype: Subtype, word: String): LearnOutcome {
        if (!prefs.wordLearningIsOn) return LearnOutcome.NOTHING
        val trimmed = WordRun.trimTrailingPunctuation(word.trim())
        if (trimmed.isEmpty()) return LearnOutcome.NOTHING
        val lang = dictLangFor(subtype) ?: return LearnOutcome.NOTHING
        val folded = lowerIndexFor(subtype).fold(trimmed)
        // Only a word this store already holds. A pick carries no tap evidence, so the entry test has
        // nothing to judge — letting one in here would be a door around the gate rather than a sighting
        // of something already through it.
        if ((learnedSnapshotFor(subtype)?.scoreOfKey(folded) ?: 0.0) <= 0.0) return LearnOutcome.NOTHING
        val entry = host.noteLearnedWord(trimmed, folded, lang, weight = 1) ?: return LearnOutcome.NOTHING
        val score = WordLearningGate.decayedScore(entry.count, entry.lastUsed, System.currentTimeMillis() / 1000L)
        return LearnOutcome(
            learned = true,
            // As its row has it, which is not always how it was typed this time.
            word = entry.word,
            lang = lang,
            entryId = entry.id,
            readyForPromotion = !entry.promoted &&
                WordLearningGate.stageOf(score) == WordLearningGate.Stage.PROMOTED,
        )
    }

    override suspend fun forgetLearnedWord(subtype: Subtype, word: String): ForgetOutcome {
        val lang = dictLangFor(subtype) ?: return ForgetOutcome.NOTHING
        return host.forgetLearnedWord(word.trim(), lang)
    }

    override suspend fun learnWordPair(subtype: Subtype, previousWord: String, word: String) {
        if (!prefs.wordLearningIsOn) return
        val lang = dictLangFor(subtype) ?: return
        val index = lowerIndexFor(subtype)
        val prev = index.fold(previousWord.trim())
        val next = word.trim()
        if (prev.isEmpty() || next.isEmpty()) return
        host.noteLearnedPair(prev, next, lang)
    }

    override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) = Unit

    override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) = Unit

    override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean = false

    /** The glide index may have been built before incognito mode was enabled. */
    internal suspend fun publicGlideWords(subtype: Subtype, words: List<String>): List<String> {
        // Require the spelling itself. A personal variant can share a folded key with a public word.
        val public = wordDataFor(subtype)
        val lang = dictLangFor(subtype)
        return words.filter { it in public && mayBringUp(it.lowercase(), lang) }
    }

    /**
     * The vocabulary glide typing builds its index from: the bundled dictionary plus the words the user added
     * themselves (issue #263).
     *
     * Those two used to disagree with [isKnownWord], which does consult the personal dictionary — so a word
     * the user added was safe from autocorrect but could not be swiped, which is a strange thing to have to
     * explain. Read fresh from the database on every call, because this runs once per index build and the
     * personal dictionary is the one part of the vocabulary that changes while the app is running.
     */
    override suspend fun getListOfWords(subtype: Subtype): List<String> = glideVocabulary(subtype, false).words

    internal suspend fun glideVocabulary(subtype: Subtype, privateMode: Boolean): GlideVocabulary {
        val bundled = wordDataFor(subtype)
        val personal = if (privateMode) emptyMap() else userGlideWords(subtype)
        if (!privateMode) glideUserWords = subtype.primaryLocale.localeTag() to personal
        flogDebug { "glide vocabulary (${subtype.primaryLocale.localeTag()}): ${bundled.size} + ${personal.size} personal" }
        val lang = dictLangFor(subtype)
        // One that ships hands out its words as they are asked for, instead of a second list of 70,000 strings.
        val shipped = lang?.let { packedWordsFor(it) }
        val words = when {
            shipped == null -> bundled.keys.filter { mayBringUp(it, lang) }
            lang == "en" -> shipped.ranked.without(OffensiveWords.NEVER_OFFERED.map(shipped.index::placeOf))
            else -> shipped.ranked
        }
        val merged = if (personal.isEmpty()) words else buildList(words.size + personal.size) {
            addAll(words)
            for (word in personal.keys) if (!bundled.containsKey(word) || !mayBringUp(word, lang)) add(word)
        }
        return GlideVocabulary(merged) { word -> (bundled[word] ?: personal[word] ?: 0) / 255.0 }
    }

    override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
        val bundled = wordDataFor(subtype)[word]
        if (bundled != null) return bundled / 255.0
        val (locale, personal) = glideUserWords ?: return 0.0
        if (locale != subtype.primaryLocale.localeTag()) return 0.0
        return (personal[word] ?: 0) / 255.0
    }

    /**
     * The user's own words for [subtype], each at [USER_DICTIONARY_RANK_FREQ].
     *
     * Blank entries are dropped: the glide pruner indexes a word by its first and last character and would
     * throw on an empty one, and the system dictionary is not ours to trust for that.
     */
    private fun userGlideWords(subtype: Subtype): Map<String, Int> = runCatching {
        val dm = host.userDictionary() ?: return@runCatching emptyMap()
        dm.load()
        buildMap {
            for (entry in dm.allFor(subtype.primaryLocale)) {
                val word = entry.word.trim()
                if (word.isNotEmpty()) put(word, USER_DICTIONARY_RANK_FREQ)
            }
        }
    }.getOrDefault(emptyMap())

    override suspend fun destroy() {
        // Here we have the chance to de-allocate memory and finish our work. However this might never be called if
        // the app process is killed (which will most likely always be the case).
    }
}
