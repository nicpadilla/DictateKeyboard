package dev.patrickgold.florisboard.ime.nlp

import dev.patrickgold.florisboard.ime.editor.PackageCommand
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpellingContextTest {
    @Test
    fun onlyWordsFromTheSameSentenceProvideContext() {
        val batch = listOf("After", "New", "tork", "tomorrow")
        assertEquals(listOf("After", "New"), precedingSpellingWords(batch, 2, sequential = true))
        assertTrue(precedingSpellingWords(batch, 0, sequential = true).isEmpty())
        assertTrue(precedingSpellingWords(batch, 2, sequential = false).isEmpty())
    }

    @Test
    fun stopAtAPauseOrAnEntryThatContainsSeveralWords() {
        for (end in listOf("", "you.", "Hello!", "Right?", "…", "has words", "new\nline", "你好。", "--oneline")) {
            val batch = listOf("und", "ich", end, "a", "olt")
            assertEquals(listOf("a"), precedingSpellingWords(batch, 4, sequential = true), end)
        }
    }

    @Test
    fun keepOnlyRecentWordsInOrderAndKeepTheirCaseAndMarks() {
        val recent = listOf("Tom", "and", "I", "haven’t", "been", "there", "at", "all")
        val batch = listOf("A", "whole", "story") + recent + "today"
        assertEquals(recent, precedingSpellingWords(batch, batch.lastIndex, sequential = true))
    }

    private fun contexts(text: String, known: (String) -> Boolean = { false }): List<List<String>?> = runBlocking {
        val sentence = SpellingSentence(text) { known(it) }
        Regex("[A-Za-z'’]+").findAll(text).toList().map {
            sentence.before(it.range.first, it.range.last + 1)
        }
    }

    @Test
    fun checkEachCompoundOnceAndKeepWordOffsetsForUnknownOnes() {
        val lookedUp = mutableListOf<String>()
        val words = contexts("A (right-hander) and well-knwon words") {
            lookedUp.add(it)
            it == "right-hander"
        }
        assertEquals(listOf("right-hander", "well-knwon"), lookedUp)
        assertEquals(listOf(null, null, emptyList(), listOf("and"), listOf("and", "well")), words.subList(1, 6))
        contexts("Use --no-ff with wait--what and `right-hander`") { error("Checked $it") }
    }

    @Test
    fun rememberThePunctuationThatAndroidLeavesOutOfWordBatches() {
        assertEquals(listOf("New"), contexts("New tork").last())
        for (separator in listOf(". ", "… ", "? ", "!” ", "\n", "\r\n", "。")) {
            assertEquals(emptyList(), contexts("New" + separator + "tork").last(), separator)
        }
        assertEquals(listOf("I", "don’t"), contexts("🙂 I don’t kown").last())
        assertEquals(listOf("a"), contexts("und ich habe. a olt").last())
    }

    @Test
    fun noPartOfALinkHandleOrFileNameBecomesAWordToCorrect() {
        for (token in listOf(
            "https://example.com/alot?lang=teh", "(hello@tork.dev)", "example.co.uk", "#alot", "@govement",
            "var/tmp/teh.log", "not_a_typo", "C:\\tmp\\alot", "a=teh",
            "--oneline", "--no-mmap", "(--mtime)", "\"--inplace\"",
        )) {
            val words = contexts("See $token now")
            assertTrue(words.size >= 3, token)
            assertTrue(words.drop(1).dropLast(1).all { it == null }, token)
            assertEquals(emptyList(), words.last(), token)
        }
        assertEquals(listOf("Please"), contexts("Please, teh").last())
        assertEquals(listOf("wait"), contexts("wait--teh").last())
        assertEquals(listOf("well"), contexts("well-knwon").last())
    }

    @Test
    fun aPackageCanSpanSeveralWordBoundaries() {
        val words = contexts("apt install xserver-common then teh")
        assertEquals(listOf(null, null, emptyList(), listOf("then")), words.drop(2))
        assertEquals(emptyList(), contexts("pip install --user pexpect then").last())
        assertEquals(listOf("pip", "install"), contexts("pip install, teh").last())
        assertEquals(emptyList(), contexts("pip install\nteh").last())

        val batch = listOf("Try", "pip", "install", "--user", "pexpect", "then")
        assertTrue(PackageCommand.takesName(batch, 4))
        assertFalse(PackageCommand.takesName(batch, 5))
        assertFalse(PackageCommand.takesName(batch, 0))
    }

    @Test
    fun codeSpansEndAtTheClosingMarkOrTheNextLine() {
        assertEquals(listOf(emptyList(), null, null, emptyList()), contexts("Read `New tork` here"))
        assertEquals(emptyList(), contexts("A `name\nword").last())
        val text = "I saw `teh` then teh"
        assertEquals(listOf("then"), contexts(text).last())
    }

    @Test
    fun aLongSentenceKeepsOnlyTheLastFewWords() {
        val recent = listOf("these", "eight", "words", "are", "the", "ones", "we", "need")
        val text = "forget what came before " + recent.joinToString(" ") + " here"
        assertEquals(recent, contexts(text).last())
    }
}
