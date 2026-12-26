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
import dev.patrickgold.florisboard.ime.dictionary.UserDictionaryEntry
import dev.patrickgold.florisboard.ime.editor.EditorContent
import dev.patrickgold.florisboard.ime.editor.EditorRange
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordOrigin
import dev.patrickgold.florisboard.ime.nlp.mayTakeAtMark
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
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
 * The protection rules (keyboards project, phase 4a): what Space must leave as it was typed, on the shipped
 * word list and tables, and the pronoun's capital on a correction. `DevSetReplayTest` measures what they are worth
 * on the development cases, on correct text and on noisy taps.
 */
class ProtectionRulesTest {

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    private val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))

    // Without a keyboard no key would be beside another, and most slips would look like none.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    /** What the strip offers after [prefix] for [word], typed without taps. */
    private fun suggestions(
        prefix: String,
        word: String,
        subtype: Subtype = Subtype.DEFAULT,
    ): List<SuggestionCandidate> {
        val text = prefix + word
        val composing = EditorRange(prefix.length, text.length)
        val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
        return runBlocking { provider.suggest(subtype, content, provider.maxCandidates, true, true) }
    }

    /** What Space would take after [prefix] for [word]. */
    private fun taken(prefix: String, word: String, subtype: Subtype = Subtype.DEFAULT): String? =
        suggestions(prefix, word, subtype).firstOrNull { it.isEligibleForAutoCommit }?.text?.toString()

    /** What a mark typed right after [word] would take: `NlpManager.getAutoCommitCandidate` at [mark]. */
    private fun takenAt(mark: Char, prefix: String, word: String, subtype: Subtype = Subtype.DEFAULT): String? =
        suggestions(prefix, word, subtype).firstOrNull { it.isEligibleForAutoCommit }
            ?.takeIf { mayTakeAtMark(it, word, mark) }?.text?.toString()

    // ── Rule 1: tokens written that way on purpose ─────────────────────────────────────────────────────

    @Test
    fun `a handle, a hashtag, capitals, mixed case, digits and inner marks are tokens`() {
        assertTrue(LatinLanguageProvider.isProtectedToken("dana", "Can you ping @"))
        assertTrue(LatinLanguageProvider.isProtectedToken("monday", "#"))
        assertTrue(LatinLanguageProvider.isProtectedToken("JSON", "The API returns "))
        assertTrue(LatinLanguageProvider.isProtectedToken("iOS", "It runs on "))
        assertTrue(LatinLanguageProvider.isProtectedToken("GitHub", "It is on "))
        assertTrue(LatinLanguageProvider.isProtectedToken("mp3", "Play the "))
        assertTrue(LatinLanguageProvider.isProtectedToken("package.json", "Edit "))
        assertFalse(LatinLanguageProvider.isProtectedToken("dana", "Can you ping "))
        assertFalse(LatinLanguageProvider.isProtectedToken("don't", "I "), "an apostrophe belongs to the word")
        assertFalse(LatinLanguageProvider.isProtectedToken("Monday", "See you on "), "a capital alone is no token")
        assertFalse(LatinLanguageProvider.isProtectedToken("किताब", "मेरी "), "a vowel sign belongs to the word")
    }

    @Test
    fun `what goes on behind a mark inside a token is a part of it`() {
        for ((before, word) in listOf(
            "you f*" to "cking", "what the f**" to "ck", "the [P]" to "rivate", "(R)" to "eports", "r&" to "b",
            "a movie(" to "s", "Liebe Kolleg*" to "innen", "a$" to "ap",
        )) {
            assertTrue(LatinLanguageProvider.isProtectedToken(word, before), before + word)
        }
        for ((before, word) in listOf(
            "it is *" to "really", "(" to "maybe", "a) " to "milk", "1)" to "milk", "yes," to "teh", "and/" to "ro",
            "" to "teh", "well-" to "knwon", "*" to "teh",
        )) {
            assertFalse(LatinLanguageProvider.isProtectedToken(word, before), before + word)
        }
        assertNull(taken("the BJP said f*", "ggot"))
        assertNull(taken("the [P]", "rivate"))
        assertEquals("the", taken("it is *", "teh"))
    }

    @Test
    fun `in other languages a word with a zero-width non-joiner, and one in capitals, are tokens too`() {
        // Persian `می‌خواهم` and Urdu `ذمہ‌داری` hold their parts apart with U+200C: no rule corrects them at Space.
        assertTrue(LatinLanguageProvider.isProtectedToken("می‌خواهم", ""))
        assertTrue(LatinLanguageProvider.isProtectedToken("ذمہ‌داری", ""))
        // German umlaut restoration leaves a word typed in capitals as it is, as it does a hashtag.
        assertEquals("für", taken("Ich danke dir ", "fur", german))
        assertNull(taken("Ich danke dir ", "FUR", german))
        assertNull(taken("Ich danke dir #", "fur", german))
    }

    @Test
    fun `nothing changes a handle at Space, and the strip still offers it`() {
        // The dictionary spells Dana with a capital, and phase 2's preview wrote `@Dana`.
        assertNull(taken("Can you ping @", "dana"))
        assertTrue(suggestions("Can you ping @", "dana").any { it.text.toString() == "Dana" })
        assertEquals("Dana", taken("Can you ping ", "dana"), "the same word as a name is still capitalised")
    }

    // ── Rules 2, 5 and 6: a capitalised word in mid-sentence ─────────────────────────────────────────────

    @Test
    fun `a sentence starts where Android capitalises`() {
        assertTrue(LatinLanguageProvider.startsSentence(""))
        assertTrue(LatinLanguageProvider.startsSentence("It rained. "))
        assertTrue(LatinLanguageProvider.startsSentence("Done!\n"))
        assertFalse(LatinLanguageProvider.startsSentence("I asked "))
        assertFalse(LatinLanguageProvider.startsSentence("I asked"), "no space, no new word")
        // Opening quotes and brackets before the word, closing ones after the mark.
        assertTrue(LatinLanguageProvider.startsSentence("\""))
        assertTrue(LatinLanguageProvider.startsSentence("She said. \""))
        assertTrue(LatinLanguageProvider.startsSentence("\"Stop!\" "))
        assertTrue(LatinLanguageProvider.startsSentence("(It was late.) "))
        assertTrue(LatinLanguageProvider.startsSentence("I agree. ("))
        assertFalse(LatinLanguageProvider.startsSentence("He asked, '"))
        // A dot inside the word before: an abbreviation.
        assertFalse(LatinLanguageProvider.startsSentence("We moved to the U.S. "))
    }

    @Test
    fun `a title's full stop does not start a sentence`() {
        assertFalse(LatinLanguageProvider.startsSentence("Our new manager is Ms. "))
        assertFalse(LatinLanguageProvider.startsSentence("Please send it to Dr. "))
        assertTrue(LatinLanguageProvider.startsSentence("We met Mrs. Smith. "), "only the title's own stop")
        // As written and as a whole word.
        assertTrue(LatinLanguageProvider.startsSentence("Due on the 1st. "))
        assertTrue(LatinLanguageProvider.startsSentence("Latency was 200 ms. "))
    }

    @Test
    fun `a colon, an emoji or an emoticon may start a sentence for the name rules`() {
        for (before in listOf("Note: ", "Great news 🎉 ", "Love it ❤️ ", "Thanks :) ")) {
            assertTrue(LatinLanguageProvider.startsSentence(before, orMaybe = true), before)
            assertFalse(LatinLanguageProvider.startsSentence(before), before)
        }
        assertFalse(LatinLanguageProvider.startsSentence("At 10:", orMaybe = true), "no space, no sentence")
        assertFalse(LatinLanguageProvider.startsSentence("Ask Ms. ", orMaybe = true))
    }

    @Test
    fun `after a comma or dots people go on as if a sentence began`() {
        for (before in listOf("", "It rained. ", "Note: ", "Haha, ", "ok... ", "well.. ", "wait… ", "late; ")) {
            assertTrue(LatinLanguageProvider.startsClause(before), before)
        }
        for (before in listOf("I asked ", "Haha,", "1,", "Ask Ms. ", "in the U.S. ", "at 5 ")) {
            assertFalse(LatinLanguageProvider.startsClause(before), before)
        }
    }

    @Test
    fun `an item of a list begins no sentence`() {
        for (before in listOf("- ", "2. ", "Buy:\n", "Buy:\n2. ", "Milk\n", "- 2 eggs\n")) {
            assertFalse(LatinLanguageProvider.startsClause(before), before)
        }
        for (before in listOf("Milk\n\n", "Thanks!\n", "Hi Tom,\n", "We need milk today\n")) {
            assertTrue(LatinLanguageProvider.startsClause(before), before)
        }
    }

    @Test
    fun `the misspelling table leaves a name in mid-sentence to the corrector`() {
        assertEquals("because", taken("I left ", "becuase"))
        assertEquals("Because", taken("", "Becuase"), "at a sentence start a capital is the sentence's")
        assertEquals("Because", taken("Note: ", "Becuase"), "and a sentence may start after a colon")
        assertEquals("Because", taken("She said. \"", "Becuase"), "or after a quote")
        assertEquals("Because", taken("Great news 🎉 ", "Becuase"), "or after an emoji")
        assertEquals("Because", taken("I asked ", "Becuase"), "nobody is called anything like it")
        assertNull(taken("I asked ", "Simeone"), "one letter from `someone`, and a name all the same")
    }

    @Test
    fun `a misspelling that is also a name is fixed only in lower case`() {
        // A key the table took back from phase 2's name filter, marked `lower`.
        assertEquals("caramel", taken("I love salted ", "carmel"))
        assertNull(taken("We drove to ", "Carmel"))
        assertNull(taken("", "Carmel"), "at a sentence start too")
        assertEquals("clearly", taken("It was ", "cleary"))
    }

    @Test
    fun `a capitalised misspelling in mid-sentence is fixed when its fix keeps the capital`() {
        assertEquals("Wednesday", taken("See you on ", "Wendsday"))
        assertEquals("Australia", taken("We moved to ", "Austrailia"))
        assertEquals("Portuguese", taken("She speaks ", "Portugese"))
        assertEquals("London", taken("He lives in ", "Lomdon"))
    }

    @Test
    fun `a name that is a slip of an ordinary word elsewhere stays where its capital is its own`() {
        for (name in listOf("Neve", "Cristian", "Cornel", "Fynn", "Vanesa", "Seren", "Remi")) {
            assertNull(taken("I had lunch with ", name), name)
        }
        assertEquals("never", taken("I ", "neve"))
    }

    @Test
    fun keepTheShortInstallCommandLowercase() {
        assertNull(provider.standaloneCapitalization("i", "Try npm ", Subtype.DEFAULT))
        assertNull(provider.standaloneCapitalization("i", "pnpm ", Subtype.DEFAULT))
        assertEquals("I", provider.standaloneCapitalization("i", "After npm, ", Subtype.DEFAULT))
        assertEquals("I", provider.standaloneCapitalization("i", "npm\n", Subtype.DEFAULT))
    }

    @Test
    fun keepFirstNamesAfterAGreetingAndOfferTheAlternative() {
        for ((before, word, alternative) in listOf(
            Triple("Hi, ", "carlie", "Charlie"),
            Triple("Happy birthday ", "zaid", "said"),
            Triple("My name is ", "nichola", "Nicholas"),
            Triple("Hello ", "timo", "time"),
        )) {
            val strip = suggestions(before, word)
            assertFalse(strip.any { it.isEligibleForAutoCommit }, before + word)
            assertEquals(listOf(word, alternative), strip.take(2).map { it.text.toString() }, before + word)
        }
    }

    @Test
    fun nameCuesKeepOrdinarySpellingAndKeySlipsWorking() {
        assertEquals("time", taken("Thanks for the ", "timo"))
        assertEquals("time", taken("I said hi ", "timo"))
        assertEquals("time", taken("Hi. ", "timo"))
        assertEquals("close", taken("Hey, ", "cloe"))
        assertEquals("world", taken("Hello ", "wrold"))
        assertEquals("William", taken("Hi ", "wiliam"))
        assertEquals("Michael", taken("Hi ", "Micahel"))
    }

    @Test
    fun `no rule turns a name in mid-sentence into another word`() {
        // The corrector read `Whistlers` as `Whistles`, the apostrophe rule `Fergusons` as `Ferguson's`.
        assertNull(taken("He drank six shots at ", "Whistlers"))
        assertNull(taken("The ", "Fergusons"))
        assertNull(taken("Ms. ", "Rafuse"))
        // A contraction is no name: its apostrophe is still restored.
        assertEquals("I'm", taken("Ironic, although ", "Im"))
        assertEquals("What's", taken("He asked, '", "Whats"))
        assertEquals("Don't", taken("I said \"", "Dont"))
    }

    // ── The pronoun's capital on the corrector's lead ───────────────────────────────────────────────────

    @Test
    fun `a corrected I contraction keeps the pronoun's capital`() {
        // A near-key slip of `i'll`: the corrector leads with the dictionary's lower-case `i'll`.
        assertEquals("I'll", taken("Okay sure, ", "i'lk"))
        assertTrue(suggestions("Okay sure, ", "i'lk").none { it.text.toString() == "i'll" }, "nor in the strip")
        // Only while auto-capitalisation is on, as for the table's `im`. Set back: the other tests read it.
        val was = prefs.correction.autoCapitalization.get()
        runBlocking { prefs.correction.autoCapitalization.set(false) }
        try {
            assertEquals("i'll", taken("Okay sure, ", "i'lk"))
        } finally {
            runBlocking { prefs.correction.autoCapitalization.set(was) }
        }
    }

    @Test
    fun `a name typed with its capital is no slip of the common word its letters make`() {
        assertNull(taken("The terrorist group ", "Boko"))
        assertNull(taken("input into ", "Horus"))
        // At the start of a sentence neither, though every word has a capital there.
        assertNull(taken("", "Horus"))
        assertEquals("just", taken("I ", "juts"))
    }

    // ── Rules 3 and 4: the apostrophe restoration ──────────────────────────────────────────────────────

    @Test
    fun `nothing becomes the possessive of a letter`() {
        for (word in listOf("bs", "xs", "ts")) assertNotEquals(word.first() + "'s", taken("this is ", word), word)
    }

    @Test
    fun `no contraction after an article or a possessive`() {
        assertNull(taken("As is his ", "wont"))
        assertNull(taken("As was her ", "wont"))
        assertTrue(suggestions("As is his ", "wont").any { it.text.toString() == "won't" }, "still offered")
        // Only of a word that is one as typed, and not an `'s`: "her" is also the one spoken to.
        assertEquals("you're", taken("Tell her ", "youre"))
        assertEquals("what's", taken("Ask her ", "whats"))
    }

    @Test
    fun `when's is restored as what's and how's are`() {
        assertEquals("When's", taken("", "Whens"))
        assertEquals("when's", taken("So ", "whens"))
    }

    @Test
    fun missingMarksInQuestionsKeepTheirEndings() {
        for ((typed, fixed) in mapOf(
            "Wherell" to "Where'll", "Whend" to "When'd", "Whenre" to "When're", "Whyve" to "Why've",
            "Whyll" to "Why'll", "Whichll" to "Which'll",
        )) {
            assertEquals(fixed, taken("", typed))
            assertNull(taken("See #", typed.lowercase()))
            assertNull(taken("Try `", typed.lowercase()))
        }
        for ((typed, offered) in mapOf(
            "whereve" to "where've", "whenve" to "when've", "whore" to "who're",
            "whove" to "whoever", "howve" to "however", "whatve" to "whatever",
        )) {
            val strip = suggestions("So ", typed).take(3)
            assertTrue(strip.any { it.text.toString() == offered && !it.isEligibleForAutoCommit }, typed)
        }
        assertNull(taken("What a ", "whore"))
    }

    @Test
    fun `questions get an apostrophe and plurals in familiar phrases keep their s`() {
        for ((before, word) in listOf(
            "The " to "hows", "The " to "whats", "The " to "whens", "The whens and " to "wheres",
            "The hows and " to "whys", "We use the 5 " to "whys", "The whys, " to "whens",
            "No ifs " to "ands", "No ifs, " to "ands", "She whispered sweet " to "nothings",
            "A group of thirty " to "somethings", "They are twenty-" to "somethings",
        )) {
            assertNull(taken(before, word), before + word)
        }
        assertTrue(suggestions("The ", "hows").any { it.text.toString() == "how's" })
        assertEquals("Why's", taken("", "Whys"))
        assertEquals("why's", taken("So ", "whys"))
        assertEquals("how's", taken("Tell her ", "hows"))
        assertEquals("who's", taken("The ", "whos"))
        assertEquals("what's", taken("Tell me ", "whats"))
        assertEquals("nothing's", taken("That was sweet, ", "nothings"))
        assertEquals("Nothing's", taken("Sweet. ", "Nothings"))
        assertEquals("Something's", taken("He turned twenty. ", "Somethings"))
        assertEquals("Something's", taken("Thirty\n", "Somethings"))
    }

    @Test
    fun `no possessive out of a word that is one as typed`() {
        assertNull(taken("Treats like ", "apples"))
        assertEquals("Mondays", taken("Note: ", "mondays"), "the plural keeps its capital")
        assertEquals("governments", taken("The new ", "goverments"), "nor is one with a slip in it a possessive")
        // A contraction is restored as before, even where its bare form is listed.
        assertEquals("that's", taken("I think ", "thats"))
        assertEquals("what's", taken("So ", "whats"))
        assertEquals("someone's", taken("I think ", "someones"))
    }

    @Test
    fun `a plural the list leaves out stays as typed`() {
        // The list holds `chrome's`, `tesla's` and `citadel's` but not the plurals, so nothing weighed against the
        // possessive.
        for ((prefix, plural) in listOf(
            "Two old " to "chromes", "I like " to "teslas", "Two " to "citadels",
        )) {
            assertNull(taken(prefix, plural), plural)
        }
        assertTrue(suggestions("I like ", "teslas").any { it.text.toString().equals("tesla's", ignoreCase = true) })
        // Words without a plural `s` are a possessive that lost its apostrophe.
        assertEquals("women's", taken("The ", "womens"))
        assertEquals("tonight's", taken("What is ", "tonights"))
        assertEquals("today's", taken("What is ", "todays"))
        // And the typed word is in the strip, to be long-pressed and learned.
        assertTrue(suggestions("I like ", "teslas").any { it.text.toString() == "teslas" })
        // Three letters are no plural, though the list holds `ea's`.
        assertEquals("was", taken("The room ", "eas"))
        assertNull(taken("", "Tis"), "Tis the season")
    }

    @Test
    fun `an s behind a noun without a plural in the list is no slip`() {
        for (plural in listOf("yellowtails", "utilizations", "tapiocas", "arrogances")) {
            assertNull(taken("Two ", plural), plural)
        }
    }

    @Test
    fun `a long dictionary word stays even beside a common spelling`() {
        for ((before, word, alternative) in listOf(
            Triple("To ", "categorise", "categories"),
            Triple("To ", "accessorise", "accessories"),
            Triple("A ", "repercussion", "repercussions"),
            Triple("They get ", "backstabbed", "backstabber"),
            Triple("It uses ", "initializers", "initializes"),
            Triple("I am ", "refocussing", "refocusing"),
            Triple("He is ", "tachycardic", "tachycardia"),
        )) {
            val strip = suggestions(before, word)
            assertFalse(strip.any { it.isEligibleForAutoCommit }, word)
            assertTrue(strip.any { it.text.toString() == alternative }, "$word still offers $alternative")
        }
        for ((before, word) in listOf(
            "Many " to "continuums", "High " to "framerates", "One " to "microgram",
            "A useful " to "devtool", "There are " to "uncountably", "She " to "shapeshifted",
        )) {
            assertNull(taken(before, word), word)
        }
    }

    @Test
    fun `a familiar ending alone does not make a word`() {
        for ((before, word, meant) in listOf(
            Triple("The ", "corespondent", "correspondent"),
            Triple("Those ", "satisfyed", "satisfied"),
            Triple("We are ", "readiing", "reading"),
            Triple("The ", "carmelized", "caramelized"),
            Triple("My ", "housewifes", "housewives"),
            Triple("The ", "chairmans", "chairman's"),
            Triple("We are ", "naking", "making"),
        )) {
            assertEquals(meant, taken(before, word), word)
        }
    }

    @Test
    fun `a slip in a plural is not read as one in the possessive`() {
        for ((typed, meant) in listOf(
            "ntaions" to "nations", "presidnets" to "presidents", "studnets" to "students",
        )) {
            assertEquals(meant, taken("They are ", typed), typed)
        }
    }

    @Test
    fun `an abbreviation of two or three letters stays where nothing speaks for a word`() {
        for ((prefix, typed) in listOf(
            "Hand me the " to "gn", "I sent it to " to "zy", "Look at the " to "ums", "Look at the " to "gfl",
            "I sent it to " to "xof",
        )) {
            assertNull(taken(prefix, typed), typed)
        }
    }

    @Test
    fun `an s where the plural is spelled another way lost its apostrophe`() {
        for ((prefix, typed, meant) in listOf(
            Triple("My ", "daddys", "daddy's"), Triple("The ", "partys", "party's"), Triple("My ", "familys", "family's"),
            Triple("The ", "companys", "company's"), Triple("That ", "womans", "woman's"), Triple("My ", "wifes", "wife's"),
            Triple("The ", "childs", "child's"),
        )) {
            assertEquals(meant, taken(prefix, typed), typed)
        }
        // `times` and `fans` are no plurals of these, so the words are not read as slips of them.
        for ((prefix, typed) in listOf("At " to "tims", "With " to "dans")) assertNull(taken(prefix, typed), typed)
    }

    @Test
    fun `a rare apostrophe form is only offered, and a contraction is still taken`() {
        assertNull(taken("Put ", "dor"))
        assertNull(taken("A ", "lil"))
        assertEquals("don't", taken("I ", "dont"))
        assertEquals("I'm", taken("Now ", "im"))
        assertEquals("they've", taken("And ", "theyve"))
        assertEquals("o'clock", taken("At five ", "oclock"))
        assertEquals("y'all", taken("How are ", "yall"))
        assertEquals("don'ts", taken("The dos and ", "donts"))
        assertEquals("O'Hare", taken("We landed at ", "ohare"))
        assertEquals("O'Brien", taken("Ask ", "obrien"))
    }

    @Test
    fun `words the list before held are not changed into commoner ones`() {
        for ((prefix, word) in listOf(
            "My " to "grandad", "My " to "aunty", "Well " to "welp", "The " to "radii", "Two local " to "minima",
            "A " to "notional", "The " to "lessee", "They were " to "marginalised", "He moved to " to "Derbyshire", "They face " to "relegation",
        )) {
            assertNull(taken(prefix, word), word)
        }
        assertEquals("COVID", taken("She caught ", "covid"), "but for its capitals")
    }

    @Test
    fun `no slur is offered for a slip`() {
        val slurs = setOf("nigger", "niggers", "nigga", "niggas", "faggot", "faggots", "fag", "fags", "kike", "spic")
        for ((prefix, typed) in listOf(
            "The " to "nigger", "We need a " to "nigger", "A " to "nigge", "" to "nigg", "You " to "faggo", "A " to "fag",
        )) {
            val offered = suggestions(prefix, typed).map { it.text.toString().lowercase() }.filter { it != typed }
            assertTrue(offered.none { it in slurs }, "$typed: $offered")
        }
        assertEquals("bigger", taken("The ", "nigger"))
    }

    // ── Words the list lacks and people mean ─────────────────────────────────────────────────────────────

    @Test
    fun `slang, a dropped g and names the list lacks stay as typed`() {
        for ((prefix, word) in listOf(
            "I'm " to "tryna", "She's " to "finna", "Just " to "chillin", "We're " to "gettin", "A " to "lil",
            "I saw " to "Zoya", "I saw " to "zoya", "That's " to "zoya's", "She said " to "yeet", "Oh " to "heyy",
            "Goal by " to "balotelli", "In " to "nollywood",
            "Say " to "wot", "So " to "gd", "Hey " to "pple", "Oh " to "wth",
            "Yeah " to "ik", "It was so good " to "yk", "Oh " to "yh", "That is " to "bs", "Oh sorry " to "mb",
            "We use " to "htmx", "It reads " to "argv",
        )) {
            assertNull(taken(prefix, word), word)
        }
    }

    @Test
    fun `nothing is changed in a code span`() {
        for (word in listOf("befpre", "teh", "dont", "adn", "dknt", "monday", "paris")) {
            assertNull(taken("then run `", word), word)
            assertNotNull(taken("then run `make` ", word), "$word, behind it")
        }
    }

    @Test
    fun `a possessive stays, though the list holds the noun alone`() {
        assertNull(taken("I met ", "Kiran's"))
        assertNull(taken("That's ", "Landon's"))
        assertNull(taken("Her ", "fingertip's"), "nor is that of any other noun changed: the apostrophe was typed on purpose")
        assertNull(taken("They hurt the ", "business'"), "nor that of a plural")
        assertNull(taken("in the San ", "Ti's"), "with that capital it is no `it's`")
    }

    @Test
    fun `what thumbs hit by mistake more often than people mean it is still put right`() {
        for ((typed, meant) in listOf(
            "teh" to "the", "wouls" to "would", "jist" to "just", "wold" to "would",
        )) {
            assertEquals(meant, taken("They ", typed))
        }
    }

    @Test
    fun `a word a big dictionary has stays where nothing says that it is a slip`() {
        // Thumbs hit both for a commoner word more often than anybody writes them, which by itself changes nothing.
        assertNull(taken("copies of paper being ", "provably"))
        assertNull(taken("Hugs and ", "snogs"))
    }

    @Test
    fun `a misspelling that no list names is put right and underlined`() {
        for ((prefix, typed, meant) in listOf(
            Triple("I will ", "deffinately", "definitely"), Triple("Take an ", "umberella", "umbrella"),
            Triple("People ", "nowdays", "nowadays"), Triple("I was ", "rideing", "riding"),
            Triple("She goes to ", "colledge", "college"), Triple("I ", "dispise", "despise"),
            Triple("Hey, ", "goodmoring", "good morning"),
            // An `n` behind a word is the key beside the space bar.
            Triple("With my ", "friendsn", "friends"), Triple("Not ", "todayn", "today"),
            Triple("On the ", "babys", "baby's"),
        )) {
            assertEquals(meant, taken(prefix, typed), typed)
            assertNotNull(runBlocking { provider.spellingFixesFor(typed, Subtype.DEFAULT, emptyList(), 5) }, typed)
        }
        assertNull(taken("I met Cecilia ", "Colledge"), "a surname, too")
    }

    @Test
    fun `what is mostly a slip in plain English stays where the text before is none`() {
        assertEquals("wrote", taken("They ", "worte"))
        // After a word of another language, though the misspelling table has this one.
        assertNull(taken("She always says schoene ", "worte"))
        assertNull(taken("She always says ich ", "habe"))
        assertNull(taken("Schoene ", "worte"), "its capital is the sentence's")
        assertNull(taken("tryna tell u ", "jus"), "after slang and chat")
        // Neither one chat spelling nor another slip makes it another language, a name stands in any text, and the line
        // before is another one.
        for (plain in listOf("When u ", "I thimk they ", "What Zoya ", "Schoene\nThey ")) {
            assertEquals("wrote", taken(plain, "worte"), plain)
        }
    }

    @Test
    fun `a word some people mean needs more before it is changed`() {
        for ((prefix, word) in listOf("see you at my " to "hse", "I'll phone you " to "tomo")) {
            assertNull(taken(prefix, word), word)
        }
        assertEquals("have", taken("They ", "habe"), "what hardly anybody means")
        assertEquals("like", taken("I don't ", "kike"), "nor does this one stand in a message for want of proof")
    }

    @Test
    fun `a contraction the list lacks stays, of a word it holds or of a chat spelling`() {
        for ((prefix, word) in listOf(
            "When " to "u'll", "If " to "u're", "So " to "what're", "" to "Why're", "How " to "ya'll",
        )) {
            assertNull(taken(prefix, word), word)
        }
        for ((prefix, word) in listOf(
            "I think " to "Theo'll", "" to "Leo'll", "I think " to "that've", "I think " to "mum'll", "If " to "when're",
        )) {
            assertNull(taken(prefix, word), word)
        }
        // Not one letter from a contraction the list has: `your` and `the` take none of these endings.
        for ((typed, meant) in listOf(
            "your're" to "you're", "the're" to "they're", "the'll" to "they'll", "cold've" to "could've", "wee'll" to "we'll",
            "the've" to "they've",
        )) {
            assertEquals(meant, taken("I think ", typed), typed)
        }
        // Nobody means a contraction of `whst` or of a single letter that is no pronoun.
        assertEquals("what's", taken("So ", "whst's"))
        assertEquals("I'll", taken("Okay sure, ", "o'll"))
    }

    @Test
    fun `the strip still offers what a word left alone was read as`() {
        assertTrue(suggestions("I saw ", "Karyn").any { it.text.toString() == "Karen" })
        assertTrue(suggestions("Just ", "chillin").any { it.text.toString() == "chilling" })
    }

    @Test
    fun `no missed space is read into a word people mean`() {
        assertNull(taken("I'm ", "tryna"))
        assertEquals("for the", taken("Thanks ", "forthe"), "what two words typed as one still get")
    }

    @Test
    fun `the spell checker underlines no word that is left alone`() {
        fun fixes(word: String) = runBlocking { provider.spellingFixesFor(word, Subtype.DEFAULT, emptyList(), 5) }
        for (word in listOf("tryna", "Zoya", "zoya's", "Davido's", "chillin", "idk", "modulo", "bungalows")) assertNull(fixes(word), word)
        for (word in listOf("teh", "habe", "recieve", "wouls")) assertTrue(!fixes(word).isNullOrEmpty(), word)
        // It sees the words before: a name in mid-sentence, a German sentence.
        assertNull(runBlocking { provider.spellingFixesFor("Neve", Subtype.DEFAULT, listOf("I", "met"), 5) })
        assertNull(runBlocking { provider.spellingFixesFor("habe", Subtype.DEFAULT, listOf("und", "ich"), 5) })
    }

    @Test
    fun `other languages do not ask the English table`() {
        // `acuh` is Indonesian, which the English table knows; in German it is a slip.
        assertEquals("auch", taken("Das ist ", "acuh", german))
    }

    // ── A text all in capitals ───────────────────────────────────────────────────────────────────────────

    @Test
    fun `in a text all in capitals a slip is put right, in capitals`() {
        assertEquals("BIRTHDAY", taken("HAPPY ", "BIRHTDAY"))
        assertEquals("BECAUSE", taken("I LEFT EARLY ", "BECUASE"))
        assertEquals("DOESN'T", taken("SHE SAID IT ", "DOESNT"))
        assertEquals("birthday", taken("HAPPY happy ", "birhtday"), "in small letters as ever")
        val strip = suggestions("HAPPY ", "BIRHTDAY").map { it.text.toString() }
        assertTrue("BIRHTDAY" in strip, "what was typed is there to be tapped: $strip")
        assertEquals(strip.map { it.uppercase() }.distinct(), strip)
    }

    @Test
    fun `so is a slip in one long word somebody stresses, and a contraction without its apostrophe`() {
        assertEquals("ABSOLUTELY", taken("I ", "ABSOLUYELY"))
        assertEquals("BREAKING", taken("", "BREAKIGN"))
        assertEquals("BIRTHDAY", taken("it is my ", "BIRHTDAY"))
        assertEquals("DON'T", taken("I ", "DONT"))
        for ((prefix, word) in listOf(
            "it is " to "AMAZING", "published by " to "KADOKAWA", "I play " to "DELTARUNE", "it is " to "YAYYYYY",
            "send me an " to "IM", "set FOO=1; run " to "BECUASE",
        )) {
            assertNull(taken(prefix, word), prefix + word)
        }
    }

    @Test
    fun `in a text all in capitals nothing happens to a word that is right`() {
        for ((prefix, word) in listOf(
            "HAPPY " to "BIRTHDAY", "I LIVE IN " to "BERLIN", "WE SAW " to "NASA", "IM " to "TRYNA", "WE ARE " to "GONNA",
            "I MET " to "ZOYA", "WHERE IS MY " to "IPHONE",
        )) {
            assertNull(taken(prefix, word), word)
        }
    }

    @Test
    fun `in a text all in capitals a name stays, and what stands in code`() {
        for ((prefix, word) in listOf(
            "MY NAME IS " to "KINE", "MY NAME IS " to "LETT", "MY NAME IS " to "ROYER", "PLEASE CALL MR " to "NEVE",
            "MY NAME IS " to "CRISTIAN", "SELECT ID FROM " to "ACCTS", "SELECT ID FROM " to "USRS", "SELECT ID\nFROM USERS\nWHERE " to "FNAME",
            "SET THE NAME = " to "LOGN",
        )) {
            assertNull(taken(prefix, word), word)
        }
    }

    @Test
    fun `in a text all in capitals a slip needs a clearer lead`() {
        // No capital tells a name there, so a lead that would do in small letters is left to the strip.
        for ((typed, near) in listOf("COSEN" to "CHOSEN", "TULK" to "TALK", "ZETTLE" to "SETTLE")) {
            assertNull(taken("PLEASE CALL MRS ", typed), typed)
            assertTrue(suggestions("PLEASE CALL MRS ", typed).any { it.text.toString() == near }, near)
        }
        assertNull(taken("PLEASE SEND ME THE ", "COICIDE"))
        assertEquals("coincide", taken("please send me the ", "coicide"))
    }

    @Test
    fun `in a text all in capitals the user's own words stay as they are stored`() {
        fun entry(word: String, shortcut: String? = null) = UserDictionaryEntry(0, word, 200, null, shortcut)
        val stored = listOf(entry("https://meet.example.com/aBcXyZ", "meet"), entry("DE12 abCd", "iban"), entry("Zorbalski"))
        val host = object : LatinLanguageProvider.Host by ShippedHost(prefs) {
            override fun userDictionary() = object : LatinLanguageProvider.UserWords {
                override fun load() = Unit
                override val version = 1
                override fun allFor(locale: FlorisLocale) = stored
            }
        }
        val own = LatinLanguageProvider(host)
        fun strip(on: LatinLanguageProvider, prefix: String, word: String): List<SuggestionCandidate> {
            val text = prefix + word
            val composing = EditorRange(prefix.length, text.length)
            val content = EditorContent(text, 0, EditorRange.cursor(text.length), composing, composing)
            return runBlocking { on.suggest(Subtype.DEFAULT, content, on.maxCandidates, true, false) }
        }
        assertTrue(strip(own, "PLEASE JOIN ", "MEET").any { it.text.toString() == "https://meet.example.com/aBcXyZ" })
        assertTrue(strip(own, "USE THE ", "IBAN").any { it.text.toString() == "DE12 abCd" })
        // A learned word is shown, tapped and forgotten under the spelling it was learned in.
        runBlocking { repeat(2) { provider.learnTypedWord(Subtype.DEFAULT, "Davidoski", WordOrigin.TYPED, null, false, 1, true) } }
        val learned = strip(provider, "PLEASE CALL ", "DAVIDOS").single { it.isLearned }
        assertEquals("Davidoski", learned.text.toString())
        assertFalse(learned.isEligibleForAutoCommit)
    }

    @Test
    fun `capitals of its own still protect a word`() {
        // As short as an abbreviation, a tag, a code.
        assertNull(taken("on the ", "NASDA"))
        assertNull(taken("HTML CSS ", "SWTOR"))
        assertNull(taken("HAPPY #", "BIRHTDAY"))
        assertNull(taken("HAPPY ", "BIRHTDAY1"))
        assertNull(taken("ICH DANKE DIR ", "FUR", german), "and in other languages all capitals do")
    }

    // ── A word of three letters ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `two letters swapped are put right in a word of three, where a common word results`() {
        assertEquals("and", taken("Tom ", "adn"))
        assertEquals("was", taken("Then it ", "wsa"))
        assertEquals("not", taken("That is ", "nto"))
        assertEquals("had", taken("They ", "ahd"))
        // Other slips of so short a word stay as typed: too many abbreviations are one letter from a word.
        for (word in listOf("idk", "smh", "btw", "omw", "tbh", "hdr")) {
            assertNull(taken("So ", word), word)
        }
        // Not `was` and `and`: at most their own capitals.
        assertEquals("AWS", taken("So ", "aws"))
        assertEquals("NBA", taken("So ", "nba"))
    }

    @Test
    fun `a slip in a contraction is put right though a noun stands before its s`() {
        val slips = mapOf(
            "tat's" to "that's", "whst's" to "what's", "thee's" to "there's", "jt's" to "it's", "hw's" to "he's",
        )
        for ((typed, meant) in slips) assertEquals(meant, taken("I think ", typed), typed)
        assertNull(taken("I think ", "wat's"), "that is how some write it")
        assertEquals("let's", taken("And now ", "le's"))
        assertEquals("I'm", taken("I think ", "u'm"))
        // Few possessives are listed, and one is as good as the next.
        for (word in listOf("neighbour's", "colour's", "cat's", "queue's")) {
            assertNull(taken("I think the ", word), word)
        }
        assertEquals("week's", taken("I read last ", "weeks's"), "a plural takes no such ending")
    }

    @Test
    fun `a word with a curly apostrophe is the word with the straight one`() {
        for (word in listOf("we’ll", "we’re", "don’t", "dog’s", "o’clock")) {
            assertNull(taken("", word), word)
            assertNull(taken("I waited and ", word), word)
        }
        assertEquals("don’t", taken("I ", "dom’t"), "a slip is corrected, and the apostrophe stays the one typed")
        assertEquals("don't", taken("We’re sure we ", "dont"), "a curly one further back asks for none here")
    }

    @Test
    fun `keep the full contraction in the keyboard and spell checker`() {
        for (word in listOf("mightn't", "couldn't've", "mightn’t’ve", "they'd've", "y'all'd've", "o'er")) {
            assertNull(taken("I think ", word), word)
            assertNull(runBlocking { provider.spellingFixesFor(word, Subtype.DEFAULT, listOf("I", "think"), 5) }, word)
        }
        assertEquals("mightn't", taken("We ", "mightnt"))
        assertEquals("couldn’t’ve", taken("I ", "couldn’tve"))
        assertEquals("shouldn't've", taken("We ", "shouldntve"))
        assertNull(taken("I wrote `", "shouldntve"))
        assertNull(taken("The tag is #", "shouldntve"))
    }

    // ── The list's capitals ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an abbreviation thumbs hit for a common word gets no capital`() {
        // `and`, `my`, `up`, `it`, `do`: in capitals the slip would be put beyond repair.
        for (slip in listOf("amd", "ny", "ip", "jt", "dk", "irs")) {
            assertNotEquals(slip.uppercase(), taken("You ", slip), slip)
        }
    }

    @Test
    fun `names typed small get their capital, a possessive too`() {
        for (name in listOf("John", "Peter", "French", "Japan", "Tuesday")) {
            assertEquals(name, taken("I like ", name.lowercase()))
        }
        assertEquals("John's", taken("This is ", "john's"))
        for (brand in listOf("iPhone", "YouTube", "NASA", "WhatsApp", "McCarthy")) {
            assertEquals(brand, taken("I like ", brand.lowercase()))
            assertEquals(brand, taken("", brand.lowercase().replaceFirstChar { it.uppercaseChar() }))
        }
    }

    // ── Rule 7: what waits for the word's real end ───────────────────────────────────────────────────────

    @Test
    fun `at an apostrophe nothing that only adds letters is taken`() {
        // From the misspelling table (`accordin`) and from the corrector, whose lead is no completion (`anythin`).
        assertNull(takenAt('\'', "And ", "accordin"))
        assertNull(takenAt('’', "And ", "accordin"))
        assertEquals("according", taken("And ", "accordin"), "at Space it is")
        assertNull(takenAt('\'', "Just ", "anythin"))
        assertNotEquals(AutoCommitGate.Path.COMPLETION, provider.lastDecision?.path, "a finishing fix, no completion")
        assertEquals("anything", taken("Just ", "anythin"))
        // A fix that changes letters is still taken there.
        assertEquals("because", takenAt('\'', "I left ", "becuase"))
    }

    @Test
    fun `at a hyphen a completion waits but a typo can still be fixed`() {
        // `wel` is in the table, and `wel-known` is `well-known`.
        assertEquals("well", takenAt('-', "He is ", "wel"))
        assertNull(takenAt('\'', "He is ", "wel"))
        // The corrector's completion of a word cut short (`anoth` → `another`) waits for the word's end.
        val another = suggestions("Can I have ", "anoth").first { it.isEligibleForAutoCommit }
        assertEquals(AutoCommitGate.Path.COMPLETION, provider.lastDecision?.path)
        assertTrue(another.onlyAtWordEnd)
        assertFalse(mayTakeAtMark(another, "anoth", '-'))
        assertTrue(mayTakeAtMark(another, "anoth", null))
    }

    @Test
    fun keepBothPartsOfKnownCompounds() {
        assertEquals("from", taken("This is ", "rom"))
        assertNull(takenAt('-', "This is ", "rom"))
        assertNull(takenAt('-', "This is ", "fro"))
        for ((prefix, word) in listOf(
            "right-" to "hander", "left-" to "hander", "high-" to "fiving",
            "two-" to "parter", "lip-" to "synching", "cd-" to "rom",
        )) {
            assertNull(taken("This is $prefix", word), prefix + word)
        }
        assertTrue(suggestions("This is right-", "hander").any { it.text == "handler" })
        assertEquals("handler", taken("This is a ", "hander"))
        assertEquals("known", taken("This is well-", "knwon"))
        assertEquals("looking", taken("This is good-", "iooking"))
    }

    // ── At a line break ──────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a word alone on its line needs a clearer lead at a line break`() {
        // Slips Space puts right with nothing before them, some of them only just.
        val slips = mapOf(
            "eggd" to "eggs", "bananna" to "banana", "sugsr" to "sugar", "coffe" to "coffee",
            "chikcen" to "chicken", "lettce" to "lettuce", "buttr" to "butter", "riec" to "rice",
        )
        val bar = CorrectionOdds.bar(AutoCorrectStrength.BALANCED)
        for (before in listOf("Buy this:\n", "Milk\n", "- ", "2. ", "[ ] ", "Buy this:\n- ")) {
            val stays = slips.filter { (slip, word) ->
                assertEquals(word, taken(before, slip), "$before$slip")
                val isClear = provider.lastDecision!!.confidence >= bar + CorrectionOdds.LONE_WORD_LEAD
                assertEquals(word.takeIf { isClear }, takenAt('\n', before, slip), "$before$slip")
                !isClear
            }
            assertTrue(stays.isNotEmpty() && stays.size < slips.size, "$before: some stay, some do not: ${stays.keys}")
            assertEquals("the", takenAt('\n', before, "teh"), "$before: the table's are taken all the same")
        }
        // With words before it on the line, a word at its end is like any other.
        for ((slip, word) in slips) assertEquals(word, takenAt('\n', "We need more ", slip), "at the end of a line: $slip")
    }

    @Test
    fun `outside English a word alone on its line is not corrected at a line break`() {
        // Right words, and how clearly the change leads is not known there as it is in English.
        for (word in listOf("Rama", "Kalle")) {
            assertNotEquals(null, taken("", word, german), word)
            for (before in listOf("", "Hafer\n- ")) assertNull(takenAt('\n', before, word, german), "$before$word")
        }
        // At the end of a line it is a word like any other, and what is only written without its marks gets them.
        assertEquals("nicht", takenAt('\n', "Das ist ", "nciht", german))
        assertEquals("für", takenAt('\n', "", "fur", german))
    }

    @Test
    fun `a bullet, a number or a box is no word on the line`() {
        for (alone in listOf("", "\n", "- ", "2. ", "[ ] ", "• ", "Buy this:\n", "Buy this:\n- ")) {
            assertTrue(LatinLanguageProvider.isAloneOnItsLine(alone), alone)
        }
        for (after in listOf("buy ", "- buy ", "\nbuy ", "é ")) {
            assertFalse(LatinLanguageProvider.isAloneOnItsLine(after), after)
        }
    }
}
