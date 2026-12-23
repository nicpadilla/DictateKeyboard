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
import dev.patrickgold.florisboard.ime.core.SubtypeNlpProviderMap
import dev.patrickgold.florisboard.lib.FlorisLocale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * When the languages are read ([ProviderPreloader]), with providers that take their time, on the test scheduler's
 * clock: what a key press asks for has to be there however much is still being read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProviderPreloaderTest {

    /** A provider whose steps each take as long as they are told, and are written into [log] as they end. */
    private class SlowProvider(
        override val providerId: String,
        private val log: MutableList<String>,
        private val createMs: Long = 0,
        private val preloadMs: Long = 0,
        private val warmMs: Long = 0,
        override val forcesSuggestionOn: Boolean = false,
        private val failingIn: String? = null,
        private val incompleteFor: Int = 0,
        private val typedAfterMs: Long = 0,
    ) : SuggestionProvider by FallbackNlpProvider, SpellingProvider by FallbackNlpProvider {
        private suspend fun step(name: String, ms: Long) {
            delay(ms)
            if (failingIn == name) throw OutOfMemoryError(name)
            log.add("$providerId $name")
        }

        override suspend fun create() = step("create", createMs)
        override suspend fun preload(subtype: Subtype) = step("preload ${subtype.primaryLocale.language}", preloadMs)
        private var warmed = 0

        /** The first [incompleteFor] times something cannot be read. */
        override val isIncomplete get() = warmed in 1..incompleteFor

        override suspend fun warm(subtype: Subtype, forTyping: Boolean) {
            warmed++
            step("warm ${subtype.primaryLocale.language}" + if (forTyping) "" else ", its words only", warmMs)
        }

        override suspend fun warmOnceTyped(subtype: Subtype) {
            if (typedAfterMs > 0) step("the rest of ${subtype.primaryLocale.language}", typedAfterMs)
        }

        override suspend fun tidy(subtype: Subtype) = step("tidy ${subtype.primaryLocale.language}", 0)
        override suspend fun destroy() = Unit
    }

    private val log = ArrayList<String>()
    private val emoji = SlowProvider("emoji", log)

    private fun subtype(language: String, provider: String = "latin") = Subtype.DEFAULT.copy(
        id = language.hashCode().toLong(),
        primaryLocale = FlorisLocale.from(language),
        nlpProviders = SubtypeNlpProviderMap(spelling = provider, suggestion = provider),
    )

    private fun wanted(language: String, provider: String = "latin") = Wanted(
        subtype(language, provider), typing = true, gliding = false, emoji = true, multilingual = false,
    )

    /** As the app has one. The test's background scope will not do: `advanceUntilIdle` leaves its work undone. */
    private fun TestScope.processScope() = CoroutineScope(StandardTestDispatcher(testScheduler))

    private fun TestScope.preloader(vararg providers: SlowProvider) = ProviderPreloader(
        providers.associateBy { it.providerId }, emoji, processScope(), StandardTestDispatcher(testScheduler),
    )

    @Test
    fun `a provider is there at once while a language is being read`() = runTest {
        val latin = SlowProvider("latin", log, createMs = 500, warmMs = 5_000)
        val preloader = preloader(latin)
        preloader.forKeyboard(wanted("en"))
        advanceTimeBy(100)
        assertSame(latin, preloader.provider("latin"))
        assertSame(latin, preloader.providerForComposing("latin"))
        assertEquals(100, currentTime, "and nothing was waited for")
        assertNull(preloader.provider("unknown"))
        assertEquals(emptyList(), log)
    }

    @Test
    fun `where the candidates are what is typed, composing waits for the provider's creation alone`() = runTest {
        val preloader = preloader(SlowProvider("han", log, createMs = 300, warmMs = 5_000, forcesSuggestionOn = true))
        preloader.forKeyboard(wanted("zh", "han"))
        preloader.providerForComposing("han")
        assertEquals(300, currentTime)
        assertEquals(listOf("han create"), log)
    }

    @Test
    fun `composing creates the provider itself where nobody has asked for it yet`() = runTest {
        preloader(SlowProvider("han", log, createMs = 300, forcesSuggestionOn = true)).providerForComposing("han")
        assertEquals(listOf("han create"), log)
    }

    @Test
    fun `a provider is created once, also when the language is switched while it is`() = runTest {
        val preloader = preloader(SlowProvider("latin", log, createMs = 300))
        preloader.forKeyboard(wanted("en"))
        advanceTimeBy(100)
        preloader.forKeyboard(wanted("de"))
        val spelling = launch { preloader.created("latin") }
        advanceUntilIdle()
        assertEquals(true, spelling.isCompleted)
        assertEquals(
            listOf("latin create", "latin preload de", "latin warm de", "emoji preload de", "latin tidy de"), log,
        )
    }

    @Test
    fun `a new language is read at once, beside the part of the old one that cannot be stopped`() = runTest {
        // A part being read does not stop when its job is cancelled: it has no point to stop at.
        val latin = object : SuggestionProvider by FallbackNlpProvider {
            override val providerId = "latin"
            override suspend fun warm(subtype: Subtype, forTyping: Boolean) {
                val language = subtype.primaryLocale.language
                withContext(NonCancellable) { delay(if (language == "en") 4_000 else 200) }
                log.add("$language at $currentTime")
            }
        }
        val preloader = ProviderPreloader(
            mapOf("latin" to latin), emoji, processScope(), StandardTestDispatcher(testScheduler),
        )
        preloader.forKeyboard(wanted("en"))
        advanceTimeBy(1_000)
        preloader.forKeyboard(wanted("de"))
        advanceTimeBy(9_000)
        assertEquals(listOf("de at 1200", "emoji preload de", "en at 4000"), log, "and no emoji names for English")
    }

    @Test
    fun `what corrects the first word is read first, and what nobody waits for last`() = runTest {
        val preloader = preloader(SlowProvider("latin", log, warmMs = 400))
        preloader.forKeyboard(wanted("en"))
        advanceUntilIdle()
        assertEquals(
            listOf("latin create", "latin preload en", "latin warm en", "emoji preload en", "latin tidy en"), log,
        )
    }

    @Test
    fun `what is switched off is not read`() = runTest {
        val preloader = preloader(SlowProvider("latin", log))
        val nothing = wanted("en").copy(typing = false, emoji = false)
        preloader.forKeyboard(nothing)
        advanceUntilIdle()
        assertEquals(listOf("latin create", "latin preload en", "latin tidy en"), log)

        log.clear()
        preloader.forKeyboard(nothing.copy(gliding = true))
        advanceUntilIdle()
        assertEquals(listOf("latin preload en", "latin warm en, its words only", "latin tidy en"), log)

        log.clear()
        preloader.forKeyboard(nothing.copy(typing = true, gliding = true))
        advanceUntilIdle()
        assertEquals(listOf("latin preload en", "latin warm en", "latin tidy en"), log)
    }

    @Test
    fun `nothing is read before it is known what is typed`() = runTest {
        preloader(SlowProvider("latin", log)).forKeyboard(null)
        advanceUntilIdle()
        assertEquals(emptyList(), log)
    }

    @Test
    fun `spell checking has its own provider prepared and nothing read ahead`() = runTest {
        val preloader = preloader(SlowProvider("latin", log), SlowProvider("han", log))
        preloader.forSpelling(
            subtype("en").copy(nlpProviders = SubtypeNlpProviderMap(spelling = "latin", suggestion = "han")),
        )
        advanceUntilIdle()
        assertEquals(listOf("latin create", "latin preload en"), log)
    }

    @Test
    fun `a step that fails takes nothing after it along`() = runTest {
        for (failing in listOf("create", "preload en", "warm en")) {
            log.clear()
            val preloader = preloader(SlowProvider("latin", log, failingIn = failing))
            preloader.forKeyboard(wanted("en"))
            advanceUntilIdle()
            preloader.created("latin")
            assertEquals(listOf("emoji preload en", "latin tidy en"), log.takeLast(2), "after a failed $failing")
        }
    }

    @Test
    fun `nothing else waits for the first letter, and a switch of language ends the wait for it`() = runTest {
        val preloader = preloader(SlowProvider("latin", log, typedAfterMs = 5_000))
        preloader.forKeyboard(wanted("fr"))
        advanceTimeBy(1_000)
        assertEquals(listOf("emoji preload fr", "latin tidy fr"), log.takeLast(2))
        preloader.forKeyboard(wanted("de"))
        advanceUntilIdle()
        assertEquals("latin the rest of de", log.last())
        assertFalse("latin the rest of fr" in log)

        log.clear()
        preloader.forKeyboard(wanted("de").copy(typing = false, gliding = true))
        advanceUntilIdle()
        assertFalse("latin the rest of de" in log, "whoever only swipes does not type")
    }

    @Test
    fun `what could not be read is tried again, a few times and no more`() = runTest {
        for ((incompleteFor, warmedInAll) in listOf(0 to 1, 1 to 2, 2 to 3, 9 to 4)) {
            log.clear()
            val preloader = preloader(SlowProvider("latin", log, incompleteFor = incompleteFor))
            preloader.forKeyboard(wanted("en"))
            advanceUntilIdle()
            assertEquals(warmedInAll, log.count { it == "latin warm en" }, "incomplete for $incompleteFor")
        }
        log.clear()
        val preloader = preloader(SlowProvider("latin", log, incompleteFor = 9))
        preloader.forKeyboard(wanted("en"))
        advanceTimeBy(1_000)
        preloader.forKeyboard(wanted("en").copy(typing = false))
        advanceUntilIdle()
        assertEquals(1, log.count { it == "latin warm en" }, "nor for whoever has switched suggestions off")
    }

    @Test
    fun `an unknown provider is no reason to stop`() = runTest {
        val preloader = preloader(SlowProvider("latin", log))
        preloader.forKeyboard(wanted("en", "gone"))
        preloader.created("gone")
        runCurrent()
        assertEquals(listOf("emoji preload en"), log)
    }
}
