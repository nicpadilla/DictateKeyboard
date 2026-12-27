/*
 * Copyright (C) 2026 DevEmperor (Dictate)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.LearnedPairs
import dev.patrickgold.florisboard.ime.dictionary.LearnedSnapshot
import dev.patrickgold.florisboard.ime.dictionary.LearnedWordEntry
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.FallbackNlpProvider
import dev.patrickgold.florisboard.ime.nlp.ProviderPreloader
import dev.patrickgold.florisboard.ime.nlp.Wanted
import dev.patrickgold.florisboard.ime.nlp.WordOrigin
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What [LatinLanguageProvider] reads when: everything typing needs in [LatinLanguageProvider.warm], so that no key
 * press has to, and nothing at all for whoever does not type. Every read of a file or a store goes through
 * [LatinLanguageProvider.Host], which writes it down here.
 */
class ReadAheadTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    /** The shipped files, small French and Portuguese lists of its own, and a record of what was asked for. */
    private inner class RecordingHost(
        private val shipped: ShippedHost = ShippedHost(prefs),
    ) : LatinLanguageProvider.Host by shipped {
        private val log: MutableList<String> = Collections.synchronizedList(ArrayList())

        /** What was read since the last time this was asked, in order. */
        fun reads(): List<String> = synchronized(log) { log.toList().also { log.clear() } }

        /** Held closed, the reading of a word list waits here. */
        var gate = CountDownLatch(0)

        /** And here that of the English misspellings, the first table after the words. */
        var fixesGate = CountDownLatch(0)

        var failing = false
        var userDictionaryFailing = false

        /** What was downloaded, counted up by whoever adds to it. */
        val downloaded: MutableSet<String> = Collections.synchronizedSet(hashSetOf("fr"))
        override val installedVersion = MutableStateFlow(0)

        override fun isDownloaded(lang: String): Boolean = lang in downloaded

        override fun dictText(lang: String): String {
            log.add("$lang words")
            assertTrue(gate.await(LONGEST_WAIT_S * 2, TimeUnit.SECONDS), "nobody let $lang be read")
            if (failing) throw OutOfMemoryError("not now")
            return when (lang) {
                "fr" -> FRENCH_WORDS
                "pt" -> """{"casa":200,"carro":190}"""
                "en" -> """{"the":255,"hime":240}"""
                else -> shipped.dictText(lang)
            }
        }

        override fun tableText(lang: String, kind: String): String? {
            log.add("$lang $kind")
            return when (lang) {
                "fr" -> "j'aime de\t40\nhôte de\t12\n"
                "pt" -> "casa carro\t10\n"
                else -> shipped.tableText(lang, kind)
            }
        }

        override fun assetText(path: String): String {
            log.add(path.substringAfterLast('/'))
            return shipped.assetText(path)
        }

        override fun openAsset(path: String): InputStream {
            log.add(path.substringAfterLast('/'))
            if (path.endsWith("en_fixes.bin")) {
                assertTrue(fixesGate.await(LONGEST_WAIT_S * 2, TimeUnit.SECONDS), "nobody let the fixes be read")
            }
            if (failing) throw OutOfMemoryError("not now")
            return shipped.openAsset(path)
        }

        override fun userDictionary(): LatinLanguageProvider.UserWords = object : LatinLanguageProvider.UserWords {
            override fun load() = Unit
            override val version = 1
            override fun allFor(locale: FlorisLocale) = emptyList<Nothing>().also {
                log.add("user's dictionary")
                if (userDictionaryFailing) throw IllegalStateException("no such provider")
            }
        }

        /** As the store keeps what it read of a language, so does this. */
        private val stored = HashMap<String, Any>()

        @Suppress("UNCHECKED_CAST")
        private fun <T : Any> once(what: String, read: () -> T): T =
            synchronized(stored) { stored.getOrPut(what) { log.add(what); read() } as T }

        override suspend fun learnedSnapshot(lang: String): LearnedSnapshot =
            once("$lang learned words") { LearnedSnapshot.of(lang, emptyList(), 0L) }

        override suspend fun learnedPairs(lang: String): LearnedPairs =
            once("$lang learned pairs") { LearnedPairs(lang, emptyList()) }

        /** Set up, it stands for the sweep of learned words, which takes its time in the database. */
        var sweep: (suspend () -> Unit)? = null

        override suspend fun forgetLearnedWordsOnce(
            lang: String,
            sweep: String,
            pick: (LearnedWordEntry) -> Boolean,
        ): List<LearnedWordEntry>? {
            this.sweep?.invoke()
            return null
        }

        override suspend fun pruneLearned(lang: String) {
            log.add("$lang expired")
        }
    }

    private val english = Subtype.DEFAULT
    private val french = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("fr", "FR"))
    private val german = Subtype.DEFAULT.copy(id = 9, primaryLocale = FlorisLocale.from("de", "DE"))

    /** Runs what waits for the first letter beside the test, as the keyboard does ([ProviderPreloader]). */
    private val background = CoroutineScope(Dispatchers.Default)

    private fun LatinLanguageProvider.warmAll(subtype: Subtype) {
        runBlocking { warm(subtype, forTyping = true) }
        background.launch { warmOnceTyped(subtype) }
    }

    /**
     * Waits until [done], as long as a slow machine may need, and fails if it never is, since a hung test says nothing.
     */
    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(LONGEST_WAIT_S)
        while (!done()) {
            if (System.nanoTime() > end) fail("still not, after $LONGEST_WAIT_S s: $what")
            Thread.sleep(1)
        }
    }

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        background.cancel()
        KeyProximityInfo.reset()
        TouchTrace.reset()
    }

    /** Types [text] letter by letter, each with everything a key press asks for, and returns the last word's strip. */
    private fun LatinLanguageProvider.type(text: String, subtype: Subtype): List<String> {
        var strip = emptyList<String>()
        for (end in 1..text.length) {
            val sofar = text.take(end)
            val word = sofar.takeLastWhile { it != ' ' }
            TouchTrace.reset()
            for (ch in word) {
                EvalKeyboard.centres[ch.lowercaseChar()]
                    ?.let { TouchTrace.pendingTap(it.first, it.second) } ?: TouchTrace.markPendingExact()
                TouchTrace.commit(ch.toString())
            }
            val range = if (word.isEmpty()) EditorRange.Unspecified else EditorRange(end - word.length, end)
            val content = EditorContent(sofar, 0, EditorRange.cursor(end), range, range)
            strip = runBlocking {
                revisionBefore(subtype, content)
                suggest(subtype, content, maxCandidates, true, true).map { it.text.toString() }
            }
        }
        return strip
    }

    @Test
    fun `once warm, typing English reads nothing`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        runBlocking {
            provider.preload(english)
            provider.warm(english, forTyping = true)
            provider.readApostropheTables().join()
        }
        assertTrue(provider.isWarm(english))
        assertNotEquals(emptyList(), host.reads())
        assertEquals("home", provider.type("I want to go hpme", english).first { it != "hpme" })
        assertEquals(emptyList(), host.reads())
        provider.type("Its were goign to tuesday, thier dont ", english)
        assertEquals(emptyList(), host.reads())
    }

    @Test
    fun `once warm, typing a language with accents reads nothing`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        provider.warmAll(french)
        provider.type("h", french)
        until("the pairs and triples are read, once a letter is typed") { provider.isWarm(french) }
        assertEquals(
            setOf(
                "fr words", "fr bigrams", "fr trigrams",
                "user's dictionary", "fr learned words", "fr learned pairs",
            ),
            host.reads().toSet(), "its own tables and no English ones",
        )
        assertTrue("j'aime" in provider.type("hote de jaime", french))
        assertEquals(emptyList(), host.reads())
    }

    @Test
    fun `whoever only dictates has no pairs and triples read from text`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        for (subtype in listOf(french, german)) {
            provider.warmAll(subtype)
            // Time enough to do what it must not.
            Thread.sleep(100)
            val lang = subtype.primaryLocale.language
            assertEquals(emptyList(), host.reads().filter { it == "$lang bigrams" || it == "$lang trigrams" })
            assertFalse(provider.isWarm(subtype), "the first words still wait for them")
        }
        provider.type("h", german)
        until("German is read") { provider.isWarm(german) }
        val reads = host.reads()
        assertTrue(reads.containsAll(listOf("de bigrams", "de trigrams")))
        assertFalse("fr bigrams" in reads, "nobody has typed French")
        assertFalse(provider.isWarm(french))
    }

    @Test
    fun `a switch to English does not wait for the list of the language before it`() {
        val host = RecordingHost().apply { gate = CountDownLatch(1) }
        val provider = LatinLanguageProvider(host)
        val preloader = ProviderPreloader(
            mapOf(LatinLanguageProvider.ProviderId to provider), FallbackNlpProvider, background,
        )
        fun typing(subtype: Subtype) =
            Wanted(subtype, typing = true, gliding = false, emoji = false, multilingual = false)
        try {
            preloader.forKeyboard(typing(french))
            until("French is being read") { "fr words" in host.reads() }
            preloader.forKeyboard(typing(english))
            until("English is read beside it") { provider.isWarm(english) && provider.apostropheTablesStarted }
            assertEquals("home", provider.type("I want to go hpme", english).first { it != "hpme" })
        } finally {
            host.gate.countDown()
        }
        assertFalse(provider.isWarm(french))
    }

    @Test
    fun `a second language's list is read beside the English tables, not before or after them`() {
        val host = RecordingHost(ShippedHost(prefs).apply { subtypes = listOf(english, french) })
            .apply {
                gate = CountDownLatch(1)
                fixesGate = CountDownLatch(1)
            }
        val provider = LatinLanguageProvider(host)
        runBlocking { prefs.suggestion.multilingualTyping.set(true) }
        try {
            background.launch { provider.warm(english, forTyping = true) }
            // Each is held while the other is asked for.
            host.awaitReads("fr words", "en_words.bin", "en_fixes.bin")
            host.fixesGate.countDown()
            host.awaitReads("en_context.bin", "en_apostrophes.bin")
            assertFalse(provider.isWarm(english), "a word is looked up in both")
            host.gate.countDown()
            until("both are read") { provider.isWarm(english) }
        } finally {
            host.gate.countDown()
            host.fixesGate.countDown()
            runBlocking { prefs.suggestion.multilingualTyping.set(false) }
        }
    }

    @Test
    fun `the sweep of learned words is not cut short by a switch of language`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        val deleting = CompletableDeferred<Unit>()
        val deleted = CompletableDeferred<Unit>()
        var ended = false
        host.sweep = {
            deleting.complete(Unit)
            deleted.await()
            ended = true
        }
        val reading = background.launch { provider.warm(french, forTyping = true) }
        until("the sweep is at work") { deleting.isCompleted }
        reading.cancel()
        deleted.complete(Unit)
        until("the reading has ended") { reading.isCompleted }
        assertTrue(ended)
    }

    @Test
    fun `the words are read before what the words before them say, and the apostrophes last`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        runBlocking {
            provider.warm(english, forTyping = true)
            provider.readApostropheTables().join()
        }
        val tables = host.reads().filter { it.startsWith("en") && "learned" !in it }
        assertEquals(
            listOf(
                "en_words.bin", "en_fixes.bin", "en_left_as_typed.txt", "en_other_languages.bin", "en_context.bin",
                "en_phrases.tsv", "en_apostrophes.bin",
            ),
            tables,
        )
    }

    @Test
    fun `with several languages typed, the others' words are read ahead too`() {
        val host = RecordingHost(ShippedHost(prefs).apply { subtypes = listOf(french, english) })
        val provider = LatinLanguageProvider(host)
        runBlocking {
            prefs.suggestion.multilingualTyping.set(true)
            try {
                provider.warm(french, forTyping = true)
            } finally {
                prefs.suggestion.multilingualTyping.set(false)
            }
        }
        val reads = host.reads()
        assertTrue("en_words.bin" in reads)
        assertFalse("en_context.bin" in reads, "but not their context, which nothing asks for")
    }

    @Test
    fun `the spell checker has the word list read and what is no slip, by its first word and no sooner`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        runBlocking { provider.preload(english) }
        assertEquals(emptyList(), host.reads())
        // The answer itself is Android's `SuggestionsInfo`, a stub on the JVM.
        runCatching { runBlocking { provider.spell(english, "hpme", emptyList(), emptyList(), 5, true, true) } }
        assertEquals(
            setOf(
                "en_words.bin", "user's dictionary", "en_left_as_typed.txt", "en_fixes.bin", "en_other_languages.bin",
            ),
            host.reads().toSet(), "nothing of what words stand beside",
        )
        assertFalse(provider.apostropheTablesStarted)
    }

    @Test
    fun `private swipe ranking never opens the personal dictionary`() = runBlocking {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        val vocabulary = provider.glideVocabulary(english, privateMode = true)
        assertTrue("keyboard" in vocabulary.words)
        assertTrue(vocabulary.frequency("keyboard") > 0.0)
        assertEquals(listOf("en_words.bin"), host.reads())
        provider.glideVocabulary(english, privateMode = false)
        assertTrue("user's dictionary" in host.reads())
    }

    @Test
    fun `where words are only swiped, the word list alone is read`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        runBlocking { provider.warm(english, forTyping = false) }
        assertEquals(listOf("en_words.bin"), host.reads())
        assertFalse(provider.isWarm(english), "that is not all typing needs")
        val listed = WordListText.parse(EvalKeyboard.dictFile("en.json").readText()).keys
        assertEquals(
            listed.filter { it.lowercase() !in OffensiveWords.NEVER_OFFERED },
            runBlocking { provider.getListOfWords(english) },
            "every word once, as the list has them, but none the keyboard never offers",
        )
    }

    @Test
    fun `nothing learned is read while learning is off, and what is old expires all the same`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        val was = prefs.suggestion.learnTypedWords.get()
        runBlocking {
            prefs.suggestion.learnTypedWords.set(false)
            try {
                provider.warm(french, forTyping = true)
                assertEquals(setOf("fr words", "user's dictionary"), host.reads().toSet())
                provider.tidy(french)
                assertEquals(listOf("fr expired"), host.reads())
            } finally {
                prefs.suggestion.learnTypedWords.set(was)
            }
        }
    }

    @Test
    fun `a list that could not be read leaves nothing to wait for, and is read by the next warm`() {
        val host = RecordingHost().apply { failing = true }
        val provider = LatinLanguageProvider(host)
        provider.warmAll(french)
        assertTrue(provider.isIncomplete)
        host.failing = false
        assertFalse("hôte" in provider.type("hote", french), "not by every key press")
        until("there is nothing left to wait for") { provider.isWarm(french) }
        assertTrue(provider.isIncomplete)
        runBlocking { provider.warm(french, forTyping = true) }
        assertFalse(provider.isIncomplete)
        assertTrue("hôte" in provider.type("hote", french))
        host.reads()
        runBlocking { provider.warm(french, forTyping = true) }
        assertEquals(emptyList(), host.reads(), "what is there is not read again")
    }

    @Test
    fun `a list that ships and could not be read is read by the next warm as well`() {
        val host = RecordingHost().apply { failing = true }
        val provider = LatinLanguageProvider(host)
        runBlocking {
            provider.warm(english, forTyping = true)
            provider.readApostropheTables().join()
        }
        assertTrue(provider.isWarm(english))
        assertTrue(provider.isIncomplete)
        host.failing = false
        host.reads()
        assertFalse("home" in provider.type("I want to go hpme", english))
        assertEquals(emptyList(), host.reads().filter { it.endsWith(".bin") }, "not by every key press")
        runBlocking { provider.warm(english, forTyping = true) }
        assertFalse(provider.isIncomplete)
        assertTrue("home" in provider.type("I want to go hpme", english))
    }

    @Test
    fun `a downloaded English list takes the place of the one that ships, and of nothing else`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        runBlocking {
            provider.create()
            provider.warm(english, forTyping = true)
        }
        assertEquals("home", provider.type("I want to go hpme", english).first { it != "hpme" })
        host.reads()
        host.downloaded.add("en")
        host.installedVersion.value++
        val reads = host.awaitReads("en words").toMutableList()
        until("English is read again") { provider.isWarm(english) }
        reads.addAll(host.reads())
        assertFalse("en bigrams" in reads || "en trigrams" in reads, "the totals that ship fit nothing else")
        assertEquals("hime", provider.type("I want to go hpme", english).first { it != "hpme" })
        assertTrue("thief" in provider.type("I saw the theif", english), "and the misspellings are the same")
        host.downloaded.remove("en")
        host.installedVersion.value++
        until("the list that ships is back") { "home" in provider.type("I want to go hpme", english) }
    }

    @Test
    fun `nothing is learned while the word list could not be read`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        fun learn(word: String) = runBlocking {
            provider.learnTypedWord(
                french, word, WordOrigin.TYPED, tapPoints = null, isPrivateSession = false, trustedByUser = true,
            )
        }
        host.failing = true
        assertFalse(learn("de").learned, "a common word looks unknown then")
        assertFalse(learn("zorblax").learned)
        host.failing = false
        runBlocking { provider.warm(french, forTyping = true) }
        assertTrue(learn("zorblax").learned)
        assertFalse(learn("de").learned)
    }

    @Test
    fun `a dictionary of the user's that cannot be asked keeps no table from being read`() {
        val host = RecordingHost().apply { userDictionaryFailing = true }
        val provider = LatinLanguageProvider(host)
        provider.warmAll(french)
        provider.type("h", french)
        until("all of it is read") { provider.isWarm(french) }
        assertTrue(host.reads().containsAll(listOf("fr words", "fr bigrams", "fr trigrams")))
    }

    /** Waits, as long as a slow machine may need, until all of [expected] was read, and returns all that was. */
    private fun RecordingHost.awaitReads(vararg expected: String): List<String> {
        val seen = ArrayList<String>()
        until("${expected.toList()} are read") { seen.addAll(reads()); seen.containsAll(expected.toList()) }
        return seen
    }

    @Test
    fun `a language that was just downloaded is read ahead as well`() {
        val host = RecordingHost()
        val provider = LatinLanguageProvider(host)
        val portuguese = french.copy(id = 8, primaryLocale = FlorisLocale.from("pt", "PT"))
        runBlocking {
            provider.create()
            provider.preload(portuguese)
            provider.warm(portuguese, forTyping = true)
        }
        assertEquals(emptyList(), host.reads(), "there is no list yet")
        host.downloaded.add("pt")
        host.installedVersion.value++
        host.awaitReads("pt words", "user's dictionary", "pt learned pairs")
        assertTrue("casa" in provider.type("cas", portuguese))
        until("the rest is read once a letter is typed") { provider.isWarm(portuguese) }
        host.awaitReads("pt bigrams", "pt trigrams")
        assertEquals(emptyList(), host.reads())
    }

    @Test
    fun `what was read before the keyboard is set up is kept, and nothing is read where nobody types`() {
        val typedOn = RecordingHost()
        val keyboard = LatinLanguageProvider(typedOn)
        val spelledOn = RecordingHost()
        val spellChecker = LatinLanguageProvider(spelledOn)
        keyboard.warmAll(french)
        keyboard.type("h", french)
        until("French is read") { keyboard.isWarm(french) }
        runBlocking {
            keyboard.create()
            spellChecker.create()
            spellChecker.preload(french)
        }
        typedOn.reads()
        spelledOn.installedVersion.value++
        // Time enough for both to do what they must not.
        Thread.sleep(200)
        keyboard.type("hote de", french)
        assertEquals(emptyList(), typedOn.reads())
        assertEquals(emptyList(), spelledOn.reads())
    }

    @Test
    fun `a switch of language stops the reading after the table it is at, and keeps that one`() {
        val host = RecordingHost().apply { gate = CountDownLatch(1) }
        val provider = LatinLanguageProvider(host)
        val reading = background.launch {
            provider.warm(french, forTyping = true)
            provider.warmOnceTyped(french)
        }
        until("French is being read") { "fr words" in host.reads() }
        reading.cancel()
        host.gate.countDown()
        until("the reading has ended") { reading.isCompleted }
        assertEquals(emptyList(), host.reads().filter { it.startsWith("fr") && "learned" !in it })
        assertFalse(provider.isWarm(french))
        provider.warmAll(french)
        provider.type("h", french)
        until("French is read") { provider.isWarm(french) }
        assertFalse("fr words" in host.reads())
    }

    private companion object {
        /** Far more than anything here takes, even where the machine is busy with something else. */
        const val LONGEST_WAIT_S = 20L

        const val FRENCH_WORDS = """{"de":255,"hôte":180,"aime":200,"j'aime":170,"hotel":160}"""
    }
}
