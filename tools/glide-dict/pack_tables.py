#!/usr/bin/env python3
"""
Pack the word lists and English tables that ship in the APK into the form the keyboard reads.

    python3 tools/glide-dict/pack_tables.py

No arguments and nothing but the standard library. Run it after every change to a text table in bundled/ and commit
what it writes: the app reads only the packs, and PackedTablesTest fails while they and the text tables disagree.

The text tables are what the generators write and what is reviewed; they do not ship. Read on the phone they had to be
parsed into maps and lists: some 40 MB of memory for English, and on a slow phone several seconds in which no slip
was corrected. The packs are the arrays that PackedTables.kt searches, as they lie in memory, so reading one is
copying it.

    en_words.bin, de_words.bin   en.json, de.json
    en_context.bin               en_bigrams.txt, en_trigrams.txt, en_history_totals.txt, en_sentence_starts.txt
    en_fixes.bin                 en_corrections.txt, en_rare_forms.txt
    en_apostrophes.bin           en_apostrophe_windows.txt
    en_other_languages.bin       en_other_languages.txt

A pack is `KBT1`, a letter for its kind, and its sections one after the other, little-endian, without padding. What
follows from something before it is not written: strings and rows give their lengths and not where they start, and a
section as long as an earlier one gives no length. The reader takes the sections in the same order, and refuses a file
that ends too early or too late.

What a pack cannot hold stops the script with nothing written: a letter of a word list outside Latin-1, a frequency
above 255, a list that is not in the order of its frequencies, two words that differ only in case.
"""
import json, math, os, struct, sys, unicodedata

HERE = os.path.dirname(os.path.abspath(__file__))
PACKS = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "ime", "dict")
SOURCES = os.path.join(HERE, "bundled")

MAGIC = b"KBT1"

START = "<s>"  # what stands for the word before the first of a sentence

SMALL, CAPITAL, SPELLED_OUT = 0, 1, 2  # how a word is written, against its key

# LetterModel's: the letters and the edge of a word, how many sightings the shorter history is worth, a byte's step.
SYMBOLS, EDGE, PRIOR, STEP = 27, 26, 5.0, 1.0 / 12


class Refused(Exception):
    """A table holds something a pack cannot."""


def need(condition, message):
    if not condition:
        raise Refused(message)


class Pack:
    """The bytes of one file, section by section."""

    def __init__(self, kind):
        self.data = bytearray(MAGIC + kind)

    def numbers(self, code, values, what):
        try:
            self.data += struct.pack(f"<{len(values)}{code}", *values)
        except struct.error:
            raise Refused(f"{what}: a number does not fit ({min(values)} to {max(values)})") from None

    def count(self, value):
        self.numbers("i", [value], "a count")

    def bytes(self, values, what):
        self.numbers("B", values, what)

    def shorts(self, values, what):
        self.numbers("H", values, what)

    def ints(self, values, what):
        self.numbers("i", values, what)

    def strings(self, strings, what, encoding="utf-8"):
        """How many, the length of each in bytes, and their bytes. Those the reader searches come sorted."""
        encoded = []
        for s in strings:
            try:
                encoded.append(s.encode(encoding))
            except UnicodeEncodeError:
                raise Refused(f"{what}: {s!r} has a letter outside {encoding}") from None
        self.count(len(encoded))
        self.bytes([len(e) for e in encoded], f"{what}: the length of a word")
        self.data += b"".join(encoded)

    def rows(self, rows, what):
        """The length of each row, and their numbers, rising within a row, one row after the other."""
        self.shorts([len(row) for row in rows], f"{what}: the length of a row")
        self.shorts([number for row in rows for number in row], what)


def by_bytes(words):
    """The words once each, in the order of their UTF-8 bytes, which is how the reader searches them."""
    return sorted(set(words), key=lambda w: w.encode())


def places(words, what):
    need(len(words) < 0x10000, f"{what}: {len(words)} words are more than 16 bits can number")
    return {w: i for i, w in enumerate(words)}


