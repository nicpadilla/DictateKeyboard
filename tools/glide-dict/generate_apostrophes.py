#!/usr/bin/env python3
"""
Generate the table behind the apostrophe pairs (keyboards project, October 2026): a word typed without its
apostrophe that is still a word, `were` in "Hello, were going" for `we're`. Ten pairs, a plain word and its
contraction: were/we're, its/it's, your/you're, well/we'll, lets/let's, cant/can't, wont/won't, ill/I'll,
hell/he'll, wed/we'd. Once the next word is typed, the keyboard weighs the two forms by how often each is seen with
the words around it, and puts the apostrophe back where the contraction leads by its pair's threshold
(`ApostrophePairs.kt`).

    python generate_apostrophes.py       en_apostrophe_windows.txt, from the Leipzig sentences
    python pack_tables.py                the pack the app reads

For each of the 20 forms, as the Leipzig packages eng_news_2024_1M, eng_web_2014_1M and eng-com_web-public_2018_1M
write it, how often it stands with the word before it (`L`), with the words before and after it (`S`) and with the
word after it (`R`); windows seen twice or more. A token marks a clause start in place of the word before: `<s>` at
the start of a sentence, `<c>` after `,` `;` `:`, a dash or an opening quote or bracket, `<g>` after a greeting
(hello, hi, hey...); `<ce>` marks a clause end in place of the word after. A form counts where the keyboard would
treat it as typed in lower case: written so, or capitalised at a sentence start. The fourth English package,
eng-ca_web_2020_1M, is left out on purpose: it is kept to try the thresholds on. Lines are `kind window<TAB>count`,
sorted (NgramIndex's format).

Source: the Leipzig Corpora Collection, CC BY — (c) Universitaet Leipzig / Saechsische Akademie der Wissenschaften
/ InfAI; Goldhahn, Eckart and Quasthoff, LREC 2012. Standard library only.
"""
import argparse, collections, gzip, io, os, re, sys, tarfile, unicodedata

from ngramcount import package_path

HERE = os.path.dirname(os.path.abspath(__file__))
# The text tables that ship, packed by pack_tables.py.
TABLES = os.path.join(HERE, "bundled")

PAIRS = [("were", "we're"), ("its", "it's"), ("your", "you're"), ("well", "we'll"), ("lets", "let's"),
         ("cant", "can't"), ("wont", "won't"), ("ill", "i'll"), ("hell", "he'll"), ("wed", "we'd")]
FORMS = {w for pair in PAIRS for w in pair}

# The packages counted: eng-ca_web_2020_1M is held out.
TRAIN = ["eng_news_2024_1M", "eng_web_2014_1M", "eng-com_web-public_2018_1M"]
MIN_COUNT = 2

# --------------------------------------------------------------------------------------------- tokens
# The keyboard (ApostrophePairs.kt) reads text the same way.

GREETINGS = {"hello", "hi", "hey", "hiya", "heya", "howdy"}
STARTS = ("<s>", "<c>", "<g>")
APOSTROPHES = str.maketrans({"\u2019": "'", "\u2018": "'", "\u02bc": "'", "\uff07": "'", "\u00b4": "'"})
BROKEN_APOSTROPHE = re.compile(r"(?<=[A-Za-z])\ufffd(?=[A-Za-z])")  # a ’ lost in Leipzig's text: it\ufffds
DASH_SPLIT = re.compile(r"(\u2014|\u2013|\u2015|-{2,})")
OPENERS = set("\"\u201c\u201e\u00ab([{<'")
CLOSERS = set("\"\u201d\u00bb)]}>")
CLAUSE = set(",;:.!?\u2026")
SENTENCE_END = set(".!?\u2026")
DASHES = {"-", "\u2014", "\u2013", "\u2015"}
WORD = re.compile(r"^[^\W\d_]+(?:['-][^\W\d_]+)*$")
# Sentences that may hold a form, before they are read token by token.
TARGET_HINT = re.compile(r"(?i)(?<![\w'])(?:were|its|your|well|lets|cant|wont|ill|hell|wed|"
                         r"we['\u2019\ufffd](?:re|ll|d)|it['\u2019\ufffd]s|you['\u2019\ufffd]re|"
                         r"let['\u2019\ufffd]s|can['\u2019\ufffd]t|won['\u2019\ufffd]t|i['\u2019\ufffd]ll|"
                         r"he['\u2019\ufffd]ll)(?![\w])")


def normalise(text: str) -> str:
    text = unicodedata.normalize("NFC", text)
    return BROKEN_APOSTROPHE.sub("'", text).translate(APOSTROPHES)


class Tok:
    __slots__ = ("core", "word", "opens", "ends_clause", "ends_sentence")

    def __init__(self, core, word, opens, ends_clause, ends_sentence):
        self.core, self.word = core, word
        self.opens, self.ends_clause, self.ends_sentence = opens, ends_clause, ends_sentence


