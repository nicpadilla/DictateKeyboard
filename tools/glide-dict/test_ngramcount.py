#!/usr/bin/env python3
"""
The history totals in ngramcount.py (keyboards project, phase 3), on sentences small enough to read: how often each
history is followed by a word.

    python -m unittest test_ngramcount      (from tools/glide-dict; standard library only)
"""
import os
import tempfile
import unittest

from ngramcount import history_totals, table_histories


class HistoryTotals(unittest.TestCase):
    def file(self, text):
        f = tempfile.NamedTemporaryFile("w", encoding="utf-8", suffix=".txt", delete=False)
        f.write(text)
        f.close()
        self.addCleanup(os.remove, f.name)
        return f.name

    def test_every_history_of_a_table(self):
        path = self.file("glass of water\t23\nof a\t3\nof the\t5\n")
        self.assertEqual(table_histories(path), {"glass of", "of"})

    def test_how_often_each_history_is_followed_by_a_word(self):
        # One run a line, as runs_path writes them. "of" is followed by a word three times, though a table may
        # have kept only one of those pairs; "glass of" once; a history at the end of a run is followed by
        # nothing.
        runs = self.file("a glass of water\nof the cat\nof a dog\nmore of\n")
        totals = history_totals(runs, {"of", "glass of", "the"})
        self.assertEqual(totals, {"of": 3, "glass of": 1, "the": 1})


if __name__ == "__main__":
    unittest.main()
