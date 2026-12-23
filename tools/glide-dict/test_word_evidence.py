#!/usr/bin/env python3
"""
What generate_left_as_typed.py and generate_added_words.py decide by, on made-up counts: the slips of a word, how the phone
study is counted, and how a web page is.

    python -m unittest test_word_evidence      (from tools/glide-dict; standard library only)
"""
import unittest

from phone_slips import PhoneSlips, count, held_out, missed_spaces, table, typed_words
from slips import cuts, slips
from web_counts import Counts
from word_evidence import (Evidence, folded, from_rank, joined_words, kind_of, read_cbpack, standing_slips,
                           written_small)


class Slips(unittest.TestCase):

    def test_the_kinds(self):
        made = slips("three")
        self.assertEqual("swap", made["htree"])
        self.assertEqual("undouble", made["thre"])
        self.assertEqual("first", made["hree"])
        self.assertEqual("drop", made["tree"])
        self.assertEqual("double", made["threee"])
        self.assertEqual("near", made["yhree"])
        self.assertEqual("vowel", made["throe"])
        self.assertEqual("extra", made["ythree"])
        self.assertEqual("last", slips("have")["hav"])
        self.assertNotIn("three", made)

    def test_a_word_is_cut_short_by_two_to_five_letters_and_three_are_left(self):
        self.assertEqual({"promot": (8, 2), "promo": (8, 3), "prom": (8, 4), "pro": (8, 5)}, cuts("promoted"))
        self.assertEqual({"hou": (5, 2)}, cuts("house"))
        self.assertEqual({}, cuts("home"))
        self.assertEqual((9, 2), cuts("conference" "s")["conferenc"], "nine letters or more share a rate")


class PhoneStudy(unittest.TestCase):
    SENTENCES = {"1": "I have to go.", "2": "I have to go home."}

    def row(self, sentence="1", text="I hace to go.", keys="13", predicted="0", wrong="8.0", attempt="a"):
        return {"SENTENCE_ID": sentence, "USER_INPUT": text, "KEYSTROKES": keys, "PREDICTION": predicted,
                "ERROR_RATE": wrong, "TEST_SECTION_ID": attempt}

    def setUp(self):
        self.assertFalse(held_out(self.SENTENCES["1"]), "the fixture has to be a sentence that is counted")

    def test_words_typed_letter_by_letter_against_the_words_shown(self):
        pairs = list(typed_words([self.row()], self.SENTENCES, {}))
        self.assertEqual([("i", "i"), ("hace", "have"), ("to", "to"), ("go", "go")], pairs)

    def test_what_the_phone_put_right_counts_as_it_was_typed(self):
        corrected = {"a": [("I hsve", "hsve", "have")]}
        pairs = list(typed_words([self.row(text="I have to go.")], self.SENTENCES, corrected))
        self.assertIn(("hsve", "have"), pairs)

    def test_attempts_that_do_not_show_what_was_typed_are_left_out(self):
        for change in ({"predicted": "1"}, {"wrong": "40"}, {"text": "I have go."}, {"keys": "6"}, {"sentence": "9"}):
            self.assertEqual([], list(typed_words([self.row(**change)], self.SENTENCES, {})), change)

    def test_sentences_the_benchmark_holds_out_are_left_out(self):
        held = next(s for s in (f"we met at gate {n}" for n in range(99)) if held_out(s))
        self.assertEqual([], list(typed_words([self.row(sentence="3", text=held, keys="20")], {"3": held}, {})))

    def test_a_missed_space_is_an_attempt_one_word_short(self):
        rows = [self.row(text="I have to go."), self.row(text="I haveto go.", keys="12"), self.row(text="I have go", keys="9")]
        self.assertEqual((9, 1), missed_spaces(rows, self.SENTENCES), "three spaces each, and one left out with a word is none")

    def test_counted_and_read_back(self):
        pairs = [("have", "have")] * 98 + [("hace", "have"), ("hace", "have")]
        counts = count(pairs)
        counts.spaces, counts.missed = 2000, 1
        phone = PhoneSlips(table(counts))
        self.assertEqual(5e-4, phone.joined)
        self.assertEqual(100, phone.words)
        self.assertEqual({"hace": 2}, phone.seen)
        self.assertAlmostEqual(0.02 / len([k for k in slips("have").values() if k == "near"]), phone.rate["near", "short"], 5)
        # A word half as frequent as the text is long, at that rate.
        hits = phone.hits({"gave": 0.5}, wanted={"gace", "tree"})
        self.assertAlmostEqual(0.5 * phone.rate["near", "short"], hits["gace"])
        self.assertNotIn("tree", hits)


