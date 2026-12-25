#!/usr/bin/env python3
"""
Words the app's own code names, read out of it, so that the generators and the keyboard cannot disagree: those the
keyboard never offers and never writes (OffensiveWords.kt), of which none goes into the word list or becomes a
correction, and the spellings of chat (ChatSpellings.kt), which are nobody's slip and take no capital. Nothing to run
here.
"""
import os, re

CODE = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "app", "src", "main", "kotlin", "dev",
                    "patrickgold", "florisboard", "ime", "nlp", "latin")


def read_sets(text: str) -> tuple[frozenset, frozenset]:
    """(never brought up, never written though it may be offered), from the Kotlin source [text]."""
    found = {name: frozenset(words.split())
             for name, words in re.findall(r'val (\w+) = words\(\s*"""(.*?)"""', text, re.DOTALL)}
    return found["SWEAR_WORDS"] | found["PORN"] | found["SLURS"], found["NEVER_WRITTEN"]


def read_chat(text: str) -> frozenset:
    """The spellings of chat, from the Kotlin source [text]."""
    return frozenset(re.findall(r'"([a-z]+)"', re.search(r"val SPELLINGS = setOf\((.*?)\)", text, re.DOTALL)[1]))


def read_source(name: str) -> str:
    """The Kotlin file [name] of the English corrector."""
    with open(os.path.join(CODE, name), encoding="utf-8") as f:
        return f.read()


NEVER_OFFERED, _ORDINARY = read_sets(read_source("OffensiveWords.kt"))
NEVER_WRITTEN = NEVER_OFFERED | _ORDINARY
CHAT_SPELLINGS = read_chat(read_source("ChatSpellings.kt"))
