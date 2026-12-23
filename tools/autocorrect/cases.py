#!/usr/bin/env python3
"""
Make the typing that the English corrector's weights are fitted to: words with a slip, each with the word that was
meant, and right words the list lacks, which must stay. Each comes with the text before it and with its taps.

    python3 -I cases.py cases.tsv [--sources dist]

Then the keyboard's own code types them and writes down the evidence it weighed, and fit.py fits the weights. README.md
has the three commands, and says where each source comes from and under which licence.

The sources are downloaded once into --sources, which git ignores. None of them is committed, nor is a file made from
them: some name no licence. What goes into the app is the few dozen numbers fit.py prints.

Real slips weigh most (`ite`, `tweet`, `human`): the rest are slips of the usual kinds put into sentences, for the
kinds and lengths the real ones are too few to show. Real typing comes without taps, so taps are drawn from how far
from the key's centre fingers land (OFF_X, OFF_Y), for a slip around the key that was meant.

Sentences whose hash falls into the last two fifths are left out ([held_out]), and so are single misspelt words: they
are kept for judging the fit elsewhere, and a fit that has seen them could not be judged by them.

Standard library only.
"""
import argparse
import bz2
import collections
import csv
import hashlib
import json
import random
import re
import sys
import unicodedata
import urllib.request
from pathlib import Path

ASSETS = Path(__file__).resolve().parents[2] / "app/src/main/assets/ime/dict"
TATOEBA = "https://downloads.tatoeba.org/exports/per_language/{0}/{0}_sentences.tsv.bz2"
CENSUS = "https://www2.census.gov/topics/genealogy/1990surnames/"
SOURCES = {
    "eng.tsv.bz2": TATOEBA.format("eng"),
    **{f"{lang}.tsv.bz2": TATOEBA.format(lang) for lang in ("deu", "spa", "fra", "ita", "nld", "por")},
    "spell-errors.txt": "https://norvig.com/ngrams/spell-errors.txt",
    "dist.female.first": CENSUS + "dist.female.first",
    "dist.male.first": CENSUS + "dist.male.first",
    "dist.all.last": CENSUS + "dist.all.last",
    # The shared task of W-NUT 2015 and the phone typing study have to be fetched by hand (README.md).
    "lexnorm.json": None,
    "typing-sentences.csv": None,
    "typing-tests.csv": None,
}

# ── The keyboard, as Dictate draws it on a phone held upright, in key widths ──────────────────────────────────────────

PITCH, ROW = 1.114, 1.62
KEYS = {
    letter: (x0 + i * PITCH, y * ROW)
    for y, (x0, row) in enumerate([(0.614, "qwertyuiop"), (1.125, "asdfghjkl"), (2.325, "zxcvbnm")])
    for i, letter in enumerate(row)
}
SPACE_BAR = (4.08, 2.6 * ROW, 8.3, 3.4 * ROW)
# How far from a key's centre taps land, one person's as a whole and each tap: standard deviations in key widths.
# About what Azenkot and Zhai (MobileHCI 2012) and later studies of thumbs on phones measured. One tap in ten goes
# twice as far astray: a slip often lands well inside the other key, and a fit that has not seen it would call a tap
# there a sure one.
HAND, OFF_X, OFF_Y = 0.07, 0.26, 0.26

LETTERS = "abcdefghijklmnopqrstuvwxyz"
# What stands around words.
MARKS = "\"().,!?;:"
# What the study's sentences hold where an apostrophe was lost: `that s`.
ENDINGS = {"s", "t", "d", "m", "ll", "re", "ve"}
# Quotation marks as phones write them, some of which the study kept as the control characters of Windows-1252.
STRAIGHT = str.maketrans({**dict.fromkeys("‘’\x91\x92", "'"), **dict.fromkeys("“”\x93\x94", '"')})
WORD = re.compile(r"[A-Za-z]+(?:['’][A-Za-z]+)*")


