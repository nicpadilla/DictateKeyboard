#!/usr/bin/env python3
"""
What generate_apostrophes.py counts of a sentence: which windows, what stands in for a word where a clause starts or
ends, and which words are not counted at all.

    python -m unittest test_generate_apostrophes      (from tools/glide-dict; standard library only)
"""
import unittest

from generate_apostrophes import FORMS, clause_marks, context, eligible, normalise, tokens, windows


def counted(text):
    toks = tokens(normalise(text))
    starts, sentence_starts, ends = clause_marks(toks)
    return [" ".join(window) for i, tok in enumerate(toks)
            if tok.word in FORMS and eligible(tok, sentence_starts[i] or tok.opens)
            for window in windows(*context(toks, starts, ends, i), tok.word)]


class Windows(unittest.TestCase):
    def test_the_word_before_both_words_and_the_word_after(self):
        self.assertEqual(["L if we're", "S if we're going", "R we're going"], counted("Ask if we\u2019re going"))

    def test_a_clause_mark_stands_in_for_a_word(self):
        self.assertEqual("L <g> we're", counted("Hello, we're off")[0])
        self.assertEqual("L <s> we're", counted("Done. We're off")[0])
        self.assertEqual("L <c> we're", counted("Okay, we're off")[0])
        self.assertEqual("L <c> we're", counted("Okay \u2014 we're off")[0])
        self.assertEqual(["L know it's", "S know it's <ce>", "R it's <ce>"], counted("you know it's, well-known"))

    def test_a_number_gives_no_window(self):
        self.assertEqual(["L <s> it's"], counted("It's 5 o'clock"))
        self.assertEqual(["R we're late"], counted("At 5 we're late"))

    def test_only_what_the_keyboard_takes_for_a_word_in_lower_case(self):
        self.assertEqual([], counted("WE'RE going"))
        self.assertEqual([], counted("On Wed at noon"))
        self.assertEqual("L <s> wed", counted("Wed at noon")[0])
        self.assertEqual("L think i'll", counted("I think I'll go")[0])


if __name__ == "__main__":
    unittest.main()
