package dev.patrickgold.florisboard.ime.nlp.latin

import dev.patrickgold.florisboard.app.FlorisPreferenceModel
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.UserDictionaryEntry
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.jetpref.datastore.jetprefDataStoreOf
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnglishSpellingTest {
    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)
    private val provider by lazy { LatinLanguageProvider(ShippedHost(prefs)) }

    @BeforeTest
    fun setKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun resetKeys() = KeyProximityInfo.reset()

    private fun fixes(word: String, vararg before: String, count: Int = 5) = runBlocking {
        provider.spellingFixesFor(word, Subtype.DEFAULT, before.asList(), count)
    }

    @Test
    fun aMissingSpaceOrSeveralSlipsCanBeOneSuggestion() {
        for ((word, expected) in listOf(
            "alot" to "a lot", "afterall" to "after all", "govement" to "government",
            "transferd" to "transferred", "greatful" to "grateful", "Alot" to "A lot", "ALOT" to "A LOT",
        )) {
            val options = fixes(word).orEmpty()
            assertEquals(expected, options.firstOrNull(), word)
            assertEquals(options, options.distinctBy { it.lowercase() }, word)
            assertEquals(listOf(expected), fixes(word, count = 1), word)
        }
        assertEquals(emptyList(), fixes("alot", count = 0))
        assertNull(fixes("great", count = 0))
    }

    @Test
    fun keepTheOriginalCaseAndApostropheOnAContraction() {
        for ((word, expected) in listOf(
            "cant've" to "can't've", "wont've" to "won't've", "shed've" to "she'd've",
            "couldn’tve" to "couldn’t’ve", "Wouldntve" to "Wouldn't've", "I’dve" to "I’d’ve",
            "yall" to "y'all", "maam" to "ma'am", "therere" to "there're", "howd" to "how'd",
        )) {
            assertEquals(expected, fixes(word)?.firstOrNull(), word)
            assertNull(fixes(expected), expected)
        }
        for (word in listOf("cant", "wont", "were", "well", "its", "shell", "g'day", "’tis", "'em", "'twas")) {
            assertNull(fixes(word), word)
        }
    }

    @Test
    fun spellingStillWorksWithoutTheKeyLayout() {
        KeyProximityInfo.reset()
        assertEquals("a lot", fixes("alot")?.firstOrNull())
        assertEquals("lot", fixes("olt", "a")?.firstOrNull())
        assertEquals("York", fixes("tork", "New")?.firstOrNull())
        assertEquals("after all", fixes("afterall")?.firstOrNull())
    }

    @Test
    fun aCloseMatchDoesNotHideALikelySecondChoice() {
        for (layout in listOf(true, false)) {
            if (!layout) KeyProximityInfo.reset()
            assertEquals(emptyList(), fixes("bankrupy", count = 0))
            assertEquals(listOf("bankrupt"), fixes("bankrupy", count = 1))
            assertEquals(listOf("bankrupt", "bankruptcy"), fixes("bankrupy", count = 2))
            assertEquals(listOf("Bankrupt", "Bankruptcy"), fixes("Bankrupy"))
            assertEquals(listOf("BANKRUPT", "BANKRUPTCY"), fixes("BANKRUPY"))
            assertEquals("doesn’t", fixes("dsn’t", count = 3)?.last())
            assertNull(fixes("bankruptcy"))
        }
    }

    @Test
    fun widerSearchKeepsEarlierChoicesInOrderAndHonorsTheLimit() {
        val near = fixes("calery", count = 2).orEmpty()
        assertEquals(setOf("celery", "Valery"), near.toSet())
        assertEquals(near.take(1), fixes("calery", count = 1))
        assertEquals(near + "gallery", fixes("calery", count = 3))
        assertEquals(near + "gallery", fixes("calery")?.take(3))
        assertTrue("basketball" in fixes("baskball").orEmpty())
        assertEquals("definitely", fixes("definetly")?.firstOrNull())
        assertTrue(fixes("Titsl").orEmpty().none(OffensiveWords::neverOffered))
    }

    @Test
    fun aStrongContextCanOutrankTheTableWithoutRemovingItsAnswer() {
        assertEquals("old", fixes("olt")?.firstOrNull())
        assertEquals(listOf("lot", "old"), fixes("olt", "a", count = 2))
        assertEquals("York", fixes("tork", "New", count = 1)?.single())
        assertEquals("than", fixes("thn", "better")?.firstOrNull())
        assertEquals("gifts", fixes("gifst", "got")?.firstOrNull())
        assertEquals("Press", fixes("Prss")?.firstOrNull())
    }

    @Test
    fun skipAnEmptyUnderlineForAnUnfamiliarName() {
        for (count in listOf(0, 1, 5)) {
            assertNull(fixes("Chinnici", "Hi,", count = count))
            assertNull(fixes("chinnici", "Happy", "birthday", count = count))
            assertNull(fixes("chinnici", "My", "name", "is", count = count))
            assertNull(fixes("Ndirangu", "My", "cousin", count = count))
            assertEquals(emptyList(), fixes("Chinnici", count = count))
            assertEquals(emptyList(), fixes("chinnici", "I", "said", "hi", count = count))
            assertEquals(emptyList(), fixes("chinnici", "My", "cousin", count = count))
            assertEquals(emptyList(), fixes("ibwteed", "Hey", count = count))
        }
    }

    @Test
    fun checkBothPartsOfANameBeforeUnderliningIt() {
        for (count in listOf(0, 3)) {
            for (name in listOf("Min-gyu", "Jin-im", "Seo-jun", "Hsi-men", "Nami-san")) {
                assertNull(fixes(name, count = count), name)
            }
            assertTrue(fixes("pre-wrok", count = count) != null)
        }
    }

    @Test
    fun aGreetingStillAllowsCorrectionsToNamesAndOrdinaryWords() {
        for ((word, answer) in listOf("Micahel" to "Michael", "wrold" to "world", "recieve" to "receive")) {
            assertEquals(listOf(answer), fixes(word, "Hello", count = 1), word)
            assertEquals(emptyList(), fixes(word, "Hello", count = 0), word)
        }
    }

    @Test
    fun automaticCapitalsAndAutomaticCorrectionHaveSeparateSwitches() = runBlocking {
        val capitalize = prefs.correction.autoCapitalization
        val correct = prefs.suggestion.autoCorrect
        val oldCaps = capitalize.get()
        val oldCorrect = correct.get()
        try {
            capitalize.set(false)
            correct.set(false)
            assertEquals("i'd've", fixes("idve")?.firstOrNull())
            assertEquals("I'd've", fixes("Idve")?.firstOrNull())
            assertEquals("a lot", fixes("alot")?.firstOrNull())
        } finally {
            correct.set(oldCorrect)
            capitalize.set(oldCaps)
        }
    }

    @Test
    fun leaveOtherLanguagesAndSavedWordsAlone() {
        val host = object : LatinLanguageProvider.Host by ShippedHost(prefs) {
            override fun userDictionary() = object : LatinLanguageProvider.UserWords {
                override fun load() = Unit
                override val version = 1
                override fun allFor(locale: FlorisLocale) = listOf(UserDictionaryEntry(0, "alot", 200, null, null))
            }
        }
        val own = LatinLanguageProvider(host)
        assertNull(runBlocking { own.spellingFixesFor("alot", Subtype.DEFAULT, emptyList(), 5) })
        assertNull(fixes("habe", "und", "ich"))
        assertNull(fixes("Neve", "I", "met"))
        assertFalse("a lot" in fixes("alot", "`").orEmpty())
        val german = Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))
        val options = runBlocking { provider.spellingFixesFor("acuh", german, listOf("Das", "ist"), 5) }
        assertTrue("auch" in options.orEmpty())
    }
}
