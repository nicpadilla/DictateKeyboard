#!/usr/bin/env python3
"""
What fit.py makes of evidence small enough to check by hand.

    python -m unittest test_fit      (from tools/autocorrect; standard library only)
"""
import json
import math
import random
import tempfile
import unittest
from pathlib import Path

import fit
from fit import Case, Choice, Model, bars, confidence, constants, read, solve, with_constants

FIXED = {"LONGEST": 12.0, "LONG_RARE_FORM": 7.0}


def case(options, meant, name="ite", weight=1.0):
    out = Case()
    out.id, out.set, out.options, out.meant = name, name, options, meant
    out.barred, out.edits = [False] * len(options), [1] * len(options)
    out.asks_more = [0] * len(options)
    out.no_context, out.weight = False, weight
    return out


class Fit(unittest.TestCase):
    WEIGHTS = {"AS_TYPED": 0.0, "FREQUENCY": 0.0}

    def test_finds_the_weights_typing_was_made_with(self):
        rng = random.Random(1)
        model = Model(self.WEIGHTS, FIXED)
        made_with = {"AS_TYPED": 2.0, "FREQUENCY": 1.5}
        cases = []
        for _ in range(4000):
            priors = [rng.uniform(0, 4) for _ in range(3)]
            odds = [made_with["AS_TYPED"]] + [made_with["FREQUENCY"] * p for p in priors]
            meant = rng.choices(range(4), [math.exp(o) for o in odds])[0]
            options = [model.option({"AS_TYPED": 1})] + [model.option({"FREQUENCY": p}) for p in priors]
            cases.append(case(options, meant))
        found = dict(zip(model.names, fit.fit(model, cases)))
        self.assertAlmostEqual(2.0, found["AS_TYPED"], delta=0.2)
        self.assertAlmostEqual(1.5, found["FREQUENCY"], delta=0.1)
        self.assertEqual(12.0, found["LONGEST"], "what stands outside the block stays")

    def test_solves_equations(self):
        self.assertEqual([1.0, 2.0], solve([[0.0, 1.0], [2.0, 1.0]], [2.0, 4.0]))

    def test_the_bar_rises_with_the_price_of_a_right_word(self):
        model = Model(self.WEIGHTS, FIXED)
        rng = random.Random(1)
        choices = []
        for name, middle in (("ite", 2.0), ("ite-right", -1.0)):
            for _ in range(2000):
                options = [model.option({}), model.option({})]
                choice = Choice(case(options, int(name == "ite"), name), model.values)
                choice.sure = rng.gauss(middle, 1.5)
                choices.append(choice)
        found = bars(choices, {"ite": 2000, "ite-right": 2000})
        self.assertGreater(found["CAUTIOUS_BAR"], found["BALANCED_BAR"])
        self.assertGreater(found["BALANCED_BAR"], found["AGGRESSIVE_BAR"])


class Reading(unittest.TestCase):
    SOURCE = f"""
    // {fit.START} to the end mark.
    private const val AS_TYPED = 3.0
    private const val AS_TYPED_LENGTH = -4.0
    private const val FREQUENCY = 1.0
    private const val LEFT_OUT = 0.5
    private const val MIS_HIT = 1.5
    // {fit.END}
    private const val LONGEST = 12
    private const val LONG_RARE_FORM = 7
    private const val AS_TYPED_FEW_LETTERS = 0.5
    private const val AS_TYPED_NAME = 1.0
"""
    ROW = {
        "id": "ite~1", "set": "ite", "meant": "The",
        "word": {"letters": 3, "apostrophe": False, "look": 0, "rare": False, "name": True, "half_known": False,
                 "made_of_words": False, "context": True, "unknown_before": 0, "written_before": False},
        "readings": [{"text": "the", "freq": 255, "chance": 0, "rival": True, "barred": False,
                      "loses_s": False, "small_for_name": False, "rare": False,
                      "slips": [1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0]}],
        "decision": {"confidence": 4 + 1.5 - (3 - 4 * 3 / 4 + 0.5 + 1)},
    }

    def rows(self, row):
        old, fixed = constants(self.SOURCE)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "evidence.jsonl"
            path.write_text(json.dumps(row))
            return read(path, Model(old, fixed))

    def test_reads_a_case_and_what_was_meant(self):
        (found,), total = self.rows(self.ROW)
        self.assertEqual((1, "ite", 1), (found.meant, found.set, total["ite"]))

    def test_every_slip_after_the_first_costs_a_missed_key(self):
        kinds = [0] * len(fit.SLIP_KINDS)
        kinds[fit.SLIP_KINDS.index("LEFT_OUT")], kinds[-1] = 1, 2
        found = fit.reading({**self.ROW["readings"][0], "slips": [*kinds, 3, 0]})
        self.assertEqual((3, -2), (found["LEFT_OUT"], found["MIS_HIT"]), "left out once, swapped twice")

    def test_a_missed_space_is_a_slip_like_the_others(self):
        two = {**self.ROW["readings"][0], "split": "joined"}
        self.assertEqual((1, 0), (fit.reading(two)["TWO_WORDS"], fit.reading(two)["MIS_HIT"]), "one of two slips")
        bare = fit.reading({**two, "slips": [0] * len(two["slips"])})
        self.assertEqual({"FREQUENCY", "CHANCE", "TWO_WORDS"}, set(bare))

    def test_refuses_evidence_of_other_sums(self):
        with self.assertRaises(SystemExit):
            self.rows({**self.ROW, "decision": {"confidence": 3.0}})

    def test_writes_numbers_and_nothing_else(self):
        out = with_constants(self.SOURCE, {"AS_TYPED": -1.25, "LONGEST": 99})
        self.assertIn("AS_TYPED = -1.25\n", out)
        self.assertIn("LONGEST = 12\n", out)
        self.assertEqual(self.SOURCE, out.replace("-1.25", "3.0"))

    def test_the_confidence_is_against_all_others(self):
        self.assertAlmostEqual(1.5 - math.log(2), confidence([1.0, 2.5, 1.0], 1))


if __name__ == "__main__":
    unittest.main()
