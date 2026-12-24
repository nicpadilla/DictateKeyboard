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

import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.lib.devtools.flogError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * What the keyboard needs read: for which language, and for which of the features that are switched on. A new one is
 * made whenever one of them changes ([SuggestionStart.wanted]).
 */
internal data class Wanted(
    val subtype: Subtype,
    /** Words are suggested and corrected. */
    val typing: Boolean,
    /** Words are swiped. */
    val gliding: Boolean,
    /** Emoji are offered for words. */
    val emoji: Boolean,
    /** Other languages are typed beside this one. Which ones the provider asks for itself; a switch has to reach it. */
    val multilingual: Boolean,
)

/**
 * The language providers, and when what they need is read.
 *
 * The providers themselves are a plain map that never changes: every key press asks for one on the main thread, so
 * finding it must take no lock and wait for nothing. Reading a language takes from a tenth of a second to many seconds,
 * and all of it happens here, in the background, one job for the language now active. A switch of language cancels that
 * job and starts the next one at once beside the part still being read, which cannot be stopped half-way and is kept.
 */
internal class ProviderPreloader(
    private val providers: Map<String, NlpProvider>,
    private val emoji: NlpProvider,
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /**
     * [NlpProvider.create] of each provider, run once by whoever asks first and awaited by everybody. A job of its own,
     * so that a language switch which cancels the one asking does not leave a provider half set up for good.
     */
    private val creations = providers.mapValues { (id, provider) ->
        scope.async(dispatcher, CoroutineStart.LAZY) { attempt("set up $id") { provider.create() } }
    }

    private var keyboardJob: Job? = null

    fun provider(id: String): NlpProvider? = providers[id]

    /** Waits until the provider [id] has been created, and creates it if nobody has. */
    suspend fun created(id: String) {
        creations[id]?.await()
    }

    /**
     * The provider [id] for telling which part of the text is being composed, which a key press asks for on the main
     * thread. One that types through its candidates tells it by key codes it knows only once it is created: before, the
     * first letters would go into the text as they are. So for such a one alone this waits, and for its creation alone.
     */
    suspend fun providerForComposing(id: String): NlpProvider? = provider(id)?.also { provider ->
        if (provider is SuggestionProvider && provider.forcesSuggestionOn) created(id)
    }

    /**
     * Reads what is [wanted], in the order it is missed: what corrects the first word, then the emoji names, then what
     * nobody waits for; and beside these what only somebody who types is going to need. What is switched off is not
     * read, and what an earlier job has read costs nothing. Null, before it is known which language is typed, reads
     * nothing. Called from one thread at a time.
     */
    fun forKeyboard(wanted: Wanted?) {
        keyboardJob?.cancel()
        if (wanted == null) return
        val subtype = wanted.subtype
        keyboardJob = scope.launch(dispatcher) {
            val words = provider(subtype.nlpProviders.suggestion) as? SuggestionProvider
            val wantsWords = wanted.typing || wanted.gliding
            preload(setOf(subtype.nlpProviders.suggestion, subtype.nlpProviders.spelling), subtype)
            if (wantsWords) attempt("read the tables") { words?.warm(subtype, forTyping = wanted.typing) }
            if (wanted.typing) launch { attempt("read what typing needs") { words?.warmOnceTyped(subtype) } }
            if (wanted.emoji) attempt("read the emoji names") { emoji.preload(subtype) }
            attempt("tidy up") { words?.tidy(subtype) }
            if (wantsWords) for (waitMs in TRY_AGAIN_AFTER_MS) {
                delay(waitMs)
                if (words?.isIncomplete != true) break
                attempt("read the tables again") { words.warm(subtype, forTyping = wanted.typing) }
            }
        }
    }

    /** Prepares spell checking in [subtype], beside whatever the keyboard has read. No table is read for it ahead. */
    fun forSpelling(subtype: Subtype) {
        scope.launch(dispatcher) { preload(setOf(subtype.nlpProviders.spelling), subtype) }
    }

    private suspend fun preload(ids: Set<String>, subtype: Subtype) {
        for (id in ids) {
            val provider = provider(id) ?: continue
            created(id)
            attempt("preload $id") { provider.preload(subtype) }
        }
    }

    /**
     * Runs [block], one step of getting ready. What fails in it, memory running short at start-up say, is logged and
     * the steps after it still run: a word typed later finds what is missing by itself, or does without it.
     */
    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        currentCoroutineContext().ensureActive()
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            flogError { "Could not $what: $e" }
        }
    }

    companion object {
        /**
         * When to look whether something could not be read, and to try it again: memory is short for a moment when a
         * keyboard starts, and without another try nothing would be corrected until its process ends. Not for ever: a
         * file may be broken for good.
         */
        val TRY_AGAIN_AFTER_MS = listOf(10_000L, 60_000L, 600_000L)
    }
}