def tokens(text: str) -> list:
    """Words of [text] (already normalised) with what surrounds them. A dash between words is a boundary, not a
    token: it ends the clause before it and starts the one after."""
    out = []
    pending_open = False
    for m in re.finditer(r"\S+", text):
        for piece in DASH_SPLIT.split(m.group(0)):
            if not piece:
                continue
            if piece in DASHES or DASH_SPLIT.fullmatch(piece) or set(piece) <= DASHES:
                if out:
                    out[-1].ends_clause = True
                pending_open = True
                continue
            t = piece
            opens = pending_open
            pending_open = False
            while t and (t[0] in OPENERS or t[0] in "*_~"):
                opens = opens or t[0] in OPENERS
                t = t[1:]
            ends_clause = ends_sentence = False
            while t:
                ch = t[-1]
                if ch in CLAUSE:
                    ends_clause = True
                    ends_sentence = ends_sentence or ch in SENTENCE_END
                elif ch in CLOSERS:
                    ends_clause = True
                elif ch not in "'*_~":  # a closing ' is a plural possessive as often as a quote: no boundary
                    break
                t = t[:-1]
            if not t:  # punctuation alone: a boundary
                if out and (ends_clause or opens):
                    out[-1].ends_clause = True
                    out[-1].ends_sentence = out[-1].ends_sentence or ends_sentence
                pending_open = pending_open or opens or ends_clause
                continue
            low = t.lower()
            out.append(Tok(t, low if WORD.match(low) else None, opens, ends_clause, ends_sentence))
    return out


def clause_marks(toks: list) -> tuple:
    """(the kind of clause start before i or None, sentence start before i, clause end after i)."""
    n = len(toks)
    cs, ss, ce = [None] * n, [False] * n, [False] * n
    for i, t in enumerate(toks):
        prev = toks[i - 1] if i else None
        ss[i] = prev is None or prev.ends_sentence
        if prev is None or prev.ends_sentence:
            cs[i] = "<s>"
        if prev is not None and prev.word in GREETINGS:
            cs[i] = "<g>"
        elif cs[i] is None and (prev.ends_clause or t.opens):
            cs[i] = "<c>"
        nxt = toks[i + 1] if i + 1 < n else None
        ce[i] = nxt is None or t.ends_clause or nxt.opens
    return cs, ss, ce


def context(toks: list, cs: list, ce: list, i: int) -> tuple:
    """(l1, r1) for the word at i: the word before and the word after, a clause start or end in their place, or
    None where no window can be formed."""
    w = [t.word for t in toks]
    l1 = cs[i] or w[i - 1]
    r1 = "<ce>" if ce[i] else w[i + 1]
    return l1, r1


def eligible(tok: Tok, sentence_start: bool) -> bool:
    """Whether the keyboard would treat this occurrence as the lower-case word typed: written in lower case, or
    capitalised at a sentence start (the capital is the keyboard's own), or I'll. All capitals, and a capital in
    mid-sentence (names, titles, "Wed" for Wednesday), are left alone, as the keyboard leaves them."""
    core = tok.core
    if core == core.lower():
        return True
    if tok.word == "i'll" and core in ("I'll",):
        return True
    return sentence_start and core[0].isupper() and core[1:] == core[1:].lower()


def windows(l1, r1, form: str) -> list:
    """The windows (kind, text) this context allows for [form]."""
    out = []
    if l1 is not None:
        out.append(("L", f"{l1} {form}"))
        if r1 is not None:
            out.append(("S", f"{l1} {form} {r1}"))
    if r1 is not None:
        out.append(("R", f"{form} {r1}"))
    return out


def leipzig_sentences(path: str):
    with tarfile.open(path, "r:gz") as tar:
        member = next(m for m in tar.getmembers() if m.name.endswith("-sentences.txt"))
        for raw in io.TextIOWrapper(tar.extractfile(member), encoding="utf-8", errors="replace"):
            sid, tab, text = raw.rstrip("\n").partition("\t")
            if tab and sid.isdigit():
                yield text


def count_package(path: str) -> collections.Counter:
    counts = collections.Counter()
    for text in leipzig_sentences(path):
        if not TARGET_HINT.search(text):
            continue
        toks = tokens(normalise(text))
        cs, ss, ce = clause_marks(toks)
        for i, t in enumerate(toks):
            if t.word in FORMS and eligible(t, ss[i] or t.opens):
                l1, r1 = context(toks, cs, ce, i)
                counts.update(windows(l1, r1, t.word))
    return counts


def generate(a):
    counts = collections.Counter()
    for pkg in a.train:
        sys.stderr.write(f"  counting {pkg}\n")
        counts.update(count_package(package_path(pkg, a.cache)))
    kept = sorted(f"{kind} {text}\t{n}" for (kind, text), n in counts.items() if n >= MIN_COUNT)
    header = [
        "# Window table for the apostrophe pairs (keyboards project): how often each of the 20 forms stands with the",
        "# word before it (L), the words before and after it (S) and the word after it (R), seen twice or more.",
        "# <s> sentence start, <c> clause start after punctuation, <g> after a greeting, <ce> clause end.",
        f"# Counted from the Leipzig Corpora Collection's {', '.join(a.train)}:",
        "# CC BY, (c) Universitaet Leipzig / Saechsische Akademie der Wissenschaften / InfAI; Goldhahn, Eckart and",
        "# Quasthoff, LREC 2012. Written by tools/glide-dict/generate_apostrophes.py.",
    ]
    write(a.out, header + kept)
    by_kind = collections.Counter(line.split(" ", 1)[0] for line in kept)
    print(f"{len(kept)} windows ({dict(by_kind)}) of {len(counts)} seen; {os.path.getsize(a.out)} bytes, "
          f"{gzip_size(a.out)} gzipped -> {a.out}")


# --------------------------------------------------------------------------------------------- main

def write(path: str, lines: list):
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def gzip_size(path: str) -> int:
    return len(gzip.compress(open(path, "rb").read(), 9))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--train", nargs="+", default=TRAIN, help="the Leipzig packages counted")
    ap.add_argument("--cache", default=os.path.join(HERE, "dist", "corpora"), help="where the packages are kept")
    ap.add_argument("--out", default=os.path.join(TABLES, "en_apostrophe_windows.txt"))
    generate(ap.parse_args())


if __name__ == "__main__":
    main()
