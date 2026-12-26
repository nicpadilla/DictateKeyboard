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
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordRevision
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream
import kotlin.math.ln
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The apostrophe pairs (keyboards project): how [ApostrophePairs] reads the words around a word and weighs them, and
 * the provider's use of them on the shipped table — the strip at Space, and the revision once the next word is typed.
 * `DevSetReplayTest` measures what they are worth.
 */
class ApostrophePairsTest {

    private fun context(before: String, word: String, after: String = "") =
        ApostrophePairs.contextOf(before, word, after)

    // ── The words around a word ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a clause start stands in for the word before, and a clause end for the word after`() {
        val greeting = context("Hello, ", "were", " going")!!
        assertEquals(ApostrophePairs.AFTER_GREETING, greeting.l1)
        assertEquals("going", greeting.r1)
        assertEquals(ApostrophePairs.CLAUSE_START, context("Okay, ", "were")!!.l1)
        assertEquals(ApostrophePairs.SENTENCE_START, context("Done. ", "were")!!.l1)
        assertEquals(ApostrophePairs.SENTENCE_START, context("", "were")!!.l1)
        assertEquals(ApostrophePairs.CLAUSE_START, context("I know \u2014 ", "were")!!.l1, "after a dash")
        assertEquals(ApostrophePairs.CLAUSE_START, context("She said \"", "were")!!.l1, "after an opening quote")
        val middle = context("I wish we ", "were", " closer")!!
        assertEquals("we", middle.l1)
        assertEquals(ApostrophePairs.CLAUSE_END, context("I wish we ", "were", ", or")?.r1 ?: "none")
        assertEquals(ApostrophePairs.CLAUSE_END, context("I wish we ", "were")!!.r1, "nothing after it yet")
        assertNull(context("Hello, ", "were", " 2")!!.r1, "a number gives no window")
        assertEquals(ApostrophePairs.CLAUSE_END, context("Hello, ", "were", " \"going")!!.r1, "the next word opens a quote")
    }

    @Test
    fun `a word that is part of another is no word of its own`() {
        assertNull(context("foo-", "were", " going"), "a hyphenated word")
        assertNull(context("x", "were", " going"))
        assertEquals("don't", context("I don\u2019t ", "well", " know")!!.l1, "a curly apostrophe reads as '")
    }

    @Test
    fun `a capital counts where a sentence starts, and not after a title or in mid-sentence`() {
        assertTrue(context("", "Were", " going")!!.eligible)
        assertTrue(context("Sure. ", "Were", " going")!!.eligible)
        assertTrue(context("He said \"", "Were", " going")!!.eligible, "after an opening quote")
        assertTrue(context("I said ", "were", " going")!!.eligible, "a word in lower case anywhere")
        assertFalse(context("I told ", "Hell", " said")!!.eligible, "a name in mid-sentence")
        assertTrue(context("If so, ", "Ill", " be")!!.eligible, "the pronoun's capital anywhere")
        assertFalse(context("", "WERE", " going")!!.eligible, "capitals")
        assertFalse(context("Ask Mr. ", "Cant", " about")!!.eligible, "a name after a title")
        assertTrue(context("Latency was 200 ms. ", "Its", " fine")!!.eligible, "\"ms.\" ends a sentence")
    }

    @Test
    fun `a line break ends a sentence`() {
        val broken = context("Thanks\n", "Were", " going")!!
        assertEquals(ApostrophePairs.SENTENCE_START, broken.l1)
        assertTrue(broken.eligible)
        assertEquals("thanks", context("Thanks ", "were", " going")!!.l1)
    }

    @Test
    fun `no contraction after an article or a possessive, an 's included`() {
        assertTrue(ApostrophePairs.isGuarded("won't", "his"))
        assertTrue(ApostrophePairs.isGuarded("i'll", "the"))
        assertTrue(ApostrophePairs.isGuarded("won't", "farmer's"), "a possessive noun")
        assertFalse(ApostrophePairs.isGuarded("it's", "her"), "an 's after `her`: \"tell her it's fine\"")
        assertTrue(ApostrophePairs.isGuarded("it's", "farmer's"))
        assertFalse(ApostrophePairs.isGuarded("we're", ApostrophePairs.SENTENCE_START))
        assertFalse(ApostrophePairs.isGuarded("we're", "and"))
        assertFalse(ApostrophePairs.isGuarded("we're", null))
    }

    // ── The leads ────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a form's lead adds up the windows it stands in`() {
        val windows = object : NgramCounts {
            private val counts = mapOf(
                "L <g> we're" to 19L, "L <g> were" to 4L, "S <g> we're going" to 5L, "R we're going" to 7L,
                "R were going" to 3L, "R were home" to 1L,
            )
            override val size get() = counts.size
            override fun countOf(key: String) = counts[key] ?: 0L
        }
        fun leads(before: String, after: String) =
            ApostrophePairs.leads("were", context(before, "were", after)!!, windows)
        val going = leads("Hello, ", " going")
        assertEquals(ln(20.0 / 5.0), going.atSpace, 1e-9)
        assertEquals(ln(20.0 / 5.0) + ln(6.0) + ln(8.0 / 4.0), going.withNext, 1e-9)
        assertTrue(going.nextSeen)
        assertEquals(ln(20.0 / 5.0) + ln(1.0 / 2.0), leads("Hello, ", " home").withNext, 1e-9, "counted beside `were`")
        val number = leads("Hello, ", " 2")
        assertEquals(number.atSpace, number.withNext, "a number says nothing")
        assertFalse(number.nextSeen)
        assertEquals(ln(8.0 / 4.0), leads("At 5 ", " going").withNext, 1e-9, "nor does one before the word")
    }

    private val windows by lazy {
        PackedTables { path -> ShippedHost.assetFile(path).inputStream() }.apostrophes!!
    }

    @Test
    fun `the shipped table reads whole`() {
        assertEquals(88_802, windows.size)
        assertEquals(333L, windows.countOf("L <c> can't"))
    }

    @Test
    fun `the next word counts where it was counted beside either form`() {
        fun seen(next: String) = ApostrophePairs.leads("were", context("Hello, ", "were", " $next")!!, windows).nextSeen
        assertTrue(seen("going"))
        assertFalse(seen("2"), "a number")
        assertFalse(seen("zzyzxqk"), "a word never counted beside `were` or `we're`")
        assertFalse(ApostrophePairs.leads("were", context("Hello, ", "were", " \"going")!!, windows).nextSeen, "a quote")
    }

    // ── On the shipped table, through the provider ──────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // Phase 6's partners, asked about the same words, need a keyboard; the evaluation's own stands in for one.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    /**
     * A provider with [change] made to its tuning and the pairs' table read, as the keyboard has it once `warm` has
     * started its reading and that has ended.
     */
    private fun ready(
        host: ShippedHost = ShippedHost(prefs),
        change: (CorrectionReaders.Tuning) -> CorrectionReaders.Tuning = { it },
    ): LatinLanguageProvider = LatinLanguageProvider(host).apply {
        tuning = change(tuning)
        runBlocking { readApostropheTables().join() }
    }

    private val provider by lazy { ready() }

    private fun composing(text: String, word: String): EditorContent {
        val range = EditorRange(text.length - word.length, text.length)
        return EditorContent(text, 0, EditorRange.cursor(text.length), range, range)
    }

    private fun strip(
        prefix: String,
        word: String,
        on: LatinLanguageProvider = provider,
        subtype: Subtype = Subtype.DEFAULT,
    ): List<SuggestionCandidate> = runBlocking {
        on.suggest(subtype, composing(prefix + word, word), on.maxCandidates, true, true)
    }

    private fun revision(
        text: String,
        next: String,
        on: LatinLanguageProvider = provider,
        subtype: Subtype = Subtype.DEFAULT,
    ): WordRevision? = runBlocking { on.revisionBefore(subtype, composing(text, next)) }

    private fun revised(text: String, next: String, on: LatinLanguageProvider = provider): String? =
        revision(text, next, on)?.revised

    private fun first(prefix: String, word: String): String = strip(prefix, word).first().text.toString()

    private fun taken(prefix: String, word: String, on: LatinLanguageProvider = provider): String? =
        strip(prefix, word, on).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun `the user's sentence is put right once the next word is typed`() {
        val were = revision("Hello, were going", "going")
        assertEquals("were", were?.typed)
        assertEquals("we're", were?.revised)
        assertEquals(7, were?.start)
        assertEquals(" ", were?.between)
        assertEquals("going", were?.next)
        // And the other pairs, from the development cases.
        assertEquals("it's", revised("Hey, its me", "me"))
        assertEquals("you're", revised("Hi Sam, your invited", "invited"))
        assertEquals("we'll", revised("Hi Dad, well be", "be"))
        assertEquals("let's", revised("Hey Alex, lets grab", "grab"))
        assertEquals("can't", revised("Hey there, cant talk", "talk"))
        assertEquals("won't", revised("Hi again, wont be", "be"))
        assertEquals("he'll", revised("Hi Maria, hell be", "be"))
        assertEquals("we'd", revised("Hi Aunt Rita, wed love", "love"))
    }

    @Test
    fun `words meant as typed stay`() {
        for ((text, next) in listOf(
            "Were you" to "you", "I wish we were closer" to "closer", "The movie was long but its ending" to "ending",
            "My sister loves your running" to "running", "Well that" to "that", "You might as well come" to "come",
            "He is strict but fair and lets us" to "us", "My grandfather was wont to" to "to",
            "My sister has been ill since" to "since", "Hell yes" to "yes", "It sounds like hell on" to "on",
            "Our neighbors wed at" to "at",
        )) {
            assertNull(revision(text, next), text)
        }
    }

    @Test
    fun `wed is the day before what no verb is, and where were all is a question`() {
        for ((text, next) in listOf(
            "Wed in" to "in", "they wed at" to "at", "I am free wed or" to "or", "Wed and" to "and",
            "Where were all" to "all", "Why were all" to "all",
        )) {
            assertNull(revised(text, next), text)
        }
        assertEquals("We'd", revised("Wed love", "love"))
        assertEquals("We're", revised("Were all going", "going"))
        assertEquals("we're", revised("where were going", "going"))
    }

    @Test
    fun `were all and were both wait for the word behind them`() {
        for ((text, next) in listOf(
            "Were all" to "all", "were both" to "both", "Ok, were all" to "all", "Were all the" to "the",
            "Were all of" to "of", "were all these" to "these", "were all your" to "your", "Were both of" to "of",
            "Were both Tom" to "Tom", "were both his" to "his", "Wow. Were all those" to "those",
        )) {
            assertNull(revision(text, next), text)
        }
        for ((text, next) in listOf(
            "Were all going" to "going", "were all fine" to "fine", "Ok. Were all here" to "here",
            "Were both tired" to "tired", "Yes. Were both off" to "off", "Were all so" to "so",
        )) {
            val revision = assertNotNull(revision(text, next), text)
            assertEquals("we're", revision.revised.lowercase(), text)
            assertEquals(text.indexOf("were", ignoreCase = true), revision.start, text)
            assertTrue(text.endsWith(revision.typed + revision.between + revision.next), text)
        }
        // The word before tells enough inside a sentence, and no other word is looked at two words back.
        assertNull(revision("they were all going", "going"))
        assertNull(revision("Its all going", "going"))
        assertNull(revision("Were  all, going", "going"))
    }

    @Test
    fun `were stays where a question word opens the question`() {
        for ((text, next) in listOf(
            "Why were so" to "so", "why were so" to "so", "Hey, why were so" to "so", "Ok. Where were all" to "all",
            "When were Tom" to "Tom", "When were potatoes" to "potatoes", "but why were all" to "all",
            "Since when were they" to "they", "since when were americans" to "americans", "How were things" to "things",
            "What were people" to "people", "and what were u" to "u", "why were u" to "u",
            "so many people, where were all" to "all", "\"Why were so" to "so",
        )) {
            assertNull(revision(text, next), text)
        }
        // Clauses begin with the same words.
        assertEquals("we're", revised("When were done", "done"))
        assertEquals("we're", revised("What were doing", "doing"))
        assertEquals("we're", revised("but when were talking", "talking"))
    }

    @Test
    fun `were becomes we're behind a question word inside a sentence`() {
        for ((text, next) in listOf(
            "that's why were so" to "so", "I know why were here" to "here", "is that where were meeting" to "meeting",
            "that is how were doing" to "doing", "this is what were all" to "all", "thats where were all" to "all",
            "call me when were done" to "done", "no idea how were getting" to "getting",
        )) {
            assertEquals("we're", revised(text, next), text)
        }
        for ((text, next) in listOf(
            "I wonder where were you" to "you", "nobody knows what were the" to "the",
            "asked me how were they" to "they",
            "the people who were here" to "here",
        )) {
            assertNull(revision(text, next), text)
        }
    }

    @Test
    fun `were your begins a question`() {
        for (text in listOf("Were your", "Hey, were your", "1. Were your", "(were your")) {
            assertNull(revision(text, "your"), text)
        }
    }

    @Test
    fun `forms of she need a subject position and a verb`() {
        for ((text, expected) in listOf(
            "Shell be" to "She'll", "I think shell come" to "she'll", "Mary told John shell try" to "she'll",
            "We would have left if shed been" to "she'd", "They think shell check" to "she'll",
            "Shed rather" to "She'd", "She said shed go" to "she'd", "The job shed been" to "she'd",
            "If only shed have" to "she'd",
        )) assertEquals(expected, revised(text, text.substringAfterLast(' ')), text)
        for (text in listOf(
            "Shell out", "Shell script", "Open a shell command", "The shell will", "A shell company",
            "Shed light", "Shed tears", "The shed door", "Has that shed got", "Has your old shed been",
            "She shed some", "We saw the shed in", "Try `shell be", "Visit https://example.com/shell be",
        )) assertNull(revision(text, text.substringAfterLast(' ')), text)
        val off = ready { it.copy(apostrophePairs = false) }
        assertNull(revision("Shell be", "be", on = off))
        assertNull(revision("Shed rather", "rather", on = off))
    }

    @Test
    fun `ill can describe a noun even at a sentence start`() {
        for (next in listOf("health", "luck", "will", "treatment", "intent", "effects", "feeling", "at", "advised")) {
            assertNull(revision("Ill $next", next), next)
        }
        for (next in listOf("always", "miss", "discuss", "focus", "call", "be", "see", "go")) {
            assertEquals("I'll", revised("Ill $next", next), next)
        }
    }

    @Test
    fun `the next word can complete a phrase or restore a literal reading`() {
        for ((text, expected) in listOf(
            "Well do it" to "We'll", "Well have to" to "We'll", "Shell help you" to "She'll",
            "Shed better leave" to "She'd",
        )) {
            val edit = revision(text, text.substringAfterLast(' '))
            assertEquals(expected, edit?.revised, text)
            assertEquals(" " + text.split(' ')[1] + " ", edit?.between)
        }
        for ((text, expected) in listOf(
            "We'll do you" to "Well", "We'll have you" to "Well", "We'll tell me" to "Well",
            "She'll help page" to "Shell", "She'll return code" to "Shell", "She'd better light" to "Shed",
        )) {
            val edit = revision(text, text.substringAfterLast(' '))
            assertEquals(expected, edit?.revised, text)
            assertTrue(edit!!.restoresTyped, text)
        }
        assertNull(revision("Well do you", "you"))
        assertNull(revision("Well have you", "you"))
        assertNull(revision("Shed better light", "light"))
        assertNull(revision("Shell help page", "page"))
        assertNull(revision("She'll return home", "home"))
    }

    @Test
    fun `the third word can complete a contraction about you or it`() {
        for ((text, expected) in listOf(
            "Your very kind" to "You're", "Your good at" to "You're", "Your good enough" to "You're",
            "I hear your selling your" to "you're", "I know your doing it" to "you're",
            "Its cloudy today" to "It's", "Its six o'clock" to "It's", "Its five thirty" to "It's",
        )) assertEquals(expected, revised(text, text.substringAfterLast(' ')), text)
        for (text in listOf(
            "I don't like your going", "I appreciate your doing", "Your very best", "Your very first",
            "Your good friend", "Its six legs", "Its cold water", "It's cold outside", "It's hard work",
            "It's true that", "It's little wonder",
        )) assertNull(revision(text, text.substringAfterLast(' ')), text)
        val off = ready { it.copy(apostrophePairs = false) }
        assertNull(revised("Your very kind", "kind", off))
        assertNull(revised("Its five thirty", "thirty", off))
    }

    @Test
    fun `a noun can restore a possessive only if the keyboard changed it`() {
        for ((text, expected) in listOf(
            "It's true value" to "Its", "It's hard drive" to "Its", "It's father was" to "Its",
            "You're running shoes" to "Your", "You're driving test" to "Your", "You're right hand" to "Your",
        )) {
            val edit = revision(text, text.substringAfterLast(' '))
            assertEquals(expected, edit?.revised, text)
            assertTrue(edit!!.restoresTyped, text)
        }
    }

    @Test
    fun `restore a possessive before a noun or its own verb`() {
        for (text in listOf(
            "You're wrong answer", "You're working hours", "You're helping hand", "You're busy schedule",
            "You're happy smile", "You're sick child", "It's true colors", "It's true worth", "It's good points",
            "It's only chance", "It's bark is", "It's density is", "It's light has", "It's writing rules",
        )) {
            val edit = revision(text, text.substringAfterLast(' '))
            assertEquals(if (text.startsWith("You")) "Your" else "Its", edit?.revised, text)
            assertTrue(edit!!.restoresTyped, text)
        }
        for (text in listOf(
            "You're only human", "You're busy people", "It's good exercise", "It's simple things",
            "It's weird isn't", "It's true that", "What it's doing is", "You're working hard",
            "I hated your leaving", "We opposed your going", "It proved its worth", "Give it its due",
        )) assertNull(revision(text, text.substringAfterLast(' ')), text)
    }

    @Test
    fun `a full stop can settle your and its when the next word alone cannot`() {
        for ((text, expected) in listOf(
            "Your beautiful" to "You're", "Your late" to "You're", "Your busy" to "You're",
            "Your grounded" to "You're", "Your very reliable" to "You're",
            "Its foggy" to "It's", "Its scratched" to "It's",
        )) {
            val edit = assertNotNull(revision(text, text.substringAfterLast(' ')), text)
            assertEquals(expected, edit.revised, text)
            assertTrue(edit.allowsEnding('!'), text)
            assertFalse(edit.allowsEnding(null), text)
            assertFalse(edit.allowsEnding(','), text)
        }
        for (text in listOf(
            "I know your bloodshed", "I know your newlywed", "I know your mouthful", "I know your speed",
            "Your late flight", "Its cold water", "Your happy ending", "Watch your back",
            "I hate your singing", "Your very best", "Let me know your schedule",
            "Run `your beautiful", "See @your beautiful", "Your BUSY",
        )) assertNull(revision(text, text.substringAfterLast(' ')), text)
        assertNull(revision("Your busy", "busy", ready { it.copy(apostrophePairs = false) }))
        val was = prefs.correction.autoCorrectStrength.get()
        try {
            runBlocking { prefs.correction.autoCorrectStrength.set(AutoCorrectStrength.CAUTIOUS) }
            assertNull(revision("Your busy", "busy"))
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(was) }
        }
    }

    @Test
    fun `well look speaks to somebody`() {
        for (text in listOf("Well look", "well look", "Hey. Well look", "Oh yeah, well look", "\"Well look")) {
            assertNull(revision(text, "look"), text)
        }
        assertEquals("We'll", revised("Well see", "see"))
        assertEquals("we'll", revised("I think well look", "look"), "no beginning")
    }

    @Test
    fun `a sentence start keeps its capital`() {
        assertEquals("We're", revised("Were heading", "heading"))
        assertEquals("It's", revised("Its snowing", "snowing"))
        assertNull(revision("Were Tom", "Tom"), "a question about Tom")
        assertNull(revision("Sami and Layla were trying", "trying"), "a name the table does not know")
        assertEquals("I'll", revised("Ill be", "be"))
    }

    @Test
    fun `I'll takes the pronoun's capital while auto-capitalisation is on`() {
        assertEquals("I'll", revised("Morning, ill call", "call"))
        // Set back: the other tests read it.
        val was = prefs.correction.autoCapitalization.get()
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        try {
            assertEquals("i'll", revised("Morning, ill call", "call"))
        } finally {
            runBlocking { prefs.correction.autoCapitalization.set(was) }
        }
    }

    @Test
    fun `no contraction after an article or a possessive`() {
        assertNull(revision("the old farmer's wont was", "was"), "a possessive noun")
        assertNull(revision("As is his wont to", "to"))
    }

    @Test
    fun `names, tokens, code and other languages are left alone`() {
        assertNull(revision("I told Hell said", "said"), "a capital in mid-sentence")
        assertNull(revision("Ask Mr. Cant about", "about"), "a name after a title")
        assertNull(revision("WERE going", "going"), "capitals")
        assertNull(revision("Ping @were going", "going"), "a handle")
        assertNull(revision("Run `its going", "going"), "code")
        assertNull(revision("Hello, were, going", "going"), "a mark between the words")
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        assertNull(revision("Hallo, hell ist", "ist", subtype = german))
        assertEquals("we're", revised("Hello, were going", "going"), "the same words in English")
    }

    @Test
    fun `only the pairs revise the ten plain words`() {
        // `ill` meant as typed in the development cases: weighed like any other word, it is a slip of `all`.
        val meant = listOf(
            "I always feel ill at" to "at", "The whole team got ill from" to "from", "Kids who are ill should" to "should",
        )
        for ((text, next) in meant) assertNull(revision(text, next), text)
        // With the pairs off they are left as typed, and not weighed like the others.
        val off = ready { it.copy(apostrophePairs = false) }
        for ((text, next) in meant) assertNull(revision(text, next, on = off), text)
        // A word of no pair is weighed as a slip of any other word.
        assertEquals("home", revised("I just got hone from", "from"))
    }

    @Test
    fun `with the pairs off nothing changes`() {
        val off = ready { it.copy(apostrophePairs = false) }
        assertNull(revision("Hello, were going", "going", on = off))
        assertNotEquals("we're", strip("Hello, ", "were", on = off).first().text.toString())
    }

    @Test
    fun `until the table is read the ten words are left as typed, and Space acts as before the pairs`() {
        // Nothing has started the reading: no `warm` ran.
        val unread = LatinLanguageProvider(ShippedHost(prefs))
        assertFalse(unread.apostropheTablesStarted)
        assertNull(revision("Hello, were going", "going", on = unread), "the pairs are not waited for")
        assertNotEquals("we're", strip("Hello, ", "were", on = unread).first().text.toString())
        assertNull(revision("Kids who are ill should", "should", on = unread), "nor weighed like any other word")
        assertEquals("can't", taken("Hey there, ", "cant", on = unread), "Space's restoration, as before")
        assertFalse(unread.apostropheTablesStarted, "and none of that starts the reading")
        // Once it is read, the pairs decide the ten words.
        runBlocking { unread.readApostropheTables().join() }
        assertEquals("we're", revised("Hello, were going", "going", on = unread))
        assertNull(revision("Kids who are ill should", "should", on = unread))
        assertEquals("can't", typedAtSpace("Hey there, ", "cant", on = unread))
        assertNull(typedAtSpace("As is his ", "wont", on = unread))
    }

    @Test
    fun `warm starts reading the table, and preload does not`() {
        val loaded = LatinLanguageProvider(ShippedHost(prefs))
        // All the spell checker asks for, which has no use for it.
        runBlocking { loaded.preload(Subtype.DEFAULT) }
        assertFalse(loaded.apostropheTablesStarted)
        runBlocking { loaded.warm(Subtype.DEFAULT, forTyping = true) }
        assertTrue(loaded.apostropheTablesStarted)
        runBlocking { loaded.readApostropheTables().join() }
        assertEquals("we're", revised("Hello, were going", "going", on = loaded))
        // Not with the pairs off, nor in another language.
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply { tuning = tuning.copy(apostrophePairs = false) }
        runBlocking { off.warm(Subtype.DEFAULT, forTyping = true) }
        assertFalse(off.apostropheTablesStarted)
        val german = LatinLanguageProvider(ShippedHost(prefs))
        val subtype = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        runBlocking { german.warm(subtype, forTyping = true) }
        assertFalse(german.apostropheTablesStarted)
    }

    @Test
    fun `with a number, a symbol or a word never counted next, the word before must lead by more`() {
        // "I know its" leads by 2.0, enough for `its` before a word counted beside it and too little for any other.
        assertEquals("it's", revised("I know its late", "late"))
        assertNull(revision("I know its zzyzxqk", "zzyzxqk"))
        assertNull(revision("Its 172", "172"))
        // Where the word before speaks loud enough on its own, neither stops the revision.
        assertEquals("we're", revised("Hello, were 2", "2"), "a greeting's clause start leads by 2.7")
        assertEquals("we're", revised("Hello, were zzyzxqk", "zzyzxqk"))
        // `your` always waits for a word it was counted beside.
        assertNull(revision("Hi, your 2", "2"))
        assertNull(revision("If your 2", "2"))
        assertEquals("you're", revised("Hi Sam, your invited", "invited"))
    }

    @Test
    fun `a reading that failed is tried again`() {
        val shipped = ShippedHost(prefs)
        var failing = true
        val flaky = object : LatinLanguageProvider.Host by shipped {
            override fun openAsset(path: String): InputStream =
                if (failing && "apostrophes" in path) throw IOException("not now") else shipped.openAsset(path)
        }
        val provider = LatinLanguageProvider(flaky)
        runBlocking { provider.readApostropheTables().join() }
        assertNull(revision("Hello, were going", "going", on = provider), "nothing read")
        assertFalse(provider.apostropheTablesStarted, "and nothing kept of the failed reading")
        failing = false
        runBlocking {
            provider.warm(Subtype.DEFAULT, forTyping = true)
            provider.readApostropheTables().join()
        }
        assertEquals("we're", revised("Hello, were going", "going", on = provider), "read at the next try")
    }

    @Test
    fun `a word of another language set up is left alone`() {
        val bilingual = ShippedHost(prefs).apply {
            subtypes = listOf(Subtype.DEFAULT, Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE")))
        }
        val both = ready(bilingual)
        // Set back: the other tests read it.
        val was = prefs.suggestion.multilingualTyping.get()
        runBlocking { prefs.suggestion.multilingualTyping.set(true) }
        try {
            // German writes `hell`, "bright", in lower case: with German set up beside English, it is left as typed.
            assertNull(revision("Hi Maria, hell be", "be", on = both))
            assertEquals("we're", revised("Hello, were going", "going", on = both), "a word German does not write")
            assertEquals("he'll", revised("Hi Maria, hell be", "be"), "English alone")
        } finally {
            runBlocking { prefs.suggestion.multilingualTyping.set(was) }
        }
        assertEquals("he'll", revised("Hi Maria, hell be", "be", on = both), "multilingual typing off")
    }

    @Test
    fun `a line break reads as a sentence start`() {
        // The sentences counted are one line each. Read as the space it is, a line break would leave "Thanks" as the
        // word before, and the subject of `were` (a lead of -3.6); read as the end of a sentence, as Android capitalises
        // after one, the clause start speaks for `we're` (4.2), as after "Thanks.". The cost: a line break inside a
        // sentence, as in a list or a wrapped paste, reads as a sentence start too.
        assertEquals("we're", revised("Thanks\nwere on", "on"))
        assertNull(revision("Thanks were on", "on"), "without the line break")
        assertEquals("we're", revised("Thanks. were on", "on"))
    }

    @Test
    fun `at Space the strip leads with the contraction where the words before favour it, and Space keeps the word`() {
        val were = strip("Hello, ", "were")
        assertEquals("we're", were.first().text.toString())
        assertNull(were.firstOrNull { it.isEligibleForAutoCommit }, "nothing is taken at Space")
        assertEquals("We're", first("", "Were"))
        assertEquals("it's", first("Hey, ", "its"))
        // Where they do not, the word typed leads, `it's` behind it: the restoration used to put it first.
        val its = strip("The bakery kept ", "its").map { it.text.toString() }
        assertEquals("its", its.first())
        assertEquals(its.indexOf("its") + 1, its.indexOf("it's"))
        assertNotEquals("we're", first("I wish we ", "were"))
        assertNotEquals("won't", first("As is his ", "wont"), "rule 3: no contraction leads after `his`")
    }

    @Test
    fun `Space puts back the apostrophe of the three words hardly anybody means`() {
        assertEquals("can't", typedAtSpace("I ", "cant"))
        assertEquals("won't", typedAtSpace("It ", "wont"))
        assertEquals("Let's", typedAtSpace("", "Lets"))
        assertEquals("let's", typedAtSpace("Hey ", "lets"))
        for ((before, word) in listOf(
            "They are " to "wont", "He was " to "wont", "As is his " to "wont", "The gutter needs a " to "cant",
        )) {
            assertNull(typedAtSpace(before, word), before + word)
        }
        // Somebody lets somebody do something: only where a sentence starts is it plain before the next word.
        for (before in listOf(
            "She never ", "my dad ", "my brother ", "someone ", "the guy ", "it is slow but ", "and it ", "The app, ",
        )) {
            assertNull(typedAtSpace(before, "lets"), before)
        }
        // The other seven wait for the next word, which they cannot do without.
        for ((before, word) in listOf(
            "Hey, " to "its", "Hello, " to "were", "Hi Sam, " to "your", "Hi Dad, " to "well", "I think " to "ill",
            "I was so " to "ill", "she was so " to "ill", "old and " to "ill", "sick and " to "ill", "He was very " to "ill",
        )) {
            assertNull(typedAtSpace(before, word), before + word)
        }
        assertEquals("I'll", revised("I think ill go", "go"))
        assertEquals("let's", revised("ok so lets go", "go"))
        assertNull(revision("my dad lets me", "me"))
        assertTrue(typedStrip("", "Lets").single { it.isEligibleForAutoCommit }.notAtFullStop)
        assertFalse(typedStrip("I ", "cant").single { it.isEligibleForAutoCommit }.notAtFullStop)
    }

    @Test
    fun `a field for addresses gets no apostrophe`() {
        val shipped = ShippedHost(prefs)
        val on = ready(shipped)
        assertEquals("can't", typedAtSpace("I ", "cant", on))
        shipped.addressField = true
        for ((before, word) in listOf("I " to "cant", "" to "lets", "it " to "wont")) {
            assertNull(typedAtSpace(before, word, on), before + word)
        }
        assertNull(revision("Hello, were going", "going", on = on))
    }

    /** The strip once [word] is typed letter by letter after [prefix]. */
    private fun typedStrip(
        prefix: String,
        word: String,
        on: LatinLanguageProvider = provider,
    ): List<SuggestionCandidate> {
        TouchTrace.forget()
        for (letter in word) TouchTrace.commit(letter.toString())
        return strip(prefix, word, on).also { TouchTrace.forget() }
    }

    private fun typedAtSpace(prefix: String, word: String, on: LatinLanguageProvider = provider): String? =
        typedStrip(prefix, word, on).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    @Test
    fun `Space leaves can't and won't to the pairs once their table is read`() {
        assertNull(taken("Hey there, ", "cant"))
        assertNull(taken("Cats are ", "wont"), "\"cats are wont to nap\"")
        assertEquals("can't", first("Hey there, ", "cant"), "offered first instead")
        assertEquals("can't", revised("Hey there, cant talk", "talk"))
        assertNull(revision("Cats are wont to", "to"))
        // The other restorations stay as they were.
        assertEquals("don't", taken("I ", "dont"))
    }

    @Test
    fun `were before groups waits for a question subject or a predicate`() {
        for (text in listOf("Were both dogs", "Were both parents", "Were all three", "Were all four",
            "Hi were both dogs", "And were all the", "They were both tired", "They left and were all going")) {
            assertNull(revision(text, text.substringAfterLast(' ')), text)
        }
        assertEquals("we're", revised("Hi were both tired", "tired"))
        assertEquals("we're", revised("And were all going", "going"))
        assertEquals("We're", revised("Were both nervous", "nervous"))
    }
}
