#!/usr/bin/env python3
"""
Three rules english_words.py adds of its own: what counts as subtitle junk, how --corpus-case cases a word,
and how --keep-scale values one.

    python -m unittest test_english_words      (from tools/glide-dict; standard library only)
"""
import unittest

from english_words import OLD_SCALE, corpus_case, junk, keep_scale


class Junk(unittest.TestCase):
    def test_stammering_is_junk(self):
        for form in ("y-you", "w-what", "wh-what", "i-i", "i-i-i", "a-and"):
            self.assertEqual("stutter", junk(form, form), form)
        for form in ("i--i", "just--just"):
            self.assertEqual("double hyphen", junk(form, form), form)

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


if __name__ == "__main__":
    unittest.main()
