package dev.patrickgold.florisboard.ime.nlp.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnglishTypingCorrectionsTest {
    @Test
    fun missingMarksInCombinedContractionsKeepAllTheLetters() {
        for ((typed, expected) in listOf(
            "couldntve" to "couldn't've", "couldnt've" to "couldn't've", "couldn'tve" to "couldn't've",
            "Mightn'tve" to "Mightn't've", "shouldntve" to "shouldn't've", "they'dve" to "they'd've",
            "youdve" to "you'd've", "id've" to "I'd've", "i'dve" to "I'd've", "yalldve" to "y'all'd've",
            "y'all'dve" to "y'all'd've", "y'allve" to "y'all've", "yall're" to "y'all're",
        )) {
            assertEquals(expected, EnglishTypingCorrections.correctionFor(typed, "en", true), typed)
            assertEquals(typed.filter(Char::isLetter).lowercase(), expected.filter(Char::isLetter).lowercase())
            assertNull(EnglishTypingCorrections.correctionFor(expected, "en", true), expected)
            assertNull(EnglishTypingCorrections.correctionFor(typed, "de", true), typed)
        }
        assertEquals("i'd've", EnglishTypingCorrections.correctionFor("idve", "en", false))
        assertTrue(Contractions.waitForApostrophe("We mightn", "mightn", "might"))
        assertFalse(Contractions.waitForApostrophe("We might", "might", "might"))
        for (word in listOf("COULDNTVE", "might've", "should've", "y'all", "I'd", "he'd", "they've", "youdVe")) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true), word)
        }
    }

    @Test
    fun offerContractionsAcrossAnExtraSpaceOrWrongMarkOnlyForATap() {
        for ((typed, wanted) in mapOf(
            "don;t" to "don't", "You,re" to "you're", "we 're" to "we're", "can' t" to "can't",
            "didn't,t" to "didn't", "i;ve" to "i've", "they' ll" to "they'll", "he 's" to "he's",
        )) {
            assertEquals(wanted, Contractions.offerForBreak(typed), typed)
            assertNull(EnglishTypingCorrections.correctionFor(typed, "en", true), typed)
            val text = "Try $typed"
            val boundary = text.indexOfLast { !it.isLetter() } + 1
            assertEquals(4, Contractions.startOfSlip(text, boundary), typed)
        }
        assertEquals(4, Contractions.startOfSlip("Try we’ re", 8))
        for (typed in listOf("we re", "i m", "do,nt", "we, re", "it,she", "YOU;RE", "id.D", "it;S")) {
            assertNull(Contractions.offerForBreak(typed), typed)
        }
        for (text in listOf(
            "say 'don' t", "say 'no we' re", "a@we;re", "foo_don,t", "abc/don;t", "#they,ve",
            "I, me", "can,too", "i  'm", "you;read", "don' tell", "we; re", "3can,t", "run `let we;re",
        )) {
            val boundary = text.indexOfLast { !it.isLetter() } + 1
            assertEquals(boundary, Contractions.startOfSlip(text, boundary), text)
        }
    }

    @Test
    fun repairRepeatedContractionEndingsAndLateApostrophes() {
        for ((typed, expected) in mapOf(
            "dont't" to "don't", "Don't't" to "Don't", "don''t" to "don't", "dont'" to "don't",
            "theyre're" to "they're", "we're're" to "we're", "you''ll" to "you'll", "isnt't" to "isn't",
            "im'm" to "I'm", "i''m" to "I'm", "youve've" to "you've",
        )) {
            assertEquals(expected, EnglishTypingCorrections.correctionFor(typed, "en", true), typed)
            assertNull(EnglishTypingCorrections.correctionFor(typed, "fr", true), typed)
        }
        for (word in listOf(
            "don't'", "we'll", "I'd've", "dogs'", "its'", "well'", "ill'", "sayin'", "James's", "ID'd", "DON''T",
        )) assertNull(EnglishTypingCorrections.correctionFor(word, "en", true), word)
    }

    @Test
    fun onlyExtendTheComposingWordForAnExactContractionSlip() {
        assertEquals(2, Contractions.startOfSlip("I don''t", 7))
        assertEquals(2, Contractions.startOfSlip("I don’’t", 7))
        assertEquals(0, Contractions.startOfSlip("Youre'", 6))
        assertEquals(0, Contractions.startOfSlip("we''d", 4))
        assertEquals(4, Contractions.startOfSlip("go''d", 4))
        for (text in listOf(
            "say 'dont'", "say ‘please dont’", "he said 'theyre'", "my friends'", "we don't'", "a dogs'",
            "foo_dont'", "example.com/dont'", "sayin'", "its'", "ID'",
        )) assertEquals(text.length, Contractions.startOfSlip(text, text.length), text)
        assertTrue(Contractions.waitForApostrophe("I don't think theyre", "theyre", "they're"))
        assertFalse(Contractions.waitForApostrophe("say 'dont", "dont", "don't"))
        assertFalse(Contractions.waitForApostrophe("He said ‘please dont", "dont", "don’t"))
        assertFalse(Contractions.waitForApostrophe("Go to london", "london", "London"))
    }

    @Test
    fun `frequent typos and missing apostrophes have a clear correction`() {
        for ((typed, expected) in mapOf(
            "teh" to "the", "Thsi" to "This", "recieve" to "receive",
            "dont" to "don't", "Youre" to "You're", "doesnt" to "doesn't",
            "im" to "I'm", "ive" to "I've", "couldnt" to "couldn't",
        )) {
            assertEquals(expected, EnglishTypingCorrections.correctionFor(typed, "en", true), typed)
        }
    }

    @Test
    fun `ambiguous words and intentional casing are not silently rewritten`() {
        for (word in listOf(
            "its", "were", "well", "ill", "hell", "shell", "shed", "wed", "cant", "wont", "lets",
            "form", "from", "IM", "IVE", "TEH", "iPhone", "tEh", "Samsung", "don't", "teh123",
        )) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true), word)
        }
    }

    @Test
    fun `English corrections do not change other languages`() {
        for (language in listOf("fr", "de", "id", "ms", "it", "pl")) {
            assertNull(EnglishTypingCorrections.correctionFor("im", language, true), language)
            assertNull(EnglishTypingCorrections.correctionFor("teh", language, true), language)
        }
    }

    @Test
    fun `turning off capitalization still permits spelling correction`() {
        assertEquals("i'm", EnglishTypingCorrections.correctionFor("im", "en", false))
        assertEquals("i've", EnglishTypingCorrections.correctionFor("ive", "EN", false))
        assertEquals("Don't", EnglishTypingCorrections.correctionFor("Dont", "en", false))
    }

    // ── The bundled misspelling table (v3) ───────────────────────────────────────────────────────────

    @Test
    fun `the table is read line by line, its header and broken lines skipped`() {
        val text = listOf(
            "# Common English misspellings, and the word(s) autocorrect puts in their place.",
            "#   License: CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/",
            "abbout\tabout",
            "alot\ta lot",
            "febuary\tFebruary",
            "Adress\taddress",
            "carmel\tcaramel\tlower",
            "no tab on this line",
            "\tno misspelling",
            "no correction\t",
            "no correction either\t\tlower",
            "",
        ).joinToString("\n")
        assertEquals(
            mapOf(
                "abbout" to "about", "alot" to "a lot", "febuary" to "February", "adress" to "address",
                "carmel" to "caramel",
            ),
            SourceTables.corrections(text),
        )
        assertEquals(setOf("carmel"), SourceTables.lowerCaseOnly(text))
        assertEquals(emptyMap(), SourceTables.corrections(""))
    }

    @Test
    fun `a misspelling that is also a name is answered only in lower case`() {
        val merged = EnglishTypingCorrections.withTable(mapOf("carmel" to "caramel", "abbout" to "about"))
        val names = setOf("carmel")
        assertEquals("caramel", EnglishTypingCorrections.correctionFor("carmel", "en", true, merged, names))
        assertNull(EnglishTypingCorrections.correctionFor("Carmel", "en", true, merged, names))
        assertEquals("About", EnglishTypingCorrections.correctionFor("Abbout", "en", true, merged, names))
    }

    @Test
    fun `the hand-picked entries win over the table`() {
        val merged = EnglishTypingCorrections.withTable(
            mapOf("teh" to "ten", "dont" to "do not", "abbout" to "about"),
        )
        assertEquals("the", EnglishTypingCorrections.correctionFor("teh", "en", true, merged))
        assertEquals("don't", EnglishTypingCorrections.correctionFor("dont", "en", true, merged))
        assertEquals("about", EnglishTypingCorrections.correctionFor("abbout", "en", true, merged))
        // Without the table, only the hand-picked entries apply.
        assertNull(EnglishTypingCorrections.correctionFor("abbout", "en", true))
    }

    @Test
    fun `table entries follow the rules the hand-picked ones do`() {
        val merged = EnglishTypingCorrections.withTable(
            mapOf("febuary" to "February", "alot" to "a lot", "abbout" to "about"),
        )
        assertEquals("February", EnglishTypingCorrections.correctionFor("febuary", "en", true, merged))
        assertEquals("February", EnglishTypingCorrections.correctionFor("Febuary", "en", false, merged))
        assertEquals("A lot", EnglishTypingCorrections.correctionFor("Alot", "en", true, merged))
        assertEquals("a lot", EnglishTypingCorrections.correctionFor("alot", "en", false, merged))
        for (word in listOf("ABBOUT", "aBBout", "abbout1")) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true, merged), word)
        }
        for (language in listOf("fr", "de", "nl")) {
            assertNull(EnglishTypingCorrections.correctionFor("abbout", language, true, merged), language)
        }
    }

    /**
     * The shipped table against the shipped word list. The generator guarantees both halves, but only for
     * the word list it was run against: regenerating one file and not the other could let the table rewrite
     * a word the keyboard knows, or rewrite a misspelling into a word it does not.
     */
    @Test
    fun `the shipped table agrees with the shipped word list`() {
        // As the list spells them: [EvalKeyboard.readDict] reads English in lower case, and a correction keeps a name's capital.
        val words = EvalKeyboard.parseDict(EvalKeyboard.dictFile("en.json").readText()).keys
        val lowerWords = words.mapTo(HashSet()) { it.lowercase() }
        val text = EvalKeyboard.dictFile("en_corrections.txt").readText()
        assertTrue("CC BY-SA 4.0" in text && "CC BY-SA 3.0" in text, "the header must carry both licences")
        val table = SourceTables.corrections(text)
        assertTrue(table.size > 10_000, "only ${table.size} entries")
        for ((typed, correction) in table) {
            assertFalse(typed in lowerWords, "$typed is a word in en.json")
            for (part in correction.split(' ')) {
                assertTrue(part in words, "$typed -> $correction: $part is not in en.json")
            }
        }
        val merged = EnglishTypingCorrections.withTable(table)
        for (word in listOf("its", "were", "well", "ill", "hell", "shell", "shed", "wed", "cant", "wont", "lets")) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true, merged), word)
        }
        // What EnglishAutocorrectTest relies on: a fix for a misspelling that also begins a word of the list,
        // and one for a misspelling that begins none.
        assertEquals("with", EnglishTypingCorrections.correctionFor("witho", "en", true, merged))
        assertTrue("without" in words)
        assertEquals("occurred", EnglishTypingCorrections.correctionFor("occured", "en", true, merged))
        assertTrue(lowerWords.none { it.startsWith("occured") })
        // Names and brands are left alone, and so are words cut short of a word other than their fix, which
        // completion is for. Where the fix is the completion, the table and completion agree.
        for (word in listOf("segway", "gir", "abandone")) {
            assertNull(EnglishTypingCorrections.correctionFor(word, "en", true, merged), word)
        }
        // A misspelling the corpus also writes as a name is corrected only in lower case (keyboards phase 4a), and
        // every such mark is on a misspelling of the table.
        val names = SourceTables.lowerCaseOnly(text)
        assertTrue("carmel" in names && "cleary" in names, "the name marks are missing")
        assertTrue(names.all { it in table }, "a mark on a misspelling the table does not hold")
        assertEquals("caramel", EnglishTypingCorrections.correctionFor("carmel", "en", true, merged, names))
        assertNull(EnglishTypingCorrections.correctionFor("Cleary", "en", true, merged, names))
        assertEquals("always", EnglishTypingCorrections.correctionFor("alway", "en", true, merged))
        // A misspelling that one source fixes in several ways is left out, whatever the other source says.
        assertNull(EnglishTypingCorrections.correctionFor("alse", "en", true, merged))
    }
}
