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

package dev.patrickgold.florisboard

import android.icu.text.BreakIterator
import android.service.textservice.SpellCheckerService
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.editor.PackageCommand
import dev.patrickgold.florisboard.ime.nlp.SpellingLanguageMode
import dev.patrickgold.florisboard.ime.nlp.SpellingResult
import dev.patrickgold.florisboard.ime.nlp.SpellingSentence
import dev.patrickgold.florisboard.ime.nlp.precedingSpellingWords
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.florisboard.lib.devtools.LogTopic
import dev.patrickgold.florisboard.lib.devtools.flogInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.florisboard.lib.kotlin.map

class FlorisSpellCheckerService : SpellCheckerService() {
    private val prefs by FlorisPreferenceStore
    private val dictionaryManager get() = DictionaryManager.default()
    private val nlpManager by nlpManager()
    private val subtypeManager by subtypeManager()

    override fun onCreate() {
        flogInfo(LogTopic.SPELL_EVENTS)

        super.onCreate()
        dictionaryManager.loadUserDictionariesIfNecessary()
    }

    override fun createSession(): Session {
        flogInfo(LogTopic.SPELL_EVENTS)

        return FlorisSpellCheckerSession()
    }

    override fun onDestroy() {
        flogInfo(LogTopic.SPELL_EVENTS)

        super.onDestroy()
    }

    private inner class FlorisSpellCheckerSession : Session() {
        private var cachedSpellingSubtype: Subtype? = null

        override fun onCreate() {
            flogInfo(LogTopic.SPELL_EVENTS) { "Session requested locale: $locale" }

            setupSpellingIfNecessary()
        }

        private fun setupSpellingIfNecessary() {
            val evaluatedSubtype = when (prefs.spelling.languageMode.get()) {
                SpellingLanguageMode.USE_KEYBOARD_SUBTYPES -> {
                    subtypeManager.activeSubtype
                }
                else -> {
                    Subtype.DEFAULT.copy(primaryLocale = FlorisLocale.default())
                }
            }

            if (evaluatedSubtype != cachedSpellingSubtype) {
                cachedSpellingSubtype = evaluatedSubtype
                nlpManager.preloadForSpelling(evaluatedSubtype)
            }
            flogInfo(LogTopic.SPELL_EVENTS) {
                "Session actual locale: ${cachedSpellingSubtype?.primaryLocale?.languageTag()}"
            }
        }

        private fun spellMultiple(
            spellingSubtype: Subtype,
            textInfos: Array<out TextInfo>,
            suggestionsLimit: Int,
            sequentialWords: Boolean,
        ): Array<SpellingResult> = runBlocking {
            // A switch to or from private mode invalidates the whole batch, including queued words.
            val session = nlpManager.privacyChanges.value
            val words = List(textInfos.size) { textInfos[it].text.orEmpty() }
            val retInfos = Array(textInfos.size) { n ->
                async {
                    if (sequentialWords && PackageCommand.takesName(words, n)) {
                        SpellingResult.validWord()
                    } else {
                        val before = precedingSpellingWords(words, n, sequentialWords)
                        nlpManager.spell(spellingSubtype, words[n], before, emptyList(), suggestionsLimit, session)
                    }
                }
            }
            Array(textInfos.size) { n ->
                retInfos[n].await().apply {
                    suggestionsInfo.setCookieAndSequence(textInfos[n].cookie, textInfos[n].sequence)
                }
            }
        }

        override fun onGetSuggestions(textInfo: TextInfo?, suggestionsLimit: Int): SuggestionsInfo {
            flogInfo(LogTopic.SPELL_EVENTS) { "limit=$suggestionsLimit" }

            textInfo?.text ?: return SpellingResult.unspecified().suggestionsInfo
            setupSpellingIfNecessary()
            val spellingSubtype = cachedSpellingSubtype ?: return SpellingResult.unspecified().suggestionsInfo

            return runBlocking {
                nlpManager
                    .spell(spellingSubtype, textInfo.text, emptyList(), emptyList(), suggestionsLimit)
                    .suggestionsInfo.apply { setCookieAndSequence(textInfo.cookie, textInfo.sequence) }
            }
        }

        override fun onGetSuggestionsMultiple(
            textInfos: Array<out TextInfo>?,
            suggestionsLimit: Int,
            sequentialWords: Boolean,
        ): Array<SuggestionsInfo> {
            flogInfo(LogTopic.SPELL_EVENTS)

            textInfos ?: return emptyArray()
            setupSpellingIfNecessary()
            val spellingSubtype = cachedSpellingSubtype ?: return emptyArray()

            return spellMultiple(spellingSubtype, textInfos, suggestionsLimit, sequentialWords)
                .map { it.suggestionsInfo }
        }

        override fun onGetSentenceSuggestionsMultiple(
            textInfos: Array<out TextInfo>?,
            suggestionsLimit: Int,
        ): Array<SentenceSuggestionsInfo> {
            flogInfo(LogTopic.SPELL_EVENTS)

            if (textInfos.isNullOrEmpty()) return emptyArray()
            setupSpellingIfNecessary()
            val subtype = cachedSpellingSubtype ?: return emptyArray()
            if (subtype.primaryLocale.language != "en") {
                return super.onGetSentenceSuggestionsMultiple(textInfos, suggestionsLimit)
            }

            // Android's default passes only the words to onGetSuggestionsMultiple. A period,
            // the @ before a handle and the slashes in a URL have already disappeared by then.
            val session = nlpManager.privacyChanges.value
            val iterator = BreakIterator.getWordInstance(subtype.primaryLocale.base)
            return runBlocking {
                Array(textInfos.size) { i ->
                    val info = textInfos[i]
                    val text = info.text.orEmpty()
                    val sentence = SpellingSentence(text) { token ->
                        nlpManager.spell(subtype, token, emptyList(), emptyList(), 0, session).isValidWord
                    }
                    val results = ArrayList<SuggestionsInfo>()
                    val offsets = ArrayList<Int>()
                    val lengths = ArrayList<Int>()
                    iterator.setText(text)
                    var start = iterator.first()
                    var end = iterator.next()
                    while (end != BreakIterator.DONE) {
                        if (iterator.ruleStatus != BreakIterator.WORD_NONE) {
                            val before = sentence.before(start, end)
                            val answer = if (before == null) {
                                SpellingResult.validWord()
                            } else {
                                nlpManager.spell(
                                    subtype, text.substring(start, end), before, emptyList(), suggestionsLimit, session,
                                )
                            }
                            results.add(answer.suggestionsInfo.apply { setCookieAndSequence(info.cookie, info.sequence) })
                            offsets.add(start)
                            lengths.add(end - start)
                        }
                        start = end
                        end = iterator.next()
                    }
                    SentenceSuggestionsInfo(results.toTypedArray(), offsets.toIntArray(), lengths.toIntArray())
                }
            }
        }

        override fun onCancel() {
            flogInfo(LogTopic.SPELL_EVENTS)

            super.onCancel()
            if (prefs.devtools.showSpellingOverlay.get()) {
                nlpManager.clearDebugOverlay()
            }
        }

        override fun onClose() {
            flogInfo(LogTopic.SPELL_EVENTS)

            super.onClose()
            if (prefs.devtools.showSpellingOverlay.get()) {
                nlpManager.clearDebugOverlay()
            }
        }
    }
}
