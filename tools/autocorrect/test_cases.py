#!/usr/bin/env python3
"""
What cases.py makes of words, on a few small enough to read.

    python -m unittest test_cases      (from tools/autocorrect; standard library only)
"""
import random
import unittest

from cases import ABOVE_SPACE, KEYS, ROW, STRAIGHT, Cases, Finger, distance, held_out, key_at, line_up, slip


class Slips(unittest.TestCase):
    def test_distance_counts_a_swap_once(self):
        self.assertEqual(1, distance("teh", "the"))
        self.assertEqual(2, distance("comitee", "committee"))
        self.assertEqual(0, distance("same", "same"))
        # A key beside the right one is the likelier reading of two that cost the same.
        self.assertLess(distance("wotk", "work"), distance("wopk", "work"))

    def test_each_letter_is_lined_up_with_the_one_aimed_at(self):
        self.assertEqual(list("work"), line_up("wotk", "work"))
        self.assertEqual(list("helllo"), line_up("helllo", "hello"))
        self.assertEqual(list("teh"), line_up("teh", "the"))
        self.assertEqual(list("becuse"), line_up("bevuse", "because"))

    def test_a_slip_of_each_kind(self):
        rng = random.Random(1)
        for kind in ("beside", "around", "far", "left-out", "twice", "extra", "swapped"):
            for _ in range(50):
                typed = slip(rng, "keyboard", kind)
                self.assertEqual(1, round(distance(typed, "keyboard")), (kind, typed))
        self.assertIsNone(slip(rng, "aa", "swapped"))
        self.assertIsNone(slip(rng, "short", "two"))


class Taps(unittest.TestCase):
    def test_every_tap_types_its_letter(self):
        finger = Finger(random.Random(1))
        for typed, meant in (("keyboard", "keyboard"), ("keuboard", "keyboard"), ("zeyboard", "keyboard")):
            for letter, tap in zip(typed, finger.types(typed, meant).split(";")):
                self.assertEqual(letter, key_at(*map(float, tap.split(","))))

    def test_a_slip_lands_near_the_key_that_was_meant(self):
        finger = Finger(random.Random(1))
        x = [finger.hitting("r", "t")[0] for _ in range(300)]
        self.assertGreater(sum(x) / len(x), KEYS["r"][0] + 0.2)

    def test_a_space_that_came_out_as_a_letter_lands_low_on_it(self):
        self.assertEqual(list("cvbn"), ABOVE_SPACE)
        finger = Finger(random.Random(1))
        for letter in ABOVE_SPACE:
            self.assertEqual({letter}, {key_at(*finger.missing_space(letter)) for _ in range(100)})
            y = [float(finger.types(f"this{letter}is", "this is").split(";")[4].split(",")[1]) for _ in range(100)]
            self.assertGreater(sum(y) / 100, KEYS[letter][1] + ROW / 4)

    def test_a_letter_without_a_key_has_no_tap(self):
        self.assertEqual("-", Finger(random.Random(1)).types("don't", "don't").split(";")[3])


class Sets(unittest.TestCase):
    def test_habits_of_chat_are_no_slips(self):
        for typed, meant in (("tmrw", "tomorrow"), ("talkin", "talking"), ("sooo", "so"), ("dont", "don't")):
            self.assertFalse(Cases.is_slip(typed, meant), typed)
        for typed, meant in (("peole", "people"), ("nigjt", "night")):
            self.assertTrue(Cases.is_slip(typed, meant), typed)

    def test_an_apostrophe_is_one_however_it_was_kept(self):
        self.assertEqual("don't \"I'm\"", "don\x92t “I’m”".translate(STRAIGHT))

    def test_the_split_does_not_hang_on_how_a_sentence_is_written(self):
        # The hash is part of an agreement: another one would mix what is kept out with what is fitted.
        self.assertTrue(held_out("I didn’t know!") == held_out("i didn't know"))
        split = [held_out(f"sentence number {i}") for i in range(1000)]
        self.assertAlmostEqual(0.4, sum(split) / 1000, delta=0.05)


if __name__ == "__main__":
    unittest.main()