def apart(a, b):
    """The squared distance of two keys."""
    return (KEYS[a][0] - KEYS[b][0]) ** 2 + (KEYS[a][1] - KEYS[b][1]) ** 2


BESIDE = {a: [b for b in KEYS if b != a and apart(a, b) < 1.5] for a in KEYS}
AROUND = {a: [b for b in KEYS if b != a and apart(a, b) < 3.6] for a in KEYS}


# The letters right above the space bar, which a space comes out as when the thumb lands too high.
ABOVE_SPACE = [a for a in KEYS if KEYS[a][1] == 2 * ROW and SPACE_BAR[0] <= KEYS[a][0] <= SPACE_BAR[2]]


def key_at(x, y):
    """The key whose centre is nearest, as the keyboard's own keys share the space between them."""
    return min(KEYS, key=lambda k: (KEYS[k][0] - x) ** 2 + ((KEYS[k][1] - y) * PITCH / ROW) ** 2)


class Finger:
    """One person's taps."""

    def __init__(self, rng):
        self.rng = rng
        self.dx, self.dy = rng.gauss(0, HAND), rng.gauss(0, HAND)

    def at(self, aimed):
        x, y = KEYS[aimed]
        far = 2 if self.rng.random() < 0.1 else 1
        return x + self.dx + self.rng.gauss(0, far * OFF_X), y + self.dy + self.rng.gauss(0, far * OFF_Y)

    def hitting(self, key, aimed):
        """A tap that types [key] though [aimed] was meant; in the middle of [key] when no finger goes that far."""
        if key == aimed or key in AROUND[aimed]:
            for _ in range(400):
                x, y = self.at(aimed)
                if key_at(x, y) == key:
                    return x, y
        for _ in range(50):
            x, y = self.at(key)
            if key_at(x, y) == key:
                return x, y
        return KEYS[key]

    def missing_space(self, key):
        """A tap that types [key] though the middle of the space bar below it was aimed at."""
        middle = (SPACE_BAR[1] + SPACE_BAR[3]) / 2
        while True:
            x = KEYS[key][0] + self.rng.uniform(-PITCH / 2, PITCH / 2)
            far = 2 if self.rng.random() < 0.1 else 1
            y = middle + self.dy + self.rng.gauss(0, far * OFF_Y)
            if key_at(x, y) == key and y < (middle + KEYS[key][1]) / 2:
                return x, y

    def types(self, typed, meant):
        """The taps of [typed], one entry a character, where [meant] was meant."""
        aims = line_up(typed.lower(), meant.lower())
        return ";".join(
            "%.2f,%.2f" % (self.missing_space(c) if aim == " " and c in ABOVE_SPACE else
                           self.hitting(c, aim if aim in KEYS else c)) if c in KEYS else "-"
            for c, aim in zip(typed.lower(), aims)
        )


def edit_table(a, b):
    """The edit distances of the beginnings of [a] and [b], two neighbours swapped counted once."""
    d = [[i + j if i * j == 0 else 0 for j in range(len(b) + 1)] for i in range(len(a) + 1)]
    for i in range(1, len(a) + 1):
        for j in range(1, len(b) + 1):
            other = 0 if a[i - 1] == b[j - 1] else 0.9 if b[j - 1] in AROUND.get(a[i - 1], ()) else 1
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + other)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
    return d


def distance(a, b):
    return edit_table(a, b)[-1][-1]


def line_up(typed, meant):
    """For each letter typed the one that was aimed at: itself where one was too many or two were swapped."""
    d = edit_table(typed, meant)
    aims = list(typed)
    i, j = len(typed), len(meant)
    while i and j:
        if i > 1 and j > 1 and typed[i - 1] == meant[j - 2] and typed[i - 2] == meant[j - 1] and \
                typed[i - 1] != typed[i - 2] and d[i][j] == d[i - 2][j - 2] + 1:
            i, j = i - 2, j - 2
        elif d[i][j] == d[i - 1][j] + 1:
            i -= 1
        elif d[i][j] == d[i][j - 1] + 1:
            j -= 1
        else:
            i, j = i - 1, j - 1
            aims[i] = meant[j]
    return aims


