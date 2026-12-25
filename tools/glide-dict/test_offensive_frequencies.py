#!/usr/bin/env python3
"""
How offensive_frequencies.py finds a value for a word the list leaves out, and that the table written from it names such
words alone.

    python -m unittest test_offensive_frequencies      (from tools/glide-dict; standard library only)
"""
import re
import unittest

from app_words import NEVER_WRITTEN, read_source
from offensive_frequencies import RAREST, value_of
from word_evidence import load_list


class Value(unittest.TestCase):

    OTHERS = [(1e-6, 150, 0.0), (1.1e-6, 152, 1e-8), (1.05e-6, 170, 0.0), (1e-6, 200, 1e-6), (9e-6, 210, 0.0)]

    def test_the_middle_one_of_the_words_the_subtitles_hold_as_often(self):
        self.assertEqual(152, value_of(1e-6, self.OTHERS), "the web holds the 200, the 210 is far more frequent")

    def test_a_word_like_no_other_is_as_rare_as_any(self):
        self.assertEqual(RAREST, value_of(1e-3, self.OTHERS))


class Table(unittest.TestCase):

    def test_it_holds_offensive_words_the_list_leaves_out(self):
        table = re.search(r'val UNLISTED.*?"""(.*?)"""', read_source("OffensiveTypos.kt"), re.DOTALL)[1].split()
        words, values = table[::2], [int(value) for value in table[1::2]]
        self.assertEqual(sorted(set(words)), words)
        self.assertLessEqual(set(words), NEVER_WRITTEN - load_list().keys())
        self.assertTrue(all(RAREST < value < 255 for value in values))


if __name__ == "__main__":
    unittest.main()