# ---------------------------------------------------------------------------------------- reading the text tables

def counted(text):
    """`key<TAB>count` lines (NgramIndex's format) as a dict from the key's words."""
    table = {}
    for line in text.split("\n"):
        if line and not line.startswith("#"):
            key, count = line.split("\t")
            words = tuple(key.split(" "))
            need(words not in table, f"{key!r} is counted twice")
            table[words] = int(count)
    return table


def corrections(text):
    """en_corrections.txt: misspelling -> correction, and the misspellings answered only in lower case."""
    fixes, lower_only = {}, set()
    for line in text.split("\n"):
        if line and not line.startswith("#"):
            typed, fix, *flag = line.split("\t")
            need(typed == typed.lower() and typed not in fixes, f"the misspelling {typed!r} is no key, or a second one")
            need(flag in ([], ["lower"]), f"{typed!r} is marked {flag}, which means nothing")
            fixes[typed] = fix
            if flag:
                lower_only.add(typed)
    return fixes, lower_only


def listed(text):
    return [line for line in text.split("\n") if line and not line.startswith("#")]


# ---------------------------------------------------------------------------------------------------------- the packs

def letter_costs(keys):
    """
    How well each letter of a word follows the two before it, counted over [keys]: for every three letters what the third
    costs after the first two, in steps of STEP. What LetterModel counts where a list comes without them, number for
    number, so the sums are taken in its order.
    """
    triples = [0] * SYMBOLS ** 3
    for word in keys:
        if not word or not all("a" <= c <= "z" for c in word):
            continue
        history = EDGE * SYMBOLS + EDGE
        for letter in [ord(c) - ord("a") for c in word] + [EDGE]:
            triples[history * SYMBOLS + letter] += 1
            history = history % SYMBOLS * SYMBOLS + letter
    square = SYMBOLS * SYMBOLS
    pairs = [sum(triples[first * square + rest] for first in range(SYMBOLS)) for rest in range(square)]
    singles = [sum(pairs[first * SYMBOLS:(first + 1) * SYMBOLS]) for first in range(SYMBOLS)]
    costs = []
    for history in range(square):
        row = triples[history * SYMBOLS:(history + 1) * SYMBOLS]
        seen, before = sum(row), history % SYMBOLS
        for letter, count in enumerate(row):
            by_pair = (pairs[before * SYMBOLS + letter] + PRIOR / SYMBOLS) / (singles[before] + PRIOR)
            by_triple = (count + PRIOR * by_pair) / (seen + PRIOR)
            # Not round(), which takes a half to the even number, while Kotlin's roundToInt takes it upwards.
            costs.append(min(255, max(0, math.floor(-math.log(by_triple) / STEP + 0.5))))
    return costs


def pack_words(name, words):
    """
    A word list: each word's key sorted, and beside it its frequency, its place in the list and how it is written. Behind
    them what the list says about letters: which it uses, and how they follow each other.
    """
    frequencies = list(words.values())
    need(frequencies == sorted(frequencies, reverse=True), f"{name}: the list is not in the order of its frequencies")
    keys = sorted(words, key=str.lower)
    folded = [w.lower() for w in keys]
    for one, other in zip(folded, folded[1:]):
        need(one != other, f"{name}: {one!r} is listed twice, in small and in capital letters")
    # Its capital is no Latin-1, so typed letters and listed ones would no longer be compared the way Kotlin does.
    need(not any("\u00b5" in w for w in folded), f"{name}: a word with a micro sign")
    # The list goes from frequency to frequency, so a word's place among those as frequent as itself says where it is.
    first = {}
    for i, frequency in enumerate(frequencies):
        first.setdefault(frequency, i)
    place = {w: i - first[frequency] for i, (w, frequency) in enumerate(words.items())}
    case = [SMALL if word == key else CAPITAL if word == key[:1].upper() + key[1:] else SPELLED_OUT
            for word, key in zip(keys, folded)]
    # In the order they are met in, not sorted: the reader puts them into a hash set, whose own order hangs on that.
    letters = dict.fromkeys(c for w in words for c in w.lower() if unicodedata.category(c)[0] == "L")

    pack = Pack(b"W")
    pack.strings(folded, name, "latin-1")
    pack.bytes([words[w] for w in keys], f"{name}: a frequency")
    pack.shorts([place[w] for w in keys], f"{name}: a place")
    pack.bytes(case, f"{name}: a word's case")
    pack.strings([w for w, c in zip(keys, case) if c == SPELLED_OUT], name, "latin-1")
    pack.strings(["".join(letters)], f"{name}: the letters", "latin-1")
    pack.bytes(letter_costs(folded), f"{name}: how its letters follow each other")
    return pack.data


