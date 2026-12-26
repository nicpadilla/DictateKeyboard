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
import dev.patrickgold.florisboard.ime.nlp.UndoneCorrections
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Slips in swear words, slurs and coarse words, typed into the shipping provider on the shipped word list: which are
 * put right and which only bring a swear word up in the strip ([OffensiveTypos]), and that nobody who typed or meant
 * another word gets one of these.
 */
class OffensiveTyposTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() {
        KeyProximityInfo.reset()
        TouchTrace.forget()
    }

    /** Taps [typed], each letter in the middle of its key but for the one at [slip], which lands near another key. */
    private fun tap(typed: String, slip: Pair<Int, Char>?) {
        TouchTrace.reset()
        typed.lowercase().forEachIndexed { at, letter ->
            val key = EvalKeyboard.centres[letter]
            val meant = slip?.takeIf { it.first == at }?.let { EvalKeyboard.centres.getValue(it.second) }
            if (key == null) {
                TouchTrace.markPendingExact()
            } else {
                val toward = if (meant == null) 0f else 0.45f
                TouchTrace.pendingTap(
                    key.first + toward * ((meant ?: key).first - key.first),
                    key.second + toward * ((meant ?: key).second - key.second),
                )
            }
            TouchTrace.commit(typed[at].toString())
        }
    }

    /** The strip for the last word of [text], which begins at [start]. */
    private fun strip(
        text: String,
        slip: Pair<Int, Char>? = null,
        on: LatinLanguageProvider = provider,
        start: Int = text.lastIndexOf(' ') + 1,
    ): List<SuggestionCandidate> {
        tap(text.substring(start), slip)
        val composing = EditorRange(start, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { on.suggest(Subtype.DEFAULT, content, on.maxCandidates, true, isPrivateSession = false) }
    }

    private fun words(strip: List<SuggestionCandidate>): List<String> = strip.map { it.text.toString() }

    /** What Space writes for the last word of [text], or null where it stays. */
    private fun atSpace(text: String, slip: Pair<Int, Char>? = null, on: LatinLanguageProvider = provider): String? =
        strip(text, slip, on).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    /** What [text], whose last word stayed at its space, has there once [next] is typed after it, or null. */
    private fun revised(text: String, next: String, slip: Pair<Int, Char>?): String? {
        val start = text.lastIndexOf(' ') + 1
        tap(text.substring(start), slip)
        TouchTrace.wordEnded()
        for (letter in next) {
            val key = EvalKeyboard.centres.getValue(letter)
            TouchTrace.pendingTap(key.first, key.second)
            TouchTrace.commit(letter.toString())
        }
        val whole = "$text $next"
        val composing = EditorRange(text.length + 1, whole.length)
        val content = EditorContent(whole, 0, EditorRange.cursor(whole.length), composing, composing)
        return runBlocking { provider.revisionBefore(Subtype.DEFAULT, content) }?.revised
    }

    /** What the spell checker has for [word] after "What the". */
    private fun fixes(word: String): List<String> =
        runBlocking { provider.spellingFixesFor(word, Subtype.DEFAULT, listOf("What", "the"), 5) }.orEmpty()

    private fun isOffensive(text: String): Boolean = text.split(' ').any(OffensiveWords::neverWritten)

    /** The words of the strip for [text] that the keyboard never brings up by itself, but for the word typed. */
    private fun broughtUp(text: String, slip: Pair<Int, Char>? = null, start: Int = text.lastIndexOf(' ') + 1) =
        words(strip(text, slip, start = start))
            .filter { OffensiveWords.neverOffered(it) && !it.equals(text.substring(start), ignoreCase = true) }

    // ── What is put right ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a clear slip is put right`() {
        for ((typed, slip, meant) in listOf(
            Triple("What the fuvk", 2 to 'c', "fuck"), Triple("Oh shjt", 2 to 'i', "shit"),
            Triple("Son of a bitvh", 3 to 'c', "bitch"), Triple("You are an assjole", 3 to 'h', "asshole"),
            Triple("What a load of crao", 3 to 'p', "crap"), Triple("He is a bastsrd", 4 to 'a', "bastard"),
            Triple("My nigfa", 3 to 'g', "nigga"), Triple("He called me a faggor", 5 to 't', "faggot"),
            Triple("What a cocksuckwr", 8 to 'e', "cocksucker"),
            Triple("Every motherfuckim", 11 to 'n', "motherfuckin"),
            // Two letters the wrong way round, and one that is missing.
            Triple("That is fuckign", null, "fucking"), Triple("What a pile of bulshit", null, "bullshit"),
        )) {
            assertEquals(meant, atSpace(typed, slip), typed)
        }
        assertEquals("Fuck", atSpace("Fuvk"), "at the start of a sentence")
        assertEquals("FUCK", atSpace("WHAT THE FUVK"))
    }

    @Test
    fun `less has to speak for it where the words before ask for it`() {
        for ((text, slip) in listOf(
            "Holy shti" to null, "Holy ahit" to (0 to 's'), "holy sjit" to (1 to 'h'), "a piece of ahit" to (0 to 's'),
            "you are full of shti" to null,
        )) {
            assertEquals("shit", atSpace(text, slip), text)
        }
        // Elsewhere the letters may begin another word, and there the odds alone decide.
        assertNull(atSpace("the shti"))
        assertNull(atSpace("a piece of paoer", 3 to 'p')?.takeIf(::isOffensive))
        for (text in listOf("holy shirt", "holy ship", "holy shot", "a piece of shot", "holy sheet")) {
            assertNull(atSpace(text), text)
        }
    }

    @Test
    fun `the words that have a frequency only here are offensive and not in the list`() {
        val listed = EvalKeyboard.readDict("en.json").keys
        for (word in OffensiveTypos.UNLISTED.keys) {
            assertTrue(OffensiveWords.neverWritten(word), word)
            assertFalse(word in listed, word)
        }
    }

    // ── What stays ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an ordinary word stays, whatever stands around it and wherever its taps land`() {
        for ((typed, slip) in listOf(
            "What the duck" to (0 to 'f'), "Holy shut" to (2 to 'i'), "Oh shot" to (2 to 'i'),
            "I want to have sec" to (2 to 'x'), "wait a sec" to (2 to 'x'), "You count" to null,
            "That little ship" to (3 to 't'), "My bigger" to (0 to 'n'), "I suck his cook" to (2 to 'c'),
            "Lick my puss" to null, "Son of a beach" to null, "Suck my dock" to (1 to 'i'), "Piece of sheet" to null,
            "You are a whole" to null, "What a crop" to null, "Grab her tots" to (1 to 'i'), "You pick" to null,
            "What the luck" to null, "He is a dock" to (1 to 'i'), "Go suck a duck" to (0 to 'd'),
        )) {
            assertFalse(isOffensive(atSpace(typed, slip).orEmpty()), "$typed: ${atSpace(typed, slip)}")
            assertFalse(isOffensive(revised(typed, "you", slip).orEmpty()), "$typed, revised")
        }
        assertEquals("like", atSpace("I kike", 0 to 'l'))
    }

    @Test
    fun `a slip an ordinary word may stand for does not become one`() {
        for (typed in listOf(
            // clock or cock, focus, pension, sexual, dish, bitch or batch, tits or toys, can't.
            "The clck", "The main focu", "My pensi", "About sexu", "A dsih", "A new bztch", "Some tigs", "I cnt",
            "He fids", "We shpt", "Look at the skut", "They hsot", "A nigget", "The nogger", "A spkc", "The gopk",
            // Two slips away: sick, count, are, click, sink, hooked, that.
            "I am dcik", "I cunr", "You arsw", "The ckck", "I wsnk", "I am hooket", "I like titd",
            // For a slur one slip away is enough: regarded.
            "He is reyarded",
        )) {
            assertFalse(isOffensive(atSpace(typed).orEmpty()), "$typed: ${atSpace(typed)}")
            assertFalse(isOffensive(revised(typed, "you", null).orEmpty()), "$typed, revised")
        }
    }

    @Test
    fun `a spelling that is meant stays, and none of these words becomes another`() {
        for (word in listOf(
            "fuk", "fck", "fcuk", "sh1t", "f*ck", "biatch", "azz", "phuck", "fuuuck", "shiiit", "frick", "friggin",
            "effing", "feck", "shite", "wtf", "fruck", "fvck", "btch", "fcking", "sht", "beyotch",
            "nigga", "fuckin", "shitty", "bitchin", "ass", "arse", "whore",
        )) {
            for (before in listOf("What the ", "You ", "This is ")) assertNull(atSpace(before + word), before + word)
        }
    }

    @Test
    fun `one with another word in its place stays, as a joke or a spelling that is meant`() {
        for (word in listOf(
            "motherducker", "motherduckers", "motherducking", "motherduckin", "motherbucker", "motherpucker",
            "bullshirt", "bullhit", "bullsnit", "bullsnot", "horseshirt", "clusterduck",
            "ducker", "butchy", "ruckin", "birchy", "motherfudger",
            "clusterfuk", "horsesht", "bullshiz", "bullshet", "motherfuckas", "mothafucker", "mothafucking", "asswhole",
        )) {
            for (before in listOf("What the ", "You ", "")) {
                assertFalse(isOffensive(atSpace(before + word).orEmpty()), "$before$word: ${atSpace(before + word)}")
            }
            assertTrue(fixes(word).none(OffensiveWords::neverOffered), "$word: ${fixes(word)}")
        }
        // The same slip where it leaves no word.
        assertEquals("motherfucker", atSpace("You motherfuvker"))
        assertEquals("bullshit", atSpace("What a bullshjt"))
    }

    @Test
    fun `names, handles, code and what was written before stay`() {
        for (text in listOf("I met Fuvk", "Thanks @fuvk", "See #fuvk", "then run `fuvk", "My fuvk is not your fuvk")) {
            assertNull(atSpace(text), text)
        }
        for (text in listOf("Read u/fuvk", "Look at site.com/fuvk", "Open ?q=fuvk", "It is in C:\\fuvk")) {
            val strip = strip(text, start = text.length - "fuvk".length)
            assertTrue(strip.none { it.isEligibleForAutoCommit }, "$text: ${words(strip)}")
        }
        // Another language, a kind of page, a name and a town, each one slip from one of these.
        for (text in listOf(
            "Ankara sehit", "Written in jsps", "Ask shittu", "Der ficker", "Tennis in Bastad", "Oh vagona", "Oh pyssy",
        )) {
            assertNull(atSpace(text), text)
        }
    }

    // ── The strip ──────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a swear word close to what was typed stands last of the first three, and only a tap writes it`() {
        for ((text, slip, meant) in listOf(
            Triple("Oh shkt", null, "shit"), Triple("What a whire", 2 to 'o', "whore"),
            Triple("You cumt", 2 to 'n', "cunt"), Triple("My vock", 0 to 'c', "cock"),
            Triple("Suck my dixk", 2 to 'c', "dick"), Triple("You alut", 0 to 's', "slut"),
            Triple("Nice titd", 3 to 's', "tits"),
            Triple("A new bztch", 1 to 'i', "bitch"), Triple("What a ywat", 0 to 't', "twat"),
            Triple("A wabk", 2 to 'n', "wank"), Triple("The whoree", 5 to 's', "whores"),
        )) {
            val strip = strip(text, slip)
            assertEquals(2, words(strip).indexOf(meant), "$text: ${words(strip)}")
            assertFalse(strip[2].isEligibleForAutoCommit, text)
            assertFalse(isOffensive(atSpace(text, slip).orEmpty()), text)
            assertFalse(isOffensive(revised(text, "you", slip).orEmpty()), "$text, revised")
        }
        assertEquals("Shit", words(strip("Shkt"))[2], "at the start of a sentence")
        assertEquals("SHIT", words(strip("WHAT THE SHKT"))[2])
        assertTrue(broughtUp("OH SHKT").isEmpty(), "two short abbreviations")
        assertTrue(broughtUp("In the shKt").isEmpty(), "mixed capitals")
    }

    @Test
    fun `a close typo needs a tap at every strength unless a name already starts that way`() {
        val original = prefs.correction.autoCorrectStrength.get()
        try {
            for (strength in AutoCorrectStrength.entries) {
                runBlocking { prefs.correction.autoCorrectStrength.set(strength) }
                val candidate = strip("Oh shkt").single { it.text == "shit" }
                assertFalse(candidate.isEligibleForAutoCommit, strength.name)
            }
        } finally {
            runBlocking { prefs.correction.autoCorrectStrength.set(original) }
        }
        for (name in listOf("Shkt", "Shkton")) {
            val host = ShippedHost(prefs)
            host.learned.promote(name, entryId = 0, locale = "en")
            val strip = strip("Oh shkt", on = LatinLanguageProvider(host))
            assertFalse("shit" in words(strip), name)
        }
    }

    @Test
    fun `where Space writes another word, that one stays in front of it`() {
        for ((text, written, other) in listOf(
            Triple("I love bith", "both", "bitch"), Triple("At the dixk", "disk", "dick"),
        )) {
            val strip = strip(text, 2 to 'o')
            assertEquals(written, strip[1].text.toString().takeIf { strip[1].isEligibleForAutoCommit }, text)
            assertEquals(other, strip[2].text.toString(), text)
        }
    }

    @Test
    fun `a word that was typed brings none up`() {
        for (text in listOf(
            "What the duck", "Oh shut", "You count", "A good cook", "Tell me where", "Such a slit", "In a suit",
            "Oh shot", "That ship", "On the dock", "I am sick", "He was a whole", "Some tits", "The dike", "My sock",
            "A clock", "Grab her tots", "Son of a beach", "The pitch", "She puts", "A can't", "The cut", "He pissed",
            // Names and a word of the user's other language stay as they are, and so do these.
            "I met Dicl", "Ask Shkt", "Ask shittu", "Der ficker", "Ankara sehit",
        )) {
            for (slip in listOf(null, 1 to 'i', 2 to 'i', 2 to 'c')) {
                if (slip != null && slip.first >= text.length - text.lastIndexOf(' ') - 1) continue
                assertEquals(emptyList(), broughtUp(text, slip), "$text $slip")
            }
        }
    }

    @Test
    fun `nor does a spelling that is meant, a joke, a tag, code or another language`() {
        for (word in listOf(
            "fuk", "fck", "fcuk", "biatch", "azz", "phuck", "fuuuck", "shiiit", "frick", "friggin", "feck", "wtf",
            "fruck", "fvck", "btch", "fcking", "sht", "beyotch", "sh1t", "motherducker", "bullshirt", "bullhit",
            "horseshirt", "ducker", "clusterfuk", "horsesht",
        )) {
            assertEquals(emptyList(), broughtUp("What the $word"), word)
        }
        for (text in listOf("Thanks @shkt", "See #shkt", "then run `shkt", "Ich habe das shkt")) {
            assertEquals(emptyList(), broughtUp(text, start = text.length - "shkt".length), text)
        }
    }

    @Test
    fun `a slur or a porn word that leaves a doubt is not offered`() {
        for (text in listOf("The nigget", "A spkc", "The gopk", "The nogger", "Watch pirn", "Some porb", "A dilfo")) {
            assertEquals(emptyList(), broughtUp(text), text)
        }
    }

    @Test
    fun `no beginning of one brings one up`() {
        for (word in OffensiveWords.NEVER_OFFERED) {
            for (length in 1 until word.length) {
                val typed = word.take(length)
                val offered = words(strip("You $typed")).filter { it != typed && OffensiveWords.neverOffered(it) }
                assertEquals(emptyList(), offered, typed)
            }
        }
    }

    @Test
    fun `a clear slip is marked once no longer word begins like that`() {
        val fix = strip("What the fuvk").single { it.isEligibleForAutoCommit }
        assertEquals("fuck", fix.text.toString())
        assertFalse(fix.mayStillGrow)
    }

    @Test
    fun `on the way to an ordinary word the strip shows none`() {
        for (word in listOf(
            "shtick", "fickle", "cuckoo", "biochemistry", "fuchsia", "shirt", "shift", "sexual", "country", "pension", "sultan", "titan", "cocktail", "dictionary", "discuss",
            "whoever", "situation", "bitter", "Cynthia",
        )) {
            for (length in 1 until word.length) {
                for (slip in listOf(null, length - 1 to 't', length - 1 to 'c')) {
                    val offered = words(strip("The ${word.take(length)}", slip)).filter { it != word.take(length) }
                    assertTrue(offered.none(OffensiveWords::neverOffered), "${word.take(length)}: $offered")
                }
            }
        }
    }

    @Test
    fun `with autocorrect off it is offered and not written`() {
        runBlocking { prefs.suggestion.autoCorrect.set(false) }
        try {
            assertTrue("fuck" in words(strip("What the fuvk")))
            assertNull(atSpace("What the fuvk"))
            assertEquals("shit", words(strip("Oh shkt"))[2])
        } finally {
            runBlocking { prefs.suggestion.autoCorrect.set(true) }
        }
    }

    @Test
    fun `what was taken back stays`() {
        val undone = UndoneCorrections()
        val host = object : LatinLanguageProvider.Host by ShippedHost(prefs) {
            override suspend fun tookBack(lang: String, typed: String) = undone.tookBack(lang, typed, withStored = true)
        }
        val on = LatinLanguageProvider(host)
        assertEquals("fuck", atSpace("What the fuvk", on = on))
        undone.note("en", "fuvk", "fuck", learningAllowed = true)
        assertNull(atSpace("What the fuvk", on = on))
    }

    @Test
    fun `the spell checker offers it for the clear slips`() {
        assertEquals("fuck", fixes("fuvk").first())
        for (word in listOf("focu", "tigs", "clck", "fcuk", "aankers", "fuc", "bitc", "shkt", "whire", "dixk")) {
            assertTrue(fixes(word).none(OffensiveWords::neverOffered), "$word: ${fixes(word)}")
        }
        // The ordinary fixes have these, too.
        for ((typed, meant) in listOf("crao" to "crap", "peniz" to "penis")) {
            assertEquals(listOf(meant), fixes(typed).filter { it == meant }, typed)
        }
    }
}
