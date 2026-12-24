#!/usr/bin/env python3
"""Tests of generate_sentence_starts.py: python3 -m unittest discover -s tools/glide-dict"""
import unittest

from generate_sentence_starts import OPENER, OPENERS, starts, table

ARPA = """\\data\\
ngram 1=3
ngram 2=6

\\1-grams:
-2.5\ti\t-0.1
-99\t<s>\t-1.813

\\2-grams:
-0.766\t<s> i\t-0.2
-1.0\tso i\t-0.2
-1.996\t<s> hi
-2.045\t<s> <unk>
-2.1\t<s> yep
-6.2\t<s> audits

\\3-grams:
-0.1\t<s> i am

\\end\\
"""


class SentenceStarts(unittest.TestCase):
    def test_counts_what_stands_after_the_start(self):
        counts = starts(ARPA.splitlines(keepends=True))
        self.assertEqual(1_713_957, counts["i"])
        self.assertEqual(100_925, counts["hi"])
        self.assertEqual({"i", "hi", *OPENERS}, set(counts), "neither the unknown word nor one hardly ever first")

    def test_what_chats_begin_with_is_never_rare(self):
        counts = starts(ARPA.splitlines())
        self.assertEqual(79_433, counts["yep"])
        self.assertEqual(OPENER, counts["lol"])

    def test_the_table_has_the_total_and_is_sorted(self):
        lines = [line for line in table({"so": 3, "hi": 20}).splitlines() if not line.startswith("#")]
        self.assertEqual(["<s>\t10000000", "<s> hi\t20", "<s> so\t3"], lines)


if __name__ == "__main__":
    unittest.main()