# ── What is kept out ──────────────────────────────────────────────────────────────────────────────────────────────────

def bucket(text):
    return int(hashlib.md5(text.encode()).hexdigest()[:8], 16) % 100


def held_out(sentence):
    plain = re.sub(r"[^a-z0-9]+", " ", sentence.replace("’", "'").lower().replace("'", "")).strip()
    return bucket("split:" + plain) >= 60


def word_held_out(word):
    return bucket("word:" + word.lower()) >= 60


# ── Slips ─────────────────────────────────────────────────────────────────────────────────────────────────────────────

def slip(rng, word, kind):
    """[word] with a slip of [kind] in it, or None where it can have none."""
    n = len(word)
    at = rng.randrange(n)
    if kind == "beside":
        return word[:at] + rng.choice(BESIDE[word[at]]) + word[at + 1:]
    if kind == "around":
        return word[:at] + rng.choice(AROUND[word[at]]) + word[at + 1:]
    if kind == "far":
        return word[:at] + rng.choice([c for c in LETTERS if c not in AROUND[word[at]] + [word[at]]]) + word[at + 1:]
    if kind == "left-out":
        # The first letter is seldom the one: people start a word right.
        at = rng.randrange(1, n) if rng.random() < 0.9 else 0
        return word[:at] + word[at + 1:] if n > 2 else None
    if kind == "twice":
        return word[:at + 1] + word[at] + word[at + 1:]
    if kind == "extra":
        # Most often a key brushed beside the one that was meant.
        c = rng.choice(BESIDE[word[at]] if rng.random() < 0.7 else LETTERS)
        return word[:at] + c + word[at:] if rng.random() < 0.5 else word[:at + 1] + c + word[at + 1:]
    if kind == "swapped":
        places = [i for i in range(n - 1) if word[i] != word[i + 1]]
        if not places:
            return None
        at = rng.choice(places)
        return word[:at] + word[at + 1] + word[at] + word[at + 2:]
    if kind == "two":
        first = slip(rng, word, rng.choice(["around", "left-out", "swapped", "twice"])) if n > 5 else None
        return first and slip(rng, first, rng.choice(["around", "around", "left-out", "swapped"]))
    raise ValueError(kind)


# ── The sets ──────────────────────────────────────────────────────────────────────────────────────────────────────────