def pack_context(pairs, triples, totals, starts):
    """
    What follows a word and what follows two. A history of two words has a number of its own: its place among all of
    them, in the order of the first word and then the second, and the triples have a row for each. The start of a
    sentence is one more word that others follow.
    """
    for key, count in starts.items():
        table = pairs if len(key) == 2 else totals
        need(key[0] == START and key not in table, f"en_sentence_starts.txt: {' '.join(key)!r}")
        table[key] = count
    vocabulary = by_bytes(w for table in (pairs, triples, totals) for key in table for w in key)
    number = places(vocabulary, "the context tables")
    after = [{} for _ in vocabulary]
    for (first, second), count in pairs.items():
        after[number[first]][number[second]] = count
    histories = [{} for _ in vocabulary]
    singles = [0] * len(vocabulary)
    for key, count in totals.items():
        if len(key) == 1:
            singles[number[key[0]]] = count
        else:
            histories[number[key[0]]][number[key[1]]] = count
    third = {(one, two): {} for one, row in enumerate(histories) for two in sorted(row)}
    for (first, second, last), count in triples.items():
        row = third.get((number[first], number[second]))
        need(row is not None,
             f"en_history_totals.txt does not say how often {first!r} {second!r} is followed by a word")
        row[number[last]] = count

    pack = Pack(b"C")
    pack.strings(vocabulary, "the context tables")
    pack.ints(singles, "en_history_totals.txt")
    for rows, what in ((after, "en_bigrams.txt"), (histories, "en_history_totals.txt"),
                       (third.values(), "en_trigrams.txt")):
        rows = [sorted(row.items()) for row in rows]
        pack.rows([[word for word, _ in row] for row in rows], what)
        pack.ints([count for row in rows for _, count in row], what)
    return pack.data


def pack_fixes(fixes, lower_only, rare):
    """The misspelling table, and the words that are none although the list lacks them."""
    typed, targets = by_bytes(fixes), by_bytes(fixes.values())
    number = places(targets, "the corrections of en_corrections.txt")
    pack = Pack(b"F")
    pack.strings(typed, "en_corrections.txt")
    pack.shorts([number[fixes[t]] for t in typed], "en_corrections.txt")
    pack.bytes([t in lower_only for t in typed], "en_corrections.txt")
    pack.strings(targets, "en_corrections.txt")
    pack.strings(by_bytes(rare), "en_rare_forms.txt")
    return pack.data


