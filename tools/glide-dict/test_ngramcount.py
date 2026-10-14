#!/usr/bin/env python3
"""
The capitals counting and the history totals in ngramcount.py (keyboards project, phase 3), on sentences small
enough to read: which words count as having a word before them, which words are chosen, which pairs are kept,
what the rule does on text it was not counted from, and how often each history is followed by a word.

    python -m unittest test_ngramcount      (from tools/glide-dict; standard library only)
"""
import os
import tempfile
import unittest
from unittest import mock

import ngramcount
from ngramcount import (capital_outcomes, capital_sightings, cased_pairs, count_capitals, history_totals,
                        in_slice, is_headline, is_title_case, table_histories)

# may: "in May" twice, "in may" once after a word written in lower case: 2 of 3 title-case. "You may" and
# "We may" follow a capital, so they say nothing.
# bill: "the bill" three times, "friend Bill", "the Bill": 2 of 5. "The bill" follows a capital.
SENTENCES = [
    "We are moving in May.",
    "It happened in May, I think.",
    "You may go now.",
    "We may never know.",
    "Plans in may change.",
    "Pay the bill today.",
    "My friend Bill came along.",
    "He paid the bill.",
    "Read the Bill first.",
    "Split the bill evenly.",
    "The bill came.",
    # A headline: its capitals are its style, so none of its words count.
    "Things To Do In May And June",
]


class CasedPairs(unittest.TestCase):
    def test_only_a_space_between_two_words(self):
        self.assertEqual(
            list(cased_pairs("it happened in May, and I think so.")),
            [("it", "happened"), ("happened", "in"), ("in", "May"), ("and", "I"), ("think", "so")],
        )

    def test_nothing_crosses_a_full_stop_or_a_quote(self):
        self.assertEqual(list(cased_pairs('we left. may came "May" later')), [("we", "left"), ("may", "came")])

    def test_the_word_before_must_be_written_in_lower_case(self):
        # "Bill Gates": a capital after a capital belongs to the name, not to what the word means.
        self.assertEqual(list(cased_pairs("we met Bill Gates")), [("we", "met"), ("met", "Bill")])
        # The keyboard folds the word before whatever its case, and so does the measurement.
        self.assertEqual(
            list(cased_pairs("We met Bill Gates", before_as_written=False)),
            [("we", "met"), ("met", "Bill"), ("bill", "Gates")],
        )

    def test_title_case(self):
        self.assertTrue(is_title_case("May"))
        self.assertFalse(is_title_case("may"))
        self.assertFalse(is_title_case("MAY"))
        self.assertFalse(is_title_case("McDonald"))

    def test_headlines(self):
        self.assertTrue(is_headline("Things To Do In May And June"))
        self.assertTrue(is_headline('"The Best Apple Pie Recipe"'))
        self.assertFalse(is_headline("We ate the Apple pie in May."))
        self.assertFalse(is_headline("Go Home"), "too short to tell")


class CountCapitals(unittest.TestCase):
    def count(self, words, **kw):
        args = dict(min_seen=2, low=0.05, high=0.90, min_pair=1)
        args.update(kw)
        with mock.patch.object(ngramcount, "sentences", lambda pkg, cache: enumerate(SENTENCES, start=1)):
            return count_capitals("pkg", "cache", words, **args)

    def test_words_written_both_ways_are_chosen(self):
        chosen, _ = self.count({"may", "bill", "never"})
        # `never` follows a word once, too seldom to judge.
        self.assertEqual(chosen, {"may": (2, 3), "bill": (2, 5)})

    def test_a_word_seldom_capitalised_is_left_out(self):
        chosen, _ = self.count({"may", "bill"}, low=0.45)
        self.assertEqual(chosen, {"may": (2, 3)})

    def test_only_pairs_where_the_capital_holds_its_own_are_kept(self):
        # "the Bill" once against "the bill" three times: the keyboard leaves that alone, so the table does not
        # need it. "in May" keeps its lowercase count beside it, which is what the capital is weighed against.
        _, pairs = self.count({"may", "bill"})
        self.assertEqual(pairs, {"in May": 2, "in may": 1, "friend Bill": 1})

    def test_a_slice_counts_only_its_sentences(self):
        self.assertTrue(in_slice(10, "holdout") and in_slice(11, "train") and in_slice(11, "all"))
        self.assertFalse(in_slice(11, "holdout") or in_slice(10, "train"))
        # Sentence 10 alone: "Split the bill evenly."
        chosen, _ = self.count({"bill"}, min_seen=1, low=0.0, slice_="holdout")
        self.assertEqual(chosen, {"bill": (0, 1)})


class CapitalOutcomes(unittest.TestCase):
    TABLE = {"in May": 20, "in may": 1, "the Apple": 247, "the apple": 50}
    TEXTS = [
        "We met in May.",
        "It rained in may and June.",
        "I ate the apple.",
        "In May We Trust",  # a headline
    ]

    def test_what_the_rule_does_with_each_word(self):
        sightings = capital_sightings(self.TABLE, self.TEXTS)
        self.assertEqual(sightings, [("may", 20, 1, True), ("may", 20, 1, False), ("apple", 247, 50, False)])
        outcomes = capital_outcomes(sightings, min_count=10, ratio=10)
        self.assertEqual(outcomes["may"], {"right": 1, "wrong": 1})
        # 247 is less than ten times 50: the apple stays as typed.
        self.assertEqual(outcomes["apple"], {"kept": 1})
        self.assertEqual(capital_outcomes(sightings, min_count=10, ratio=4)["apple"], {"wrong": 1})
        self.assertEqual(capital_outcomes(sightings, min_count=30, ratio=10)["may"], {"missed": 1, "kept": 1})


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