class Cases:
    def __init__(self, sources, seed):
        self.sources = sources
        self.rng = random.Random(seed)
        self.listed = {w.lower().replace("’", "'") for w in json.loads((ASSETS / "en.json").read_text("utf-8"))}
        self.common = {
            w.lower() for w, f in json.loads((ASSETS / "en.json").read_text("utf-8")).items() if f >= 150
        }
        # What people are known to write for another word is no right word, even where somebody left it in a sentence.
        self.misspelt = {
            re.sub(r"\*\d+", "", error).strip().lower()
            for line in (sources / "spell-errors.txt").read_text("latin-1").splitlines()
            for error in line.partition(":")[2].split(",")
        }
        self.words = self.listed - ENDINGS
        self.rows = []
        self.counts = collections.Counter()

    def add(self, name, before, typed, meant, taps=True):
        """One case. Seven in eight were typed on the screen, the rest on a keyboard that leaves no taps."""
        if not typed or "\t" in before + typed + meant or typed == meant and typed in self.misspelt:
            return
        self.counts[name] += 1
        drawn = Finger(self.rng).types(typed, meant) if taps and self.rng.random() < 0.875 else ""
        # No more than the keyboard reads.
        before = before[-256:].replace("\n", "\\n")
        self.rows.append((f"{name}~{self.counts[name]}", name, before, typed, meant, drawn))

    def sentences(self, language="eng"):
        with bz2.open(self.sources / f"{language}.tsv.bz2", "rt", encoding="utf-8") as lines:
            out = [line.rstrip("\n").split("\t")[-1].replace("’", "'") for line in lines]
        out = [s for s in dict.fromkeys(out) if not held_out(s)]
        self.rng.shuffle(out)
        return out

    def places(self, sentences, first=0.2):
        """A place for a word in each sentence: the text before, and the word there. The first word one time in five."""
        for sentence in sentences:
            words = [m for m in WORD.finditer(sentence)]
            if len(words) < 3:
                continue
            m = words[0] if self.rng.random() < first else self.rng.choice(words)
            yield sentence[:m.start()], m.group()

    def simulated(self, sentences):
        """Slips of the usual kinds in the words of sentences."""
        places = self.places(sentences)
        for kind, n in (("beside", 3500), ("around", 5000), ("left-out", 3500), ("twice", 1500), ("extra", 1500),
                        ("swapped", 1800), ("far", 500), ("two", 1500)):
            while n:
                before, word = next(places)
                if word.lower() not in self.common or not word.isalpha() or len(word) < 2:
                    continue
                typed = slip(self.rng, word.lower(), kind)
                if not typed or len(typed) < 2 or typed in self.listed:
                    continue
                if word[0].isupper():
                    typed, word = typed.capitalize(), word
                self.add("slip-" + kind, before, typed, word)
                n -= 1

    def joined(self, sentences):
        """Two words with the space between them left out, or typed as a letter right above the space bar."""
        n = 2400
        for sentence in sentences:
            words = [m for m in WORD.finditer(sentence)]
            if len(words) < 3:
                continue
            i = self.rng.randrange(len(words) - 1)
            a, b = words[i], words[i + 1]
            if sentence[a.end():b.start()] != " " or not (a.group() + b.group()).isalpha():
                continue
            letter = self.rng.choice(ABOVE_SPACE) if n % 2 == 0 else ""
            typed = a.group() + letter + b.group().lower()
            if typed.lower() in self.listed:
                continue
            self.add("slip-space" if letter else "slip-joined", sentence[:a.start()], typed,
                     a.group() + " " + b.group())
            n -= 1
            if not n:
                return

    def misspellings(self, sentences):
        """How people spell words wrong (Birkbeck's list and others, collected by Norvig), put into sentences."""
        wrong = collections.defaultdict(list)
        for line in (self.sources / "spell-errors.txt").read_text("latin-1").splitlines():
            right, _, errors = line.partition(":")
            right = right.strip().lower()
            if right not in self.common or not right.isalpha() or len(right) < 3 or word_held_out(right):
                continue
            for error in errors.lower().replace(",", " ").split():
                error = re.sub(r"\*\d+", "", error)
                if error.isalpha() and error.isascii() and len(error) > 2 and error not in self.listed and \
                        distance(error, right) <= 3:
                    wrong[right].append(error)
        n = 5000
        used = collections.Counter()
        for sentence in sentences:
            here = [m for m in WORD.finditer(sentence) if m.group() in wrong and used[m.group()] < 8]
            if not here:
                continue
            m = self.rng.choice(here)
            used[m.group()] += 1
            self.add("human", sentence[:m.start()], self.rng.choice(wrong[m.group()]), m.group())
            n -= 1
            if not n:
                return

    def tweets(self):
        """
        W-NUT 2015: tweets with the plain spelling of every word that had another. Words the annotators left are meant
        as typed. A word they changed is a slip where no habit of chat explains it, and else says nothing. The keyboard
        has a table of its own for missing apostrophes.
        """
        for tweet in json.loads((self.sources / "lexnorm.json").read_text("utf-8")):
            typed, plain = tweet["input"], tweet["output"]
            if len(typed) != len(plain) or held_out(" ".join(typed)):
                continue
            before = ""
            for word, meant in zip(typed, plain):
                if word.isalpha() and word.isascii() and len(word) > 1 and word.lower() not in self.listed:
                    if word.lower() == meant:
                        self.add("tweet-right", before, word, word)
                    elif meant in self.listed and self.is_slip(word.lower(), meant):
                        self.add("tweet", before, word, meant.capitalize() if word.istitle() else meant)
                before += word + " "

    @staticmethod
    def is_slip(typed, meant):
        if len(typed) < 4 or distance(typed, meant) > 2 or re.search(r"(.)\1\1", typed):
            return False
        vowels = re.compile("[aeiou]")
        # tmrw, wrk; cryin, talkn; dat, dis; thru.
        return not (typed == meant.replace("'", "")
                    or vowels.sub("", typed) == vowels.sub("", meant) and len(typed) < len(meant)
                    or meant.endswith("ing") and typed.endswith(("in", "n"))
                    or typed.replace("d", "th", 1) == meant or meant.startswith(typed))

    def study(self):
        """
        What some 47,000 people left in the sentences they were asked to type on their own phones (Leino et al., ITE
        Typing dataset, 2024), with the words before as they had typed them. Their own keyboards had put right what they
        could.
        """
        with open(self.sources / "typing-sentences.csv", encoding="utf-8", newline="") as f:
            asked = {row["SENTENCE_ID"]: row["SENTENCE"].translate(STRAIGHT) for row in csv.DictReader(f)}
        with open(self.sources / "typing-tests.csv", encoding="utf-8", newline="") as f:
            for row in csv.DictReader(f):
                if self.counts["ite"] >= 20_000:
                    return
                sentence, wrote = asked.get(row["SENTENCE_ID"], ""), row["USER_INPUT"].translate(STRAIGHT)
                if not sentence or sentence == wrote or held_out(sentence):
                    continue
                self.compare(sentence, wrote)

    def compare(self, sentence, wrote):
        """Goes through both word by word and takes down each word the list lacks that is close to the one asked for."""
        asked = [word.strip(MARKS) for word in sentence.split()]
        place, before = 0, ""
        for word in wrote.split(" "):
            typed = word.strip(MARKS)
            near = range(max(0, place - 1), min(len(asked), place + 2))
            if not near:
                return
            # The word asked for here, or a neighbour where one was left out or typed twice before.
            at = min(near, key=lambda j: abs(j - place) + 2 * distance(typed.lower(), asked[j].lower()))
            unlisted = word.isalpha() and word.isascii() and word.lower() not in self.listed
            if typed == word and len(word) > 1 and unlisted:
                at = self.take_down(before, word, asked, at)
            place = at + 1
            before += word + " "

    def take_down(self, before, typed, asked, at):
        """One word of the study, and the place of the last word it stands for."""
        meant = asked[at]
        if typed.lower() == meant.lower():
            self.add("ite-right", before, typed, typed)
            return at
        for first in (at - 1, at):
            pair = asked[max(first, 0):first + 2]
            if len(pair) == 2 and all(word.lower() in self.words for word in pair) and \
                    distance(typed.lower(), " ".join(pair).lower()) <= 1:
                left_out = typed.lower() == "".join(pair).lower()
                self.add("ite-joined" if left_out else "ite-space", before, typed, " ".join(pair))
                return first + 1
        if distance(typed.lower(), meant.lower()) <= min(3, len(typed) // 2) and meant.lower() in self.listed:
            self.add("ite", before, typed, meant.capitalize() if typed.istitle() else meant)
        return at

    def right_words(self, sentences):
        """Words the list lacks and nobody mistyped."""
        rng = self.rng
        places = self.places(sentences, first=0.1)
        for sentence in sentences[:100_000]:
            for m in WORD.finditer(sentence):
                if m.group().isascii() and len(m.group()) > 1 and m.group().lower() not in self.listed:
                    self.add("text-right", sentence[:m.start()], m.group(), m.group())
        rare = [w for w in (ASSETS / "en_rare_forms.txt").read_text("utf-8").split() if w.isalpha() and w.islower()]
        for word in rng.sample(rare, 3000):
            self.add("rare-right", next(places)[0], word, word)
        no_noun = re.compile(".*(s|x|z|ch|sh|[^aeiou]y|ed|ing|ly)")
        plurals = [
            w + "s" for w in sorted(self.common)
            if len(w) > 3 and w.isalpha() and w + "s" not in self.listed and not no_noun.fullmatch(w)
        ]
        for word in rng.sample(plurals, 1500):
            self.add("plural-right", next(places)[0], word, word)
        self.names(places)

    def names(self, places):
        names = []
        for source, share in (("dist.female.first", 0.2), ("dist.male.first", 0.2), ("dist.all.last", 0.6)):
            rows = [line.split() for line in (self.sources / source).read_text("ascii").splitlines()]
            found = [r[0].capitalize() for r in rows[:12_000] if r[0].lower() not in self.listed]
            # The more usual ones first, but not only those.
            names += found[:int(5000 * share)]
        self.rng.shuffle(names)
        for i, name in enumerate(names[:4000]):
            before = next(places)[0]
            if i % 4 == 0:
                self.add("name-start-right", "", name, name)
            elif i % 4 == 1:
                self.add("name-small-right", before, name.lower(), name.lower())
            else:
                self.add("name-right", before, name, name)

    def foreign(self):
        """A sentence in another language, on the English keyboard, its accents left out."""
        for language in ("deu", "spa", "fra", "ita", "nld", "por"):
            n = 700
            for sentence in self.sentences(language)[:20_000]:
                plain = "".join(c for c in unicodedata.normalize("NFD", sentence) if not unicodedata.combining(c))
                words = [m for m in WORD.finditer(plain) if m.group().isalpha() and len(m.group()) > 1]
                m = self.rng.choice(words) if words and plain.isascii() else None
                if m and m.group().lower() not in self.listed:
                    self.add("foreign-right", plain[:m.start()], m.group(), m.group())
                    n -= 1
                    if not n:
                        break

    def half_typed(self, sentences):
        """Words not typed to their end yet, for which only the whole word is a good offer. To look at, not to fit."""
        n = 4000
        for before, word in self.places(sentences, first=0.1):
            if word.lower() in self.common and word.isalpha() and len(word) > 4:
                typed = word[:self.rng.randrange(3, len(word))]
                if typed.lower() not in self.listed:
                    self.add("half-typed", before, typed, word)
                    n -= 1
                    if not n:
                        return


def fetch(folder):
    folder.mkdir(parents=True, exist_ok=True)
    missing = [name for name, url in SOURCES.items() if url is None and not (folder / name).is_file()]
    if missing:
        sys.exit(f"put these into {folder} by hand, README.md says from where: {', '.join(missing)}")
    for name, url in SOURCES.items():
        path = folder / name
        if url is None or path.is_file():
            continue
        print("fetching", url, file=sys.stderr)
        part = path.with_suffix(path.suffix + ".part")
        with urllib.request.urlopen(url, timeout=60) as response, open(part, "wb") as out:
            while chunk := response.read(1 << 20):
                out.write(chunk)
        part.rename(path)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path)
    parser.add_argument("--sources", type=Path, default=Path(__file__).resolve().parent / "dist")
    parser.add_argument("--seed", type=int, default=20261222)
    args = parser.parse_args()
    fetch(args.sources)
    cases = Cases(args.sources, args.seed)
    english = cases.sentences()
    part = len(english) // 5
    cases.study()
    cases.tweets()
    cases.misspellings(english[:3 * part])
    cases.simulated(english[3 * part:4 * part])
    cases.joined(english[:part])
    cases.right_words(english[4 * part:])
    cases.foreign()
    cases.half_typed(english[part:2 * part])
    with open(args.out, "w", encoding="utf-8") as out:
        for letter, (x, y) in KEYS.items():
            out.write(f"#key\t{letter}\t{x:.3f}\t{y:.3f}\n")
        out.write("#space\t" + "\t".join("%.3f" % v for v in SPACE_BAR) + "\n")
        for row in cases.rows:
            out.write("\t".join(row) + "\n")
    print(" ".join(f"{name} {n}" for name, n in cases.counts.items()), file=sys.stderr)


if __name__ == "__main__":
    main()
