#!/usr/bin/env python3
"""
Put into the English word list what english_words.py's sources lack: the words of en_added_words.tsv and the capitals of
en_added_capitals.tsv. The step after english_words.py, on its en.json, in place:

    python add_words.py            # both tables into en.json
    python add_words.py --undo     # en.json as english_words.py left it

A step of its own because english_words.py rebuilds the whole list from corpora of several gigabytes and accepts only
what they give again exactly; this needs the two tables and nothing else. Running it twice changes nothing.

Both tables are read by people and written by generators (generate_added_words.py, generate_capitals.py), which start
from the list without them. en_added_words.tsv holds `word<TAB>value<TAB>why`, the word spelt as the keyboard is to write
it. en_added_capitals.tsv holds `spelling before<TAB>spelling now<TAB>why`, for words the list has already.

When a table changes, undo the old one first: a word it no longer names would stay. The generators do (rewrite()).
"""
import argparse, json, os

from generate_corrections import TABLES

HERE = os.path.dirname(os.path.abspath(__file__))
LIST = os.path.join(TABLES, "en.json")
WORDS = os.path.join(HERE, "en_added_words.tsv")
CAPITALS = os.path.join(HERE, "en_added_capitals.tsv")


def read_table(path: str) -> list:
    """The rows of a table: three cells a line, lines with # are its header."""
    rows = []
    with open(path, encoding="utf-8") as f:
        for number, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if line and not line.startswith("#"):
                cells = line.split("\t")
                if len(cells) != 3 or not all(cells):
                    raise SystemExit(f"error: {os.path.basename(path)}, line {number}: {line!r}")
                rows.append(cells)
    return rows


def write_table(path: str, header: str, rows) -> None:
    with open(path, "w", encoding="utf-8") as f:
        f.writelines(f"# {line}".rstrip() + "\n" for line in header.strip().split("\n"))
        f.writelines("\t".join(map(str, row)) + "\n" for row in rows)


def read_words(path: str = WORDS) -> dict:
    """Added word, as spelt, to its value."""
    return {word: int(value) for word, value, _ in read_table(path)}


def read_capitals(path: str = CAPITALS) -> dict:
    """Spelling before to spelling now."""
    return {before: now for before, now, _ in read_table(path)}


def applied(words: dict, added: dict, capitals: dict) -> dict:
    """[words] (spelling to value, most frequent first) with both tables put in. A word that is in the list already is
    left as it is, so that applying twice is applying once."""
    out = [(capitals.get(word, word), value) for word, value in words.items()]
    known = {word.lower() for word, _ in out}
    new = [(word, value) for word, value in added.items() if word.lower() not in known]
    # Behind the words of the same value, which the counts of whole corpora put there.
    return dict(sorted(out + new, key=lambda entry: -entry[1]))


def undone(words: dict, added: dict, capitals: dict) -> dict:
    """[words] without what the tables put in: the other way round from applied()."""
    before = {now: was for was, now in capitals.items()}
    return {before.get(word, word): value for word, value in words.items() if word not in added}


def read_list(path: str = LIST) -> dict:
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def with_capitals() -> frozenset:
    """The words en.json writes with a capital, in lower case."""
    return frozenset(w.lower() for w in read_list() if w != w.lower())


def write_list(words: dict, path: str = LIST) -> None:
    with open(path, "w", encoding="utf-8") as f:
        json.dump(words, f, ensure_ascii=False, separators=(",", ":"))


def list_before() -> dict:
    """The list as english_words.py left it, whether the tables are in it or not."""
    return undone(read_list(), read_words(), read_capitals())


def rewrite(path: str, header: str, rows: list) -> dict:
    """Puts [rows] in the place of the table at [path], in the file and in the list, and returns the new list."""
    words = list_before()
    write_table(path, header, rows)
    words = applied(words, read_words(), read_capitals())
    write_list(words)
    return words


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--undo", action="store_true", help="take them out again")
    a = ap.parse_args()
    before = list_before()
    words = before if a.undo else applied(before, read_words(), read_capitals())
    write_list(words)
    print(f"{LIST}: {len(words)} words, {len(words) - len(before)} of them added")


if __name__ == "__main__":
    main()