class WebPages(unittest.TestCase):

    def test_uses_pages_and_the_spelling_inside_a_sentence(self):
        counts = Counts()
        counts.add("Pickleball is fun, says Ann. Pickleball, played with an iPhone")
        counts.add("we like pickleball")
        lines = dict((line.split("\t")[0], line.split("\t")[1:]) for line in counts.lines()[1:])
        self.assertEqual(["3", "2", "pickleball:1"], lines["pickleball"], "the first word's capital says nothing")
        self.assertNotIn("iphone", lines, "a word on one page proves nothing")


class Sources(unittest.TestCase):

    def test_wordfreq_lists_are_read(self):
        # [{"format": "cB"}, [], ["the"], ["of", "naïve"]] in msgpack.
        text = "naïve".encode()
        blob = b"\x94\x81\xa6format\xa2cB\x90\x91\xa3the\x92\xa2of" + bytes([0xa0 | len(text)]) + text
        self.assertEqual([{"format": "cB"}, [], ["the"], ["of", "naïve"]], read_cbpack(blob))

    def test_folded_as_an_english_keyboard_types_it(self):
        self.assertEqual("sinead", folded("Sinéad"))
        self.assertEqual("lodz", folded("Łódź"))

    def test_what_wiktionary_says_a_spelling_is(self):
        self.assertEqual("name", kind_of({"pos": "name"}, {}))
        self.assertEqual("slang", kind_of({"pos": "noun"}, {"tags": ["slang"]}))
        self.assertEqual("nonstandard", kind_of({"pos": "adv"}, {"tags": ["nonstandard"]}), "`accidently`")
        self.assertEqual("misspelling", kind_of({"pos": "noun"}, {"tags": ["alt-of", "misspelling"]}))
        self.assertEqual("old", kind_of({"pos": "name"}, {"tags": ["obsolete"]}))
        self.assertEqual("word", kind_of({"pos": "noun"}, {"tags": ["countable"]}))

    def test_a_word_of_its_own_in_small_letters(self):
        self.assertTrue(written_small({"word": "bob", "pos": "noun"}, {}))
        self.assertFalse(written_small({"word": "Bob", "pos": "name"}, {}))
        self.assertFalse(written_small({"word": "gmail", "pos": "verb"}, {"alt_of": [{"word": "Gmail"}]}))
        self.assertFalse(written_small({"word": "iphones", "pos": "noun"}, {"form_of": [{"word": "iPhone"}]}))
        self.assertTrue(written_small({"word": "bobs", "pos": "noun"}, {"form_of": [{"word": "bob"}]}))
        self.assertFalse(written_small({"word": "teh", "pos": "article"}, {"tags": ["misspelling"]}))

    def test_slips_left_standing_add_up_over_the_words_they_come_from(self):
        both = standing_slips({"form": 1e-3, "farm": 1e-3}, wanted={"frm"})
        one = standing_slips({"form": 1e-3}, wanted={"frm"})
        self.assertAlmostEqual(2 * one["frm"], both["frm"])

    def test_two_words_as_one_stand_as_often_as_the_two_together(self):
        joined = joined_words({("it", "is"): 3, ("it", "was"): 1, ("i", "tis"): 1}, {"it": 0.01, "i": 0.002})
        self.assertAlmostEqual(0.01 * 3 / 4 + 0.002, joined["itis"])

    def test_a_word_of_another_language_counts_with_its_use_in_english(self):
        german = Evidence(tweets=2e-5, written=1e-8, abroad=1e-3)
        self.assertTrue(german.foreign)
        self.assertEqual(1e-8, german.used)
        self.assertEqual(2e-5, Evidence(tweets=2e-5, written=1e-8).used)
        self.assertEqual(0.0, Evidence(web=1e-6, pages=1).used, "a word of one page may be the site's own")

    def test_a_name_is_used_as_often_as_people_bear_it(self):
        self.assertEqual(3e-7, Evidence(tweets=1e-8, borne=3e-7).used)
        self.assertEqual(1e-6, Evidence(written=1e-6, borne=3e-7).used)
        self.assertFalse(Evidence(borne=3e-7, slips=1e-9).is_word(5), "how often texts hold it is another question")

    def test_the_commonest_word_is_a_few_per_cent_of_the_text(self):
        self.assertTrue(0.02 < from_rank(1) < 0.05)
        self.assertLess(from_rank(1000), from_rank(100) / 8)


if __name__ == "__main__":
    unittest.main()
