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

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.UndoneCorrectionEntry
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SuggestionStart] on the test scheduler's clock, with the settings read when a test says so: what is read or
 * corrected before that is for nobody.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SuggestionStartTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val standIn = Subtype.DEFAULT
    private val german = Subtype.DEFAULT.copy(id = 1_758_000_000_000, primaryLocale = FlorisLocale.from("de", "DE"))
    private val chinese = german.copy(id = 1_758_000_000_001, primaryLocale = FlorisLocale.from("zh", "CN"))

    private val settingsRead = MutableStateFlow(false)
    private val active = MutableStateFlow(standIn)
    private val start = SuggestionStart(prefs, settingsRead, active, forcesSuggestionOn = { it == chinese })

    /** Everything that was wanted, in order. */
    private val wanted = ArrayList<Wanted?>()

    @AfterTest
    fun forgetSettings() = runBlocking {
        prefs.localization.subtypes.reset()
        prefs.suggestion.enabled.reset()
        prefs.glide.enabled.reset()
        prefs.emoji.suggestionEnabled.reset()
        prefs.suggestion.multilingualTyping.reset()
        prefs.suggestion.learnTypedWords.reset()
        Unit
    }

    private fun TestScope.follow() {
        backgroundScope.launch { start.wanted.collect { wanted.add(it) } }
        runCurrent()
    }

    @Test
    fun `the stand-in is told from a language somebody types`() {
        val stored = """[{"id":1758000000000}]"""
        val cases = listOf(
            Triple(standIn, false, "") to null,
            Triple(german, false, stored) to null,
            Triple(standIn, true, stored) to null,
            Triple(standIn, true, "") to standIn,
            Triple(standIn, true, "[]") to standIn,
            Triple(german, true, stored) to german,
        )
        for ((given, known) in cases) {
            val (subtype, settingsRead, storedSubtypes) = given
            assertEquals(known, knownSubtype(subtype, settingsRead, storedSubtypes), "$settingsRead $storedSubtypes")
        }
    }

    @Test
    fun `whoever types German never has English wanted`() = runTest {
        start.keyboardStarted()
        follow()
        prefs.localization.subtypes.set("""[{"id":1758000000000}]""")
        settingsRead.value = true
        runCurrent()
        assertEquals(listOf<Wanted?>(null), wanted, "the stand-in is still active")
        active.value = german
        runCurrent()
        assertEquals(listOf(null, german), wanted.map { it?.subtype })
    }

    @Test
    fun `whoever never chose a language has English wanted once the settings are read`() = runTest {
        start.keyboardStarted()
        follow()
        assertEquals(listOf<Wanted?>(null), wanted)
        settingsRead.value = true
        runCurrent()
        assertEquals(standIn, wanted.last()?.subtype)
    }

    @Test
    fun `without a keyboard nothing is wanted`() = runTest {
        settingsRead.value = true
        active.value = german
        follow()
        prefs.glide.enabled.set(true)
        runCurrent()
        assertEquals(listOf<Wanted?>(null), wanted)
        start.keyboardStarted()
        runCurrent()
        assertEquals(german, wanted.last()?.subtype)
    }

    @Test
    fun `what is switched off is not wanted, and is as soon as it is switched on`() = runTest {
        prefs.suggestion.enabled.set(false)
        prefs.emoji.suggestionEnabled.set(false)
        settingsRead.value = true
        active.value = german
        start.keyboardStarted()
        follow()
        val nothing = Wanted(german, typing = false, gliding = false, emoji = false, multilingual = false)
        assertEquals(listOf<Wanted?>(nothing), wanted)

        prefs.suggestion.enabled.set(true)
        runCurrent()
        assertEquals(nothing.copy(typing = true), wanted.last())
        prefs.glide.enabled.set(true)
        runCurrent()
        assertEquals(nothing.copy(typing = true, gliding = true), wanted.last())
        prefs.suggestion.multilingualTyping.set(true)
        prefs.emoji.suggestionEnabled.set(true)
        runCurrent()
        assertEquals(Wanted(german, typing = true, gliding = true, emoji = true, multilingual = true), wanted.last())
    }

    @Test
    fun `whoever removes the last language has English wanted, whichever setting changes first`() = runTest {
        settingsRead.value = true
        start.keyboardStarted()
        for (storedFirst in listOf(true, false)) {
            prefs.localization.subtypes.set("""[{"id":1758000000000}]""")
            active.value = german
            follow()
            assertEquals(german, wanted.last()?.subtype)
            if (storedFirst) prefs.localization.subtypes.set("[]") else active.value = standIn
            runCurrent()
            if (storedFirst) active.value = standIn else prefs.localization.subtypes.set("[]")
            runCurrent()
            assertEquals(standIn, wanted.last()?.subtype, "stored first: $storedFirst")
        }
    }

    private val taken = UndoneCorrectionEntry(typed = "yurt", corrected = "hurt", lang = "en", lastUsed = 0)

    private fun UndoneCorrections.hold(entry: UndoneCorrectionEntry) =
        contains(entry.lang, entry.typed, entry.corrected, withStored = true)

    /** Asks whether [subtype] is settled; the answer is null until there is one. */
    private fun TestScope.settled(subtype: Subtype): () -> Boolean? {
        val answer = backgroundScope.async { start.settled(subtype) }
        runCurrent()
        return { runCurrent(); if (answer.isCompleted) answer.getCompleted() else null }
    }

    @Test
    fun `the stand-in is refused, and only once the settings are read`() = runTest {
        backgroundScope.launch { start.followUndoneCorrections(UndoneCorrections()) { flowOf(emptyList()) } }
        val standInSettled = settled(standIn)
        val germanSettled = settled(german)
        assertNull(standInSettled())
        prefs.localization.subtypes.set("""[{"id":1758000000000}]""")
        settingsRead.value = true
        assertEquals(false, standInSettled())
        assertEquals(true, germanSettled())
    }

    @Test
    fun `nothing is corrected before it is known what the user took back`() = runTest {
        val memory = UndoneCorrections()
        var opened = false
        backgroundScope.launch {
            start.followUndoneCorrections(memory) { flow { opened = true; delay(150); emit(listOf(taken)) } }
        }
        val settled = settled(german)
        advanceTimeBy(1_000)
        assertFalse(opened, "the settings are not read, so nobody knows whether learning is on")
        settingsRead.value = true
        runCurrent()
        advanceTimeBy(149)
        assertNull(settled())
        advanceTimeBy(2)
        assertEquals(true, settled())
        assertTrue(memory.hold(taken))
    }

    @Test
    fun `a store that cannot be read counts as one that holds nothing`() = runTest {
        settingsRead.value = true
        val broken = listOf<() -> Flow<List<UndoneCorrectionEntry>>>({ flow { error("broken") } }, { error("locked") })
        for (stored in broken) {
            val start = SuggestionStart(prefs, settingsRead, active) { false }
            backgroundScope.launch { start.followUndoneCorrections(UndoneCorrections(), stored) }
            runCurrent()
            assertEquals(true, withTimeoutOrNull(1) { start.settled(german) })
        }
    }

    @Test
    fun `with learning off the store is not read, and nothing waits for it`() = runTest {
        settingsRead.value = true
        prefs.suggestion.learnTypedWords.set(false)
        val memory = UndoneCorrections()
        var asked = 0
        backgroundScope.launch { start.followUndoneCorrections(memory) { asked++; flowOf(listOf(taken)) } }
        assertEquals(true, settled(german)())
        assertEquals(0, asked)
        prefs.suggestion.learnTypedWords.set(true)
        runCurrent()
        assertTrue(memory.hold(taken))
        prefs.suggestion.learnTypedWords.set(false)
        runCurrent()
        assertFalse(memory.hold(taken))
    }

    @Test
    fun `where the candidates are what is typed, the switch does not count`() = runTest {
        prefs.suggestion.enabled.set(false)
        settingsRead.value = true
        active.value = chinese
        start.keyboardStarted()
        follow()
        assertEquals(true, wanted.last()?.typing)
        assertNull(wanted.find { it?.typing == false })
    }
}
