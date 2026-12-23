#!/usr/bin/env python3
"""
The rules generate_corrections.py applies, on a fixture small enough to read: which pairs the benchmark's
split holds out, and which of the rest make the table.

    python -m unittest test_generate_corrections      (from tools/glide-dict; standard library only)
"""
import collections, hashlib, os, tempfile, unittest

from generate_corrections import (ASSETS, build_table, held_out, hunspell_forms, make_pairs, marked_lower, name_keys,
                                  parse_codespell, parse_wikipedia, prune_keys, refit, sightings, stem, write_table)
from generate_left_as_typed import read_table
from app_words import NEVER_WRITTEN

WIKIPEDIA = """\
Some prose about the list.
==The Machine-Readable List==
<pre>
abbout->about
neice->niece
thier->their
wich->which, witch
Febuary->February
eles->eels
</pre>
"""

# The benchmark's split of the list above: misspelling, corrections, family, share, reason.
SPLIT = [
    ["abbout", "about", "about", "table", "hash"],
    ["neice", "niece", "niec", "test", "hash"],
    ["thier", "their", "their", "table", "hash"],
    ["wich", "which, witch", "which", "table", "hash"],
    ["Febuary", "February", "february", "development", "hash"],
    ["eles", "eels", "eel", "table", "hash"],
]

CODESPELL = """\
abbout->about
neice->niece
neise->niece
neices->nieces
febuary->February
thier->their
wich->which
eles->else
fiel->feel, field, file, phial,
clas->class, disabled because of name clash in c++
ACI->ACPI
teh->the
wont->won't
ok->okay
alot->a lot
chirstmas->christmas
colur->colour
honour->honor
"""

WORDS = {"about": 240, "their": 230, "which": 235, "niece": 150, "nieces": 140, "February": 170, "eels": 130,
         "else": 200, "feel": 210, "class": 190, "won't": 200, "ok": 210, "okay": 220, "a": 250, "lot": 215,
         "Christmas": 190, "colour": 180, "honor": 180}

HUNSPELL_DIC = "7\nabout\ntheir\nwhich/S\nwont\nFebruary\nChristmas\nhonor\n"
HUNSPELL_GB_DIC = "8\nabout\ntheir\nwhich/S\nwont\nFebruary\nChristmas\ncolour\nhonour\n"
HUNSPELL_AFF = "SET UTF-8\nSFX S Y 1\nSFX S 0 s .\n"


class LeaveOut(unittest.TestCase):
    def setUp(self):
        self.wikipedia = parse_wikipedia(WIKIPEDIA)
        self.pairs = make_pairs(self.wikipedia, parse_codespell(CODESPELL), held_out(SPLIT, self.wikipedia))

    def held(self, source):
        return {p.typed: p.held for p in self.pairs if p.source == source and p.held}

    def test_wikipedia_pairs_in_a_held_share_are_left_out(self):
        self.assertEqual({"neice": "held out: share", "Febuary": "held out: share"}, self.held("wikipedia"))

    def test_codespell_pairs_sharing_a_held_misspelling_or_family_are_left_out(self):
        self.assertEqual({
            "neice": "held out: misspelling",      # the test share's own misspelling
            "febuary": "held out: misspelling",    # matched whatever its case in Wikipedia's list
            "neise": "held out: word family",      # another misspelling of the held-out niece
            "neices": "held out: word family",     # nieces is in niece's family
        }, self.held("codespell"))

    def test_families_are_the_benchmark_stems(self):
        self.assertEqual("niec", stem("niece"))
        self.assertEqual("niec", stem("nieces"))

    def test_a_split_of_another_revision_is_refused(self):
        with self.assertRaises(SystemExit):
            held_out(SPLIT[:-1], self.wikipedia)

    def test_without_a_split_nothing_is_held(self):
        pairs = make_pairs(self.wikipedia, parse_codespell(CODESPELL))
        self.assertFalse(any(p.held for p in pairs))


