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
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The apostrophe pairs (keyboards project): how [ApostrophePairs] reads the words around a word, the n-gram model it
 * weighs them with ([BackoffModel]), its leads against the offline check's own on a fixed sample, and the provider's
 * use of them on the shipped tables — the strip at Space, and the revision once the next word is typed.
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
        assertNull(greeting.l2)
        assertEquals("going", greeting.r1)
        assertEquals(ApostrophePairs.CLAUSE_START, context("Okay, ", "were")!!.l1)
        assertEquals(ApostrophePairs.SENTENCE_START, context("Done. ", "were")!!.l1)
        assertEquals(ApostrophePairs.SENTENCE_START, context("", "were")!!.l1)
        assertEquals(ApostrophePairs.CLAUSE_START, context("I know \u2014 ", "were")!!.l1, "after a dash")
        assertEquals(ApostrophePairs.CLAUSE_START, context("She said \"", "were")!!.l1, "after an opening quote")
        val middle = context("I wish we ", "were", " closer")!!
        assertEquals("wish", middle.l2)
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
        assertTrue(context("He said \"", "Were", " going")!!.eligible, "after an opening quote, as the offline check")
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

    @Test
    fun `were is a verb after a list of people, and before a name where a question opens`() {
        fun guarded(before: String, after: String) = ApostrophePairs.isGuarded("we're", context(before, "were", after)!!)
        assertTrue(guarded("Sami and Layla ", " trying"))
        assertTrue(guarded("a drunk German and a drunk Englishman ", " trying"))
        assertTrue(guarded("My brother and I ", " going"))
        assertTrue(ApostrophePairs.isGuarded("we're", context("", "Were", " Tom")!!))
        assertFalse(guarded("I am tired and ", " going"), "a new clause")
        assertFalse(guarded("I like Tom and Mary, ", " going"), "another clause")
        assertFalse(guarded("Hey Tom, ", " going"))
        assertFalse(ApostrophePairs.isGuarded("we're", context("", "Were", " going")!!))
        assertFalse(ApostrophePairs.isGuarded("we're", context("", "Were", " OK")!!), "capitals are no name")
        assertFalse(ApostrophePairs.isGuarded("it's", context("", "Its", " Tom")!!), "\"It's Tom\" is a sentence")
    }

    @Test
    fun `a lead is rounded to four places before it is compared`() {
        assertTrue(ApostrophePairs.exceeds(0.944651, 0.9446))
        assertFalse(ApostrophePairs.exceeds(0.944649, 0.9446), "rounds to the threshold itself")
        assertFalse(ApostrophePairs.exceeds(0.00004, 0.0), "rounds to no lead")
        assertTrue(ApostrophePairs.exceeds(0.00006, 0.0))
        // Half to even, as Python's round(): 0.03125 and 0.09375 are exact doubles, five places ending in 5.
        assertFalse(ApostrophePairs.exceeds(0.03125, 0.0312), "0.0312|5 rounds down to the even 0.0312")
        assertTrue(ApostrophePairs.exceeds(0.09375, 0.0937), "0.0937|5 rounds up to the even 0.0938")
        assertFalse(ApostrophePairs.exceeds(Double.NaN, 0.0))
    }

    // ── The n-gram model ─────────────────────────────────────────────────────────────────────────────────────────

    private val arpa = """
        # a header, passed over
        \data\
        ngram 1=5
        ngram 2=3
        ngram 3=1

        \1-grams:
        -99	<s>	-0.5
        -1.2	<unk>	-0.25
        -0.8	b	-0.3
        -0.7	a	-0.04955616
        -1.5	c

        \2-grams:
        -0.4	a b	-0.2
        -0.6	b c	-0.1
        -0.9	<s> a

        \3-grams:
        -0.15	a b c

        \end\
    """.trimIndent()

    @Test
    fun `the model backs off as ARPA defines`() {
        val model = BackoffModel.parse(arpa.toByteArray())
        assertEquals(5, model.size)
        assertEquals(3, model.pairs)
        assertEquals(1, model.triples)
        val (a, b, c) = listOf("a", "b", "c").map(model::idOf)
        val s = model.idOf("<s>")
        assertEquals(listOf(0, 1, 2, 3, 4), listOf(s, model.idOf("<unk>"), a, b, c), "places by the words' bytes")
        assertEquals(-1, model.idOf("d"))
        assertEquals(-0.15, model.lp10(c, a, b), "the 3-gram")
        assertEquals(0.0 + -0.6, model.lp10(c, b, b), "no (b b) history, so no weight, then the 2-gram")
        assertEquals(-0.2 + (-0.3 + -0.7), model.lp10(a, a, b), "the history's weight, the word before's, the 1-gram")
        assertEquals(-0.4, model.lp10(b, -1, a), "the 2-gram")
        assertEquals(-0.9, model.lp10(a, -1, s), "the 2-gram after a sentence start")
        assertEquals(-0.3 + -0.7, model.lp10(a, -1, b), "the 1-gram, with the word before's weight")
        assertEquals(-1.2, model.lp10(model.idOf("<unk>"), -1, -1))
    }

    @Test
    fun `a value reads back as the double its text is`() {
        val model = BackoffModel.parse(arpa.toByteArray())
        // The 1-gram's weight, through a back-off: (a c) is no 2-gram.
        assertEquals("-0.04955616".toDouble() + "-1.5".toDouble(), model.lp10(model.idOf("c"), -1, model.idOf("a")))
        assertEquals("-99".toDouble(), model.lp10(model.idOf("<s>"), -1, -1))
    }

    @Test
    fun `a model it cannot read whole is not read`() {
        assertFailsWith<IllegalArgumentException> { BackoffModel.parse("\\1-grams:\n-1e-05\ta\n".toByteArray()) }
        assertFailsWith<IllegalArgumentException> { BackoffModel.parse("\\1-grams:\n-0.1234567891\ta\n".toByteArray()) }
        assertTrue(BackoffModel.parse("nothing here".toByteArray()).isEmpty)
    }

    @Test
    fun `n-grams out of order are sorted, and words not in the vocabulary left out`() {
        val unsorted = "\\1-grams:\n-1\tz\n-2\ty\n\\2-grams:\n-0.5\tz y\n-0.25\ty z\n-0.75\ty x\n"
        val model = BackoffModel.parse(unsorted.toByteArray())
        val (y, z) = listOf("y", "z").map(model::idOf)
        assertEquals(listOf(0, 1), listOf(y, z), "places by the words' order")
        assertEquals(2, model.pairs, "`y x` names a word the model does not know")
        assertEquals(-0.5, model.lp10(y, -1, z))
        assertEquals(-0.25, model.lp10(z, -1, y))
    }

    // ── The leads, against the offline check's ──────────────────────────────────────────────────────────────────

    private class Sample(
        val id: String,
        val before: String,
        val word: String,
        val next: String,
        val l2: String?,
        val l1: String?,
        val r1: String?,
        val eligible: Boolean,
        val atSpace: Double,
        val withNext: Double,
    )

    /**
     * A fixed sample: one development case with its apostrophe missing and one meant as typed for each pair
     * (`benchmark/corpus/dev-apostrophe-en-US.jsonl`, the first by id, with the first of its next words), every hard
     * one, and edge cases the cases do not reach. The words around each and its sum-split leads are the offline check's
     * own, printed by its scorers (`benchmark/lm/apostrophe_check.py`: `word_context`, `WindowScorer` on
     * `windows-split.tsv`, `LMScorer` on the full Imagine AAC model, `summed`), October 15, 2026.
     */
    private val sample = listOf(
        // id, before, word, next word; then the offline check's l2, l1, r1, whether it weighs the word, and its
        // sum-split leads at Space and with the next word.
        Sample("apos-were-01", "Hello, ", "were", "going", null, "<g>", "going", true, 2.672079216779457, 6.9244723061096884),
        Sample("apos-were-10", "Tell the kids ", "were", "leaving", "the", "kids", "leaving", true, -11.33722356584082, -9.818324163376902),
        Sample("look-were-01", "", "Were", "you", null, "<s>", "you", true, 2.440641451479964, -14.290675178226973),
        Sample("look-were-02", "", "Were", "there", null, "<s>", "there", true, 2.440641451479964, -2.9547328203814684),
        Sample("look-were-06", "I asked if they ", "were", "going", "if", "they", "going", true, -15.913326477009647, -19.63474166718993),
        Sample("look-were-07", "The tickets ", "were", "sold", "the", "tickets", "sold", true, -6.259796421360985, -14.367923253393105),
        Sample("look-were-08", "The kids ", "were", "so", "the", "kids", "so", true, -11.33722356584082, -13.908397615914533),
        Sample("look-were-09", "Yesterday you said you ", "were", "done", "said", "you", "done", true, -13.543204497077053, -13.867314253244466),
        Sample("look-were-11", "I wish we ", "were", "closer", "wish", "we", "closer", true, -13.992384260676104, -12.322667109073242),
        Sample("look-were-12", "Back then my parents ", "were", "working", "my", "parents", "working", true, -11.154534190282291, -10.272849126725603),
        Sample("apos-its-01", "Hey, ", "its", "me", null, "<g>", "me", true, 3.4483558594048542, 8.850513687155958),
        Sample("look-its-01", "", "Its", "battery", null, "<s>", "battery", true, 3.051774503468832, -0.6192848961977384),
        Sample("look-its-04", "The movie was long but ", "its", "ending", "long", "but", "ending", true, 1.8716605820757408, 0.6397341944145059),
        Sample("look-its-06", "The bakery kept ", "its", "leading", "bakery", "kept", "leading", true, -3.7705388074991686, -7.377528151353819),
        Sample("look-its-07", "The city is proud of ", "its", "growing", "proud", "of", "growing", true, -4.68207191237946, -8.188154897812728),
        Sample("look-its-08", "The app improved ", "its", "loading", "app", "improved", "loading", true, -2.909394572859243, -3.1675221905731887),
        Sample("apos-your-01", "Hi Sam, ", "your", "invited", null, "<c>", "invited", true, -0.22729408359787495, 6.962794844916885),
        Sample("look-your-01", "", "Your", "order", null, "<s>", "order", true, -0.802758967023526, -11.055007490334198),
        Sample("look-your-07", "I read ", "your", "welcome", "i", "read", "welcome", true, -11.802044315688232, -7.067044306050953),
        Sample("look-your-08", "My sister loves ", "your", "running", "sister", "loves", "running", true, -5.484560369953399, -1.976055426960887),
        Sample("look-your-09", "I am sorry I missed ", "your", "going", "i", "missed", "going", true, -8.576591467723476, -0.6401303630551411),
        Sample("apos-well-01", "Hi Dad, ", "well", "be", null, "<c>", "be", true, -2.6212824164141875, 7.520288913810153),
        Sample("apos-well-03", "", "Well", "all", null, "<s>", "all", true, -3.029140949023926, 2.3663506801642393),
        Sample("look-well-01", "", "Well", "that", null, "<s>", "that", true, -3.029140949023926, -15.192325328117224),
        Sample("look-well-10", "You might as ", "well", "come", "might", "as", "come", true, -21.814880214172575, -19.116612230190324),
        Sample("look-well-11", "It could just as ", "well", "be", "just", "as", "be", true, -16.28732979612517, -16.361597285142246),
        Sample("apos-lets-01", "Hey Alex, ", "lets", "grab", null, "<c>", "grab", true, 3.5918991683885695, 6.174242615453506),
        Sample("look-lets-01", "He is strict but fair and ", "lets", "us", "fair", "and", "us", true, 1.3707427113858612, -5.5766327531000295),
        Sample("look-lets-09", "Every morning she ", "lets", "go", "morning", "she", "go", true, -3.9833479534368563, -2.338058056972269),
        Sample("look-lets-10", "Sometimes my brother ", "lets", "slip", "my", "brother", "slip", true, 2.0177398896705583, 0.6659623074482586),
        Sample("apos-cant-01", "Hey there, ", "cant", "talk", null, "<c>", "talk", true, 5.642183630078431, 10.677835713710998),
        Sample("look-cant-01", "The old floor has a noticeable ", "cant", "toward", "a", "noticeable", "toward", true, 0.9552020973925561, 0.6004402792713606),
        Sample("apos-wont-01", "Hi again, ", "wont", "be", null, "<c>", "be", true, 4.64615448971821, 11.137620830554493),
        Sample("look-wont-01", "My grandfather was ", "wont", "to", "grandfather", "was", "to", true, -0.9086409594482727, -8.893104836341287),
        Sample("apos-ill-01", "Morning, ", "ill", "call", null, "<c>", "call", true, 7.4336856908299875, 14.456418882575356),
        Sample("look-ill-01", "My sister has been ", "ill", "since", "has", "been", "since", true, -3.315201240397168, -4.552116460607893),
        Sample("look-ill-11", "Mom says my dad is ", "ill", "call", "dad", "is", "call", true, -5.812998444988796, -0.4344109479497025),
        Sample("apos-hell-01", "Hi Maria, ", "hell", "call", null, "<c>", "call", true, -1.5288791834317195, 2.4698315355934133),
        Sample("look-hell-01", "", "Hell", "yes", null, "<s>", "yes", true, -2.1232413307170006, -9.54553676550389),
        Sample("look-hell-09", "It sounds like ", "hell", "on", "sounds", "like", "on", true, -4.490387065552879, -7.488633662194907),
        Sample("apos-wed-01", "Hi Aunt Rita, ", "wed", "love", null, "<c>", "love", true, 5.320884067376862, 20.69600146948916),
        Sample("look-wed-01", "Our neighbors ", "wed", "at", "our", "neighbors", "at", true, 0.5139208746606201, 0.37799743455310875),
        Sample("edge-quote", "She said \"", "were", "late", null, "<c>", "late", true, -0.3261700477836875, -0.8331265878976593),
        Sample("edge-bracket", "(", "its", "fine", null, "<s>", "fine", true, 3.051774503468832, 7.171726677312387),
        Sample("edge-dash", "I know \u2014 ", "were", "trying", null, "<c>", "trying", true, -0.3261700477836875, 7.313340063754585),
        Sample("edge-dashes", "Okay -- ", "well", "see", null, "<c>", "see", true, -2.6212824164141875, 9.3434707826104),
        Sample("edge-colon", "Note: ", "ill", "call", null, "<c>", "call", true, 7.4336856908299875, 14.456418882575356),
        Sample("edge-greeting-stop", "Hi. ", "were", "back", null, "<g>", "back", true, 2.672079216779457, 5.072281387006512),
        Sample("edge-possessive", "the old farmer's ", "wont", "was", "old", "farmer's", "was", true, 0.4672681980914666, 0.28835042861054916),
        Sample("edge-number", "Hello, ", "were", "2", null, "<g>", null, true, 2.672079216779457, 2.672079216779457),
        Sample("edge-unknown-next", "Hello, ", "were", "zzyzxqk", null, "<g>", "zzyzxqk", true, 2.672079216779457, 3.8341899988188923),
        Sample("edge-unknown-before", "the zzyzxqk ", "were", "here", "the", "zzyzxqk", "here", true, -1.0941078457125162, 0.624079495185657),
        Sample("edge-curly", "I don\u2019t know if ", "its", "true", "know", "if", "true", true, 3.5804151723321525, 7.862563217762248),
        Sample("edge-ellipsis", "Hmm\u2026 ", "lets", "go", null, "<s>", "go", true, 4.258631063186247, 10.928940229289386),
        Sample("edge-emphasis", "*sigh* ", "cant", "sleep", "<s>", "sigh", "sleep", true, 3.8206921090230326, 7.741508346785276),
        Sample("edge-question", "Ready? ", "wed", "better", null, "<s>", "better", true, 6.093345251941866, 14.539994695673654),
        Sample("edge-capital-mid", "I told ", "Hell", "said", "i", "told", "said", false, -0.993484877148676, -1.096680754295427),
        Sample("edge-all-caps", "", "WERE", "going", null, "<s>", "going", false, 2.440641451479964, 11.214823117859236),
        Sample("edge-closing-quote", "\"Done.\" ", "well", "go", null, "<s>", "go", true, -3.029140949023926, 2.206047707564108),
        Sample("edge-apostrophe-next", "Hello, ", "were", "y'all", null, "<g>", "y'all", true, 2.672079216779457, 2.3935203010183552),
    )

    private val tables by lazy {
        ApostrophePairs.Tables(
            NgramIndex.parse(ShippedHost.assetFile("ime/dict/en_apostrophe_windows.txt").readText()),
            BackoffModel.parse(ShippedHost.assetFile("ime/dict/en_apostrophe_ngrams.txt").readBytes()),
        )
    }

    @Test
    fun `the shipped tables read whole`() {
        assertTrue(tables.isUsable)
        assertEquals(62_800, tables.ngrams.size)
        assertEquals(106_914, tables.ngrams.pairs)
        assertEquals(208_573, tables.ngrams.triples)
        assertEquals(88_802, tables.windows.size)
        assertEquals(333L, tables.windows.countOf("L <c> can't"))
    }

    @Test
    fun `ln 10 is the offline check's`() {
        // Python's math.log(10.0) and math.log(100000.0), as their reprs print them.
        assertEquals(2.302585092994046, ln(10.0))
        assertEquals(11.512925464970229, ln(100_000.0))
    }

    @Test
    fun `the leads are the offline check's, on a fixed sample`() {
        println()
        println("=== keyboards · apostrophe pairs: leads here and in the offline check, at Space and with the next word ===")
        var worst = 0.0
        for (s in sample) {
            val c = context(s.before, s.word, " " + s.next)!!
            assertEquals(listOf(s.l2, s.l1, s.r1), listOf(c.l2, c.l1, c.r1), "${s.id}: the words around it")
            assertEquals(s.eligible, c.eligible, "${s.id}: whether it is weighed")
            val leads = ApostrophePairs.leads(s.word.lowercase(), c, tables)
            println(
                String.format(
                    Locale.ROOT, "%-22s %10.6f %10.6f   %10.6f %10.6f", s.id, leads.atSpace, s.atSpace, leads.withNext,
                    s.withNext,
                ),
            )
            worst = maxOf(worst, abs(leads.atSpace - s.atSpace), abs(leads.withNext - s.withNext))
        }
        println("worst difference: $worst")
        assertTrue(worst < 1e-9, "the leads differ from the offline check's by up to $worst")
    }

    @Test
    fun `the next word counts where it was counted beside either form`() {
        fun seen(next: String) = ApostrophePairs.leads("were", context("Hello, ", "were", " $next")!!, tables).nextSeen
        assertTrue(seen("going"))
        assertFalse(seen("2"), "a number")
        assertFalse(seen("zzyzxqk"), "a word never counted beside `were` or `we're`")
        assertFalse(ApostrophePairs.leads("were", context("Hello, ", "were", " \"going")!!, tables).nextSeen, "a quote")
    }

    // ── On the shipped tables, through the provider ──────────────────────────────────────────────────────────────

    private val prefs by jetprefDataStoreOf(FlorisPreferenceModel::class)

    // Phase 6's partners, asked about the same words, need a keyboard; the evaluation's own stands in for one.
    @BeforeTest
    fun layOutKeys() = KeyProximityInfo.install(EvalKeyboard.layout)

    @AfterTest
    fun forgetKeys() = KeyProximityInfo.reset()

    /**
     * A provider with [change] made to its tuning and the pairs' tables read, as the keyboard has them once `preload`
     * has started their reading and it has ended.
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
        assertEquals("he'll", revised("Hi Maria, hell call", "call"))
        assertEquals("we'd", revised("Hi Aunt Rita, wed love", "love"))
    }

    @Test
    fun `words meant as typed stay`() {
        for ((text, next) in listOf(
            "Were you" to "you", "I wish we were closer" to "closer", "The movie was long but its ending" to "ending",
            "I am sorry I missed your going" to "going", "Well that" to "that", "You might as well come" to "come",
            "He is strict but fair and lets us" to "us", "The old floor has a noticeable cant toward" to "toward",
            "My grandfather was wont to" to "to", "My sister has been ill since" to "since", "Hell yes" to "yes",
            "It sounds like hell on" to "on", "Our neighbors wed at" to "at",
        )) {
            assertNull(revision(text, next), text)
        }
    }

    @Test
    fun `a sentence start keeps its capital`() {
        assertEquals("We're", revised("Were heading", "heading"))
        assertEquals("It's", revised("Its snowing", "snowing"))
        assertNull(revision("Were Tom", "Tom"), "a question about Tom")
        assertNull(revision("Sami and Layla were trying", "trying"), "a list of people")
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
            "She looked tired and ill by" to "by", "I always feel ill at" to "at", "The whole team got ill from" to "from",
            "Kids who are ill should" to "should",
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
    fun `until the tables are read the ten words are left as typed, and Space acts as before the pairs`() {
        // Nothing has started the reading: no `preload` ran.
        val unread = LatinLanguageProvider(ShippedHost(prefs))
        assertFalse(unread.apostropheTablesStarted)
        assertNull(revision("Hello, were going", "going", on = unread), "the pairs are not waited for")
        assertNotEquals("we're", strip("Hello, ", "were", on = unread).first().text.toString())
        assertNull(revision("Kids who are ill should", "should", on = unread), "nor weighed like any other word")
        assertEquals("can't", taken("Hey there, ", "cant", on = unread), "Space's restoration, as before")
        assertFalse(unread.apostropheTablesStarted, "and none of that starts the reading")
        // Once they are read, the pairs decide the ten words.
        runBlocking { unread.readApostropheTables().join() }
        assertEquals("we're", revised("Hello, were going", "going", on = unread))
        assertNull(revision("Kids who are ill should", "should", on = unread))
        assertEquals("can't", typedAtSpace("Hey there, ", "cant", on = unread))
        assertNull(typedAtSpace("As is his ", "wont", on = unread))
    }

    @Test
    fun `preload starts reading the tables and does not wait for them`() {
        val loaded = LatinLanguageProvider(ShippedHost(prefs))
        runBlocking { loaded.preload(Subtype.DEFAULT) }
        assertTrue(loaded.apostropheTablesStarted)
        runBlocking { loaded.readApostropheTables().join() }
        assertEquals("we're", revised("Hello, were going", "going", on = loaded))
        // Not with the pairs off, nor in another language.
        val off = LatinLanguageProvider(ShippedHost(prefs)).apply { tuning = tuning.copy(apostrophePairs = false) }
        runBlocking { off.preload(Subtype.DEFAULT) }
        assertFalse(off.apostropheTablesStarted)
        val german = LatinLanguageProvider(ShippedHost(prefs))
        runBlocking { german.preload(Subtype.DEFAULT.copy(id = 7, primaryLocale = FlorisLocale.from("de", "DE"))) }
        assertFalse(german.apostropheTablesStarted)
    }

    @Test
    fun `with a number, a symbol or a word never counted next, the words before must lead by more`() {
        // Seen and revised before the fix round's limits: "If your 2 kids" led by 0.54, "Its 172 horsepower" by 3.0518,
        // above `your`'s 0 and `its`'s 2.5768 then; now below their limits for a next word not counted (1.3898, 3.0518).
        assertNull(revision("If your 2", "2"), "a number next")
        assertNull(revision("Its 172", "172"))
        // Where the words before speak loud enough on their own, a number does not stop the revision.
        assertEquals("we're", revised("Hello, were 2", "2"), "a greeting's clause start, 2.67 over 1.8714")
        // A word never counted beside either form: the words before by 2.84, under `its`'s 3.0518 for it, though above
        // its 2.2951 for a counted next word, which "late" is.
        assertNull(revision("I know its zzyzxqk", "zzyzxqk"))
        assertEquals("it's", revised("I know its late", "late"))
        assertNull(revision("Oh were zzyzxqk", "zzyzxqk"), "1.48, under 1.8714")
        assertEquals("we're", revised("Hello, were zzyzxqk", "zzyzxqk"), "3.83")
        // `your` is never revised before a number or a symbol, though a greeting's clause start leads by 1.4692 there.
        assertNull(revision("Hi, your 2", "2"), "your before a number")
        assertEquals("you're", revised("Hi Sam, your invited", "invited"), "and still before a word")
    }

    @Test
    fun `a reading that failed is tried again`() {
        val shipped = ShippedHost(prefs)
        var failing = true
        val flaky = object : LatinLanguageProvider.Host by shipped {
            override fun assetBytes(path: String): ByteArray =
                if (failing) throw java.io.IOException("not now") else shipped.assetBytes(path)
        }
        val provider = LatinLanguageProvider(flaky)
        runBlocking { provider.readApostropheTables().join() }
        assertNull(revision("Hello, were going", "going", on = provider), "nothing read")
        assertFalse(provider.apostropheTablesStarted, "and nothing kept of the failed reading")
        failing = false
        runBlocking { provider.readApostropheTables().join() }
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
            assertNull(revision("Hi Maria, hell call", "call", on = both))
            assertEquals("we're", revised("Hello, were going", "going", on = both), "a word German does not write")
            assertEquals("he'll", revised("Hi Maria, hell call", "call"), "English alone")
        } finally {
            runBlocking { prefs.suggestion.multilingualTyping.set(was) }
        }
        assertEquals("he'll", revised("Hi Maria, hell call", "call", on = both), "multilingual typing off")
    }

    @Test
    fun `a line break reads as a sentence start`() {
        // The offline check met no line break: its sentences are one line each. Read as the space it is, "Thanks"
        // would be the word before, and the subject of `were` (a lead of -2.23); read as the end of a sentence, as
        // Android capitalises after one, the clause start speaks for `we're` (6.21), as after "Thanks.". The cost: a
        // line break inside a sentence, as in a list or a wrapped paste, reads as a sentence start too.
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
            "Cats are " to "wont", "As is his " to "wont", "The gutter needs a " to "cant",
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
    fun `Space leaves can't and won't to the pairs once their tables are read`() {
        assertNull(taken("Hey there, ", "cant"))
        assertNull(taken("Cats are ", "wont"), "\"cats are wont to nap\"")
        assertEquals("can't", first("Hey there, ", "cant"), "offered first instead")
        assertEquals("can't", revised("Hey there, cant talk", "talk"))
        assertNull(revision("Cats are wont to", "to"))
        // The other restorations stay as they were.
        assertEquals("don't", taken("I ", "dont"))
    }
}
