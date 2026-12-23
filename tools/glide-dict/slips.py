#!/usr/bin/env python3
"""
The slips a word can be typed with, by kind: what word_evidence.py and phone_slips.py both count over, so that a rate
measured by the one means the same slips the other adds up. Nothing to run here.
"""

ROWS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
SHIFT = (0, 0.5, 1.5)
KEYS = {c: (i + SHIFT[row], row) for row, letters in enumerate(ROWS) for i, c in enumerate(letters)}
VOWELS = "aeiou"

# The kinds of [slips], in the order a spelling two of them reach is counted under the first.
KINDS = ("swap", "undouble", "first", "last", "drop", "double", "near", "vowel", "extra")


def is_near(a: str, b: str) -> bool:
    """Whether the keys of [a] and [b] touch on a QWERTY keyboard."""
    (x, y), (u, v) = KEYS[a], KEYS[b]
    return a != b and (x - u) ** 2 + (1.3 * (y - v)) ** 2 <= 2.0


NEAR = {a: [b for b in KEYS if is_near(a, b)] for a in KEYS}


def slips(word: str) -> dict:
    """Every spelling one slip makes of [word], a to z only, with the slip's kind:

    `swap`, two letters the wrong way round; `undouble`, one of a double letter left out; `first`, `last` and `drop`,
    the first, the last or another letter left out; `double`, a letter typed twice; `near`, the key beside; `vowel`,
    another vowel; `extra`, a key beside hit as well.
    """
    n, out = len(word), {}
    for i in range(n - 1):
        if word[i] != word[i + 1]:
            out.setdefault(word[:i] + word[i + 1] + word[i] + word[i + 2:], "swap")
    for i, c in enumerate(word):
        twin = i > 0 and c == word[i - 1] or i + 1 < n and c == word[i + 1]
        out.setdefault(word[:i] + word[i + 1:],
                       "undouble" if twin else "first" if i == 0 else "last" if i == n - 1 else "drop")
        out.setdefault(word[:i] + c + word[i:], "double")
        for k in NEAR.get(c, ()):
            out.setdefault(word[:i] + k + word[i + 1:], "near")
        if c in VOWELS:
            for v in VOWELS:
                if v != c:
                    out.setdefault(word[:i] + v + word[i + 1:], "vowel")
    # Last: beside an `r`, a letter doubled is a key beside hit as well (`threee`), and doubling is what it was.
    for i, c in enumerate(word):
        for k in NEAR.get(c, ()):
            out.setdefault(word[:i] + k + word[i:], "extra")
            out.setdefault(word[:i + 1] + k + word[i + 1:], "extra")
    out.pop(word, None)
    return out


# People stop a word two to five letters before its end, at any length from five letters on: slips of their own.
CUT_FROM, CUT_LONGEST, CUT_LEAST, CUT_MOST = 5, 9, 2, 5


def cuts(word: str) -> dict:
    """The spellings [word] leaves when it is cut short, with (its length, up to CUT_LONGEST; the letters left out)."""
    if len(word) < CUT_FROM:
        return {}
    return {word[:-left]: (min(len(word), CUT_LONGEST), left)
            for left in range(CUT_LEAST, CUT_MOST + 1) if len(word) - left >= 3}
