#!/usr/bin/env python3
"""
The rules english_words.py adds of its own: what counts as subtitle junk, which written words --common adds,
how --corpus-case cases a word, how --keep-scale values one, and what --case-from keeps of the list before.

    python -m unittest test_english_words      (from tools/glide-dict; standard library only)
"""
import os
import unittest

from english_words import (OLD_SCALE, SLURS, case_from, common_words, corpus_case, junk, keep_scale, keep_words,
                           maybe_names, names_in_o, read_kept, without_slurs)


class Junk(unittest.TestCase):
    def test_stammering_is_junk(self):
        for form in ("y-you", "w-what", "wh-what", "i-i", "i-i-i", "a-and"):
            self.assertEqual("stutter", junk(form, form), form)
        for form in ("i--i", "just--just"):
            self.assertEqual("double hyphen", junk(form, form), form)

    def test_reject_the_misread_letter_in_good_looking(self):
        self.assertEqual("misread letter", junk("good-iooking", "good-iooking"))
        self.assertEqual("", junk("good-looking", "good-looking"))

    def test_the_capital_of_a_lone_sharp_s_is_junk(self):
        self.assertEqual("case artefact", junk("ß", "SS"))

    def test_words_are_not(self):
        for word, form in (("mother-in-law", "mother-in-law"), ("x-ray", "x-ray"), ("t-shirt", "t-shirt"),
                           ("well-known", "well-known"), ("london", "London"), ("don't", "don't")):
            self.assertEqual("", junk(word, form), form)


class CorpusCase(unittest.TestCase):
    # (capitalised, lower case, all capitals, all) sightings in the Leipzig `.com` text, as sightings() counts them.
    def test_all_capitals_say_nothing_about_a_name(self):
        self.assertEqual("keep", corpus_case(63, 2, 19, 84, 5)[0])    # Mia, beside MIA
        self.assertEqual("keep", corpus_case(17, 2, 0, 22, 5)[0])     # Zeus, beside ZeuS: in neither form
        self.assertEqual("lower", corpus_case(8, 35, 0, 43, 5)[0])    # Ur

    def test_a_word_mostly_in_capitals_goes_unless_written_lower_case_enough(self):
        self.assertEqual("drop", corpus_case(1, 15, 309, 325, 5)[0])  # Cd: CD
        self.assertEqual("drop", corpus_case(18, 0, 88, 106, 5)[0])   # Ira: IRA
        self.assertEqual("lower", corpus_case(0, 5, 12, 17, 5)[0])    # Rn: rn, beside RN

    def test_too_few_sightings_leave_the_capital(self):
        self.assertEqual("keep", corpus_case(0, 3, 1, 4, 5)[0])


class CommonWords(unittest.TestCase):
    WRITTEN = {"json": 220, "omg": 108, "dont": 203, "teh": 20, "the": 9999, "iphone": 50, "spain": 400,
               "c++": 60, "pls": 9, "omw": 4}

    def test_written_words_a_spelling_dictionary_rejects_come_back(self):
        found = common_words(self.WRITTEN, 5, known={"the": "the", "don't": "don't"}, misspellings={"teh"},
                             dictionaries=({"the", "Spain"},))
        # dont: don't without its apostrophe; teh: a listed misspelling; the: known; Spain: Hunspell's name;
        # c++: not letters; omw: too rare.
        self.assertEqual(["json", "omg", "iphone", "pls"], found)


class KeepScale(unittest.TestCase):
    def test_values_follow_the_order_and_the_old_shape(self):
        ranked = [(f"w{i}", 1000 - i) for i in range(1000)]
        values = keep_scale(ranked)
        self.assertEqual(255, values["w0"])
        self.assertEqual(128, values["w999"])
        self.assertEqual(sorted(values.values(), reverse=True), [values[w] for w, _ in ranked])
        # The share of words at 170 or above matches the old list's, within one word of rounding.
        old_share = sum(OLD_SCALE[170 - 128:]) / sum(OLD_SCALE)
        self.assertAlmostEqual(old_share, sum(v >= 170 for v in values.values()) / 1000, delta=0.002)

    def test_equal_counts_share_a_value(self):
        values = keep_scale([("a", 9), ("b", 5), ("c", 5), ("d", 1)])
        self.assertEqual(values["b"], values["c"])

    def test_by_rank_a_longer_list_lifts_nothing(self):
        # As many words reach 170 as in the old list, however long this one is; by percentile, more do.
        old_at_170 = sum(OLD_SCALE[170 - 128:])
        for n in (40_000, 70_000):
            ranked = [(f"w{i}", n - i) for i in range(n)]
            self.assertEqual(old_at_170, sum(v >= 170 for v in keep_scale(ranked, by_rank=True).values()))
        self.assertGreater(sum(v >= 170 for v in keep_scale(ranked).values()), old_at_170)
        self.assertEqual(128, keep_scale(ranked, by_rank=True)["w69999"])


