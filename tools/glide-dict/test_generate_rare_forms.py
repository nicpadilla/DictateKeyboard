#!/usr/bin/env python3
"""
The rule generate_rare_forms.py applies, on a fixture small enough to read.

    python -m unittest test_generate_rare_forms      (from tools/glide-dict; standard library only)
"""
import unittest

from generate_rare_forms import rare_forms


class RareForms(unittest.TestCase):
    FORMS = {"civilize", "civilized", "Abelard", "Monday", "involvements", "practicum's", "visualizer", "Visualizer"}
    WORDS = {"civilized": 180, "visualizer": 150, "monday": 200}

    def test_long_letters_only_forms_the_list_lacks_in_any_case(self):
        self.assertEqual(["Abelard", "civilize", "involvements"], rare_forms(self.FORMS, self.WORDS, 7))
        # `civilized` and both spellings of `visualizer` are listed in some case; `Monday` is too short;
        # `practicum's` has an apostrophe. Shorter forms come in when asked for.
        self.assertIn("Monday", rare_forms(self.FORMS, {}, 6))


if __name__ == "__main__":
    unittest.main()