class Keep(unittest.TestCase):
    def setUp(self):
        wikipedia = parse_wikipedia(WIKIPEDIA)
        pairs = make_pairs(wikipedia, parse_codespell(CODESPELL), held_out(SPLIT, wikipedia))
        self.table, self.dropped = build_table(pairs, WORDS, hunspell_forms(HUNSPELL_DIC, HUNSPELL_AFF),
                                               hunspell_forms(HUNSPELL_GB_DIC, HUNSPELL_AFF))

    def test_the_table(self):
        self.assertEqual({
            "abbout": "about",          # both sources agree
            "thier": "their",
            "alot": "a lot",            # every word of the correction is in the list
            "chirstmas": "Christmas",   # written as the list spells it
        }, self.table)

    def test_what_each_rule_dropped(self):
        self.assertEqual(collections.Counter({
            "held out: share": 2,
            "held out: misspelling": 2,
            "held out: word family": 2,
            "not exactly one correction": 3,     # wich (Wikipedia), fiel, clas
            "misspelling not lower-case letters": 1,  # ACI
            "misspelling in the word list": 1,   # ok
            "misspelling accepted by Hunspell": 2,  # wont (en_US), honour (en_GB)
            "correction not in the word list": 1,   # teh: the fixture's list has no `the`
            "correction in a British-only spelling": 1,  # colur -> colour
            "another pair lists several corrections": 1,  # wich: codespell's one fix, Wikipedia's two
            "sources disagree": 2,               # eles: eels or else
        }), self.dropped)

    def test_hunspell_forms_expand_the_affix_rules(self):
        forms = hunspell_forms(HUNSPELL_DIC, HUNSPELL_AFF)
        self.assertIn("whichs", forms)
        self.assertNotIn("abouts", forms)


class Prune(unittest.TestCase):
    TABLE = {"segway": "segue", "carmel": "caramel", "gir": "git", "witho": "with", "teh": "the",
             "alway": "always", "grammer": "grammar", "dota": "data", "didi": "did"}
    WORDS = {"segue": 150, "caramel": 160, "git": 170, "girl": 240, "with": 254, "without": 245, "the": 255,
             "always": 250, "grammar": 200, "data": 230, "did": 250}

    def test_names_and_words_cut_short_go(self):
        table, dropped = prune_keys(self.TABLE, self.WORDS, {"Segway"}, set())
        self.assertEqual({"carmel": "caramel", "witho": "with", "teh": "the", "alway": "always",
                          "grammer": "grammar", "dota": "data"}, table)
        self.assertEqual(collections.Counter({
            "left out by hand": 1,       # didi
            "a name to Hunspell": 1,     # Segway
            "cut short of a word": 1,    # girl starts with gir, is one letter longer and commoner than git
        }), dropped)
        # `witho` stays: `without` is on its way, but rarer than the fix `with`. `alway` stays: the word it is
        # on its way to is its fix. `carmel` stays though the corpus writes it as a name: name_keys marks it, so
        # that only its lower-case typing is answered.

    def test_what_people_write_on_purpose_and_what_becomes_a_swear_word_go(self):
        table, dropped = prune_keys({"gettin": "getting", "dota": "data", "asshoel": "asshole"},
                                    {"getting": 240, "data": 230, "asshole": 150}, set(), set(),
                                    meant={"gettin"}, never={"asshole"})
        self.assertEqual({"dota": "data"}, table)
        self.assertEqual(collections.Counter({"written on purpose": 1, "a swear word": 1}), dropped)


class NameKeys(unittest.TestCase):
    TABLE = {"carmel": "caramel", "teh": "the", "grammer": "grammar", "dota": "data", "maybee": "maybe"}
    FORMS = {"carmel": {"Carmel": 21, "carmel": 3}, "teh": {"teh": 2},  # load_mid_sentence_forms' shape
             "grammer": {"Grammer": 1}, "dota": {"Dota": 3, "dota": 1}, "maybee": {"Maybee": 5}}
    WORDS = {"caramel": 160, "the": 255, "grammar": 200, "data": 230, "maybe": 240}

    def test_a_misspelling_the_corpus_writes_as_a_name_is_marked(self):
        # Carmel 21 of 24 sightings; `grammer` has one capitalised sighting (a title-cased heading, say), and
        # `dota` 3 of 4, under NAME_SHARE. Five of `Maybee` are too few to tell a name from the first word of a sentence.
        self.assertEqual({"carmel"}, name_keys(self.TABLE, self.FORMS, self.WORDS))
        self.assertEqual({"carmel", "maybee"}, name_keys(self.TABLE, {**self.FORMS, "maybee": {"Maybee": 10}}, self.WORDS))

    def test_a_typo_in_a_title_is_no_name(self):
        table, forms = {"institue": "institute"}, {"institue": {"Institue": 9}}
        self.assertEqual(set(), name_keys(table, forms, {"institute": 200}, is_name=lambda word: False))

    def test_the_mark_is_a_third_field(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "table.txt")
            write_table({"carmel": "caramel", "teh": "the"}, path, ["A header."], {"carmel"})
            with open(path, encoding="utf-8") as f:
                text = f.read()
            self.assertEqual("# A header.\ncarmel\tcaramel\tlower\nteh\tthe\n", text)
            self.assertEqual({"carmel"}, marked_lower(text))


