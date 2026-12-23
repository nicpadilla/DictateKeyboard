#!/usr/bin/env python3
"""
The words the keyboard never offers and never writes, read out of the app's own code (OffensiveWords.kt), so that the
generators and the keyboard cannot disagree: no word of the first set goes into the word list or becomes a correction.
Nothing to run here.
"""
import os, re

SOURCE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "kotlin", "dev",
                      "patrickgold", "florisboard", "ime", "nlp", "latin", "OffensiveWords.kt")


def read_sets(text: str) -> tuple[frozenset, frozenset]:
    """(never offered, never written though it may be offered), from the Kotlin source [text]."""
    found = {name: frozenset(words.split())
             for name, words in re.findall(r'val (NEVER_\w+) = words\(\s*"""(.*?)"""', text, re.DOTALL)}
    return found["NEVER_OFFERED"], found["NEVER_WRITTEN"]


with open(SOURCE, encoding="utf-8") as _f:
    NEVER_OFFERED, _ORDINARY = read_sets(_f.read())
NEVER_WRITTEN = NEVER_OFFERED | _ORDINARY
