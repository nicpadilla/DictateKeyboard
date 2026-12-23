#!/usr/bin/env python3
"""
The n-gram file generate_apostrophes.py writes: how a value is rounded, that nothing else about a line changes, and that
the shipped file is one it would have written.

    python -m unittest test_generate_apostrophes      (from tools/glide-dict; standard library only)
"""
import os
import unittest

from generate_apostrophes import ARPA_SHA256, ASSETS, ngram_file, rounded, rounded_line


class Rounding(unittest.TestCase):
    def test_three_decimals_and_no_zeros_at_the_end(self):
        self.assertEqual(["-5.869", "-0.05", "-1.4", "-2", "0.125"],
                         [rounded(v) for v in ["-5.868847", "-0.04955616", "-1.39999", "-2.0001", "0.125"]])

    def test_never_stays_never(self):
        self.assertEqual("-99", rounded("-99"))

    def test_next_to_nothing_is_nothing_and_not_minus_nothing(self):
        self.assertEqual(["0", "0"], [rounded("-0.0004"), rounded("0.0004")])

    def test_a_value_the_keyboard_cannot_read_stops_it(self):
        for value in ("-1e-05", "nan", ""):
            with self.assertRaises(SystemExit):
                rounded(value)

    def test_the_words_of_a_line_are_left_alone(self):
        self.assertEqual("-1.234\t3.14159 it's\t-0.5", rounded_line("-1.23412\t3.14159 it's\t-0.50001"))
        self.assertEqual("-6.008\taachen", rounded_line("-6.007509\taachen"))


class File(unittest.TestCase):
    def test_every_section_is_counted_and_sorted_by_its_words(self):
        lines = ngram_file("0" * 64, ["-1.0\tb\t-0.1", "-2.0\ta"], ["-3.0\tb a", "-4.0\ta b"], ["-5.0\ta b a"])
        body = lines[lines.index("\\data\\"):]
        self.assertEqual(
            ["\\data\\", "ngram 1=2", "ngram 2=2", "ngram 3=1", "",
             "\\1-grams:", "-2\ta", "-1\tb\t-0.1", "",
             "\\2-grams:", "-4\ta b", "-3\tb a", "",
             "\\3-grams:", "-5\ta b a", "", "\\end\\"], body)

    def test_the_shipped_file_is_one_of_these(self):
        with open(os.path.join(ASSETS, "en_apostrophe_ngrams.txt"), encoding="utf-8") as f:
            lines = f.read().splitlines()
        first = [lines.index(f"\\{order}-grams:") + 1 for order in (1, 2, 3)]
        sections = [lines[start:lines.index("", start)] for start in first]
        # Written once more, from itself, it has to stay as it is.
        self.assertEqual(ngram_file(ARPA_SHA256, *sections), lines)


if __name__ == "__main__":
    unittest.main()