class Refit(unittest.TestCase):
    TABLE = "# (ime/dict/en.json, sha256 " + "0" * 64 + ") and Hunspell\nalot\ta lot\nfebuary\tfebruary\tlower\n"

    def test_only_the_spelling_of_corrections_and_the_list_named_change(self):
        words = b'{"a": 250, "lot": 240, "February": 200}'
        text, changed, gone = refit(self.TABLE, words)
        self.assertEqual((1, 0), (changed, gone))
        self.assertEqual(["alot\ta lot", "febuary\tFebruary\tlower"], text.splitlines()[1:])
        self.assertIn(f"(ime/dict/en.json, sha256 {hashlib.sha256(words).hexdigest()}) and", text)

    def test_a_misspelling_the_list_holds_or_left_out_by_hand_goes(self):
        words = b'{"a": 250, "lot": 240, "February": 200, "alot": 130, "did": 250}'
        text, _, gone = refit(self.TABLE + "didi\tdid\n", words)
        self.assertEqual(2, gone)
        self.assertEqual(["febuary\tFebruary\tlower"], text.splitlines()[1:])

    def test_a_misspelling_left_as_typed_goes(self):
        text, _, gone = refit(self.TABLE, b'{"a": 250, "lot": 240, "February": 200}', {"alot"})
        self.assertEqual((1, ["febuary\tFebruary\tlower"]), (gone, text.splitlines()[1:]))

    def test_what_was_read_by_hand_comes_in_at_its_place(self):
        words = b'{"a": 250, "lot": 240, "bit": 220, "February": 200, "the": 255}'
        text, changed, gone = refit("# A header.\nfebuary\tFebruary\tlower\nteh\tthe\n", words)
        self.assertEqual((0, 0), (changed, gone))
        self.assertEqual(["# A header.", "abit\ta bit", "alot\ta lot", "febuary\tFebruary\tlower", "teh\tthe"],
                         text.splitlines())

    def test_a_correction_the_list_lacks_takes_a_whole_run(self):
        with self.assertRaises(ValueError):
            refit(self.TABLE, b'{"a": 250, "lot": 240}')


class Sightings(unittest.TestCase):
    FORMS = {"rn": {"RN": 12, "rn": 5}, "eu's": {"EU's": 40}, "eu’s": {"EU’s": 3}, "i": {"I": 10, "i": 2},
             "zeus": {"Zeus": 17, "ZeuS": 3, "zeus": 2}}

    def test_all_capitals_are_counted_apart(self):
        self.assertEqual((0, 5, 12, 17), sightings(self.FORMS, "rn"))
        self.assertEqual((0, 0, 43, 43), sightings(self.FORMS, "eu's"))  # `’` read as `'`, the `'s` aside
        self.assertEqual((10, 2, 0, 12), sightings(self.FORMS, "i"))     # one letter is not all capitals
        self.assertEqual((17, 2, 0, 22), sightings(self.FORMS, "zeus"))  # nor is a capital inside a word


class FinishedTable(unittest.TestCase):
    """en_corrections.txt as it ships."""

    @classmethod
    def setUpClass(cls):
        with open(os.path.join(ASSETS, "en_corrections.txt"), encoding="utf-8") as f:
            cls.fixes = {line.split("\t")[0]: line.rstrip("\n").split("\t")[1] for line in f if not line.startswith("#")}

    def test_it_changes_nothing_people_write_on_purpose(self):
        self.assertEqual(set(), self.fixes.keys() & read_table()[0])
        self.assertEqual([], [w for w in ("reallly", "realllly", "freee") if w in self.fixes], "drawn out on purpose")

    def test_it_writes_no_swear_word(self):
        self.assertEqual([], [w for w, fix in self.fixes.items() if NEVER_WRITTEN & set(fix.lower().split())])

    def test_it_holds_common_misspellings(self):
        for typed, fix in (("recieve", "receive"), ("definately", "definitely"), ("tommorow", "tomorrow"), ("incase", "in case"),
                           ("alot", "a lot"), ("abit", "a bit")):
            self.assertEqual(fix, self.fixes.get(typed))


if __name__ == "__main__":
    unittest.main()