def pack_apostrophes(windows):
    """The table behind the apostrophe pairs: the windows around the twenty forms."""
    pack = Pack(b"A")
    forms = by_bytes({"L": key[-1], "R": key[1], "S": key[2 % len(key)]}[key[0]] for key in windows)
    vocabulary = by_bytes(w for key in windows for w in key[1:])
    form, number = places(forms, "the forms"), places(vocabulary, "en_apostrophe_windows.txt")
    before, behind, around = [{} for _ in forms], [{} for _ in forms], [{} for _ in forms]
    for key, count in windows.items():
        if key[0] == "L":
            before[form[key[2]]][number[key[1]]] = count
        elif key[0] == "R":
            behind[form[key[1]]][number[key[2]]] = count
        else:
            around[form[key[2]]].setdefault(number[key[1]], {})[number[key[3]]] = count
    pack.strings(forms, "the forms")
    pack.strings(vocabulary, "en_apostrophe_windows.txt")
    for rows in (before, behind):
        rows = [sorted(row.items()) for row in rows]
        pack.rows([[word for word, _ in row] for row in rows], "en_apostrophe_windows.txt")
        pack.ints([count for row in rows for _, count in row], "en_apostrophe_windows.txt")
    # As with the triples: the word before a form makes a history, and each history has a row of the words after it.
    pack.rows([sorted(row) for row in around], "en_apostrophe_windows.txt")
    rows = [sorted(row[word].items()) for row in around for word in sorted(row)]
    pack.rows([[word for word, _ in row] for row in rows], "en_apostrophe_windows.txt")
    pack.ints([count for row in rows for _, count in row], "en_apostrophe_windows.txt")
    return pack.data


def pack_languages(text):
    """One row per spelling. Each unsigned short stores a language in five bits and a rank in eleven.

    English gets all eleven rank bits. In other languages 1024 marks a name in English, and 2047
    means the word can confirm a pair but has no rank for the sentence. See OtherLanguages.kt.
    """
    rows, languages = {}, set()
    for line in text.splitlines():
        if not line or line.startswith("#"):
            continue
        fields = line.split("\t")
        need(len(fields) in (2, 3), "expected a language and one or two word lists")
        code = fields[0]
        number = len(languages)
        need(code and code not in languages and number < 32, f"unexpected language {code!r}")
        need(number or code == "en", "English must come first")
        languages.add(code)
        seen = set()
        rank = 0
        for column, words in enumerate(fields[1:]):
            need(words, f"{code}: empty word list")
            for word in words.split(" "):
                key = word.lower()
                need(key.isascii() and key.isalpha() and key not in seen, f"{code}: invalid or duplicate word {word!r}")
                seen.add(key)
                if column:
                    need(number and word == key, f"{code}: unexpected supporting word {word!r}")
                    value = 2047
                elif word[0].isupper():
                    need(number and rank < 1023, f"{code}: invalid name rank")
                    value = 1024 + rank
                else:
                    need(rank < (1024 if number else 2048), f"{code}: too many ranked words")
                    value = rank
                    rank += 1
                rows.setdefault(key, []).append(number * 2048 + value)
    need(languages, "empty language table")
    keys = by_bytes(rows)
    pack = Pack(b"L")
    pack.count(len(languages))
    pack.strings(keys, "language words", encoding="ascii")
    pack.rows([rows[key] for key in keys], "language ranks")
    return pack.data


def packs(source):
    """Every pack that ships, by file name; [source] gives the text of a table."""
    return {
        "en_words.bin": pack_words("en.json", json.loads(source("en.json"))),
        "de_words.bin": pack_words("de.json", json.loads(source("de.json"))),
        "en_context.bin": pack_context(
            counted(source("en_bigrams.txt")), counted(source("en_trigrams.txt")),
            counted(source("en_history_totals.txt")), counted(source("en_sentence_starts.txt"))),
        "en_fixes.bin": pack_fixes(*corrections(source("en_corrections.txt")), listed(source("en_rare_forms.txt"))),
        "en_apostrophes.bin": pack_apostrophes(counted(source("en_apostrophe_windows.txt"))),
        "en_other_languages.bin": pack_languages(source("en_other_languages.txt")),
    }


def main():
    def source(name):
        with open(os.path.join(SOURCES, name), encoding="utf-8", newline="\n") as f:
            return f.read()

    try:
        made = packs(source)
    except Refused as refusal:
        sys.exit(f"pack_tables.py: {refusal}. Nothing was written.")
    for name, data in made.items():
        with open(os.path.join(PACKS, name), "wb") as f:
            f.write(data)
        print(f"{name:20} {len(data):>10,} bytes")


if __name__ == "__main__":
    main()