class CaseFrom(unittest.TestCase):
    EARLIER = ["John", "john's", "Nissan", "ben", "china", "China's", "I'm"]

    def test_a_word_both_lists_hold_is_spelled_as_before(self):
        self.assertEqual({"John": 230, "ben": 220}, case_from({"john": 230, "Ben": 220}, self.EARLIER))

    def test_a_word_only_the_new_list_holds_keeps_its_own_spelling(self):
        self.assertEqual({"Hadoop": 190, "json": 180}, case_from({"Hadoop": 190, "json": 180}, self.EARLIER))

    def test_a_possessive_follows_its_name(self):
        self.assertEqual({"Nissan": 9, "Nissan's": 8, "Hadoop": 7, "Hadoop's": 6, "dog": 5, "dog's": 4},
                         case_from({"nissan": 9, "nissan's": 8, "Hadoop": 7, "hadoop's": 6, "dog": 5, "dog's": 4},
                                   self.EARLIER))
        self.assertEqual({"John": 9, "John's": 8}, case_from({"john": 9, "john's": 8}, self.EARLIER))

    def test_a_possessive_whose_word_is_small_is_spelled_as_before(self):
        self.assertEqual({"china": 9, "China's": 8}, case_from({"china": 9, "china's": 8}, self.EARLIER))

    def test_the_pronoun_is_small_on_its_own_only(self):
        self.assertEqual({"i": 9, "I'm": 8}, case_from({"i": 9, "i'm": 8}, self.EARLIER))

    def test_order_and_values_stay(self):
        data = {"the": 255, "john": 241, "json": 180}
        self.assertEqual([("the", 255), ("John", 241), ("json", 180)], list(case_from(data, self.EARLIER).items()))


class Words(unittest.TestCase):
    EARLIER = {"The": 255, "grandad": 154, "Derbyshire": 168, "teh": 140, "granddad": 150}

    def test_kept_words_come_back_at_the_value_they_had(self):
        data = keep_words({"the": 255, "granddad": 160, "zinc": 154, "aft": 130}, self.EARLIER,
                          ["Derbyshire", "grandad", "Granddad"])
        self.assertEqual([("the", 255), ("Derbyshire", 168), ("granddad", 160), ("zinc", 154), ("grandad", 154),
                          ("aft", 130)], list(data.items()))

    def test_names_in_o_are_written_as_names(self):
        self.assertEqual({"O'Brien": 176, "O'Brien's": 128, "o'clock": 178, "o's": 142, "on": 250},
                         names_in_o({"o'brien": 176, "o'brien's": 128, "o'clock": 178, "o's": 142, "on": 250}))

    def test_slurs_go_in_any_case(self):
        self.assertEqual({"bigger": 200}, without_slurs({"bigger": 200, **{w: 180 for w in SLURS}, "Jap": 150}))

    def test_the_kept_words_shipped_hold_no_slur_and_no_word_twice(self):
        kept = read_kept(os.path.join(os.path.dirname(os.path.abspath(__file__)), "en_kept_words.txt"))
        self.assertFalse(SLURS & {w.lower() for w in kept})
        self.assertEqual(len(kept), len({w.lower() for w in kept}))
        self.assertIn("grandad", kept)

    def test_new_small_words_that_may_be_names(self):
        data = {"shopify": 194, "mick": 199, "ransomware": 190, "long-term": 220, "Nadella": 150, "ben": 230}
        forms = {"mick", "Mick", "long", "term", "ransomware"}
        self.assertEqual(["shopify", "mick"], maybe_names(data, {"Ben": 230}, (forms, set())))


if __name__ == "__main__":
    unittest.main()
