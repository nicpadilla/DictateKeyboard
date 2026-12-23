#!/usr/bin/env python3
"""
Count how people slip on phones into `phone_slips.tsv`: how often each kind of slip (slips.py) is hit, how often a word
is cut short, how often the space between two words is missed, and which spellings were seen as slips. word_evidence.py works out from it how often a spelling the word
list lacks is hit by mistake, which decides whether it may be left alone (generate_left_as_typed.py).

    python phone_slips.py            # reads three files out of the study's archive over the network, 230 MB unpacked

Finished text is no help there: people put right what they see, and a key hit beside the one meant is some twenty times as
frequent at the keyboard as in what they send. The source is the ITE Typing dataset (Zenodo 12528163, CC BY 4.0): 46,755
people who typed English sentences shown to them on their own phones, with what the phone corrected. A typed word counts
where the sentence says which word was meant and the typist kept to it: the attempt has as many words as the sentence,
was typed letter by letter (no word from the suggestion bar), and has no more than 25 % wrong characters. Where the phone
corrected a word, what was typed before that is used. A missed space is counted in the attempts that are one word short.

Two fifths of the sentences are left out, by a hash of the sentence (held_out): the keyboard's benchmark keeps slips of
those for its last check, and a list that knew them would only be tested with itself.

What is counted is committed, since the archive is 7 GB: the rates, and the spellings seen as a slip twice or more.
Standard library only.
"""
import argparse, collections, csv, hashlib, io, os, re, sys, time, urllib.request, zipfile

from slips import KINDS, cuts, slips

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "phone_slips.tsv")
CACHE = os.path.join(HERE, "dist", "ite")
ARCHIVE = "https://zenodo.org/api/records/12528163/files/ite_typing_dataset.zip/content"
FILES = {
    "processed2020/english/sentences.csv": "506741069ee7f2b0238f8e9f4035677d762b6aa119641396af3d1db2dc059d2a",
    "ITE_words/ac_words_en.csv": "bbfff38259647e652f350c0c6821029c958adafbe245ece60e888953bcb01cc2",
    "processed2020/english/test_sections_labeled.csv": "d56f4ad9e083e5d49051de861f4a63270018d693e04c7dfbe2b045bf695b7e12",
}
MOST_WRONG = 25.0  # per cent of an attempt's characters
SHORT = 4          # words up to this long have rates of their own
SEEN_LEAST = 2


class Remote(io.RawIOBase):
    """A file on a server that serves parts of it, so that zipfile and pyarrow can read what they need and no more."""

    def __init__(self, url: str):
        self.at, self.received, self.url = 0, 0, url
        with self.get("bytes=0-0") as r:
            self.size, self.url = int(r.headers["Content-Range"].split("/")[1]), r.url

    def get(self, part: str):
        for wait in (5, 10, 20, 40, 0):
            try:
                request = urllib.request.Request(self.url, headers={"Range": part, "User-Agent": "word-list-generator"})
                return urllib.request.urlopen(request, timeout=120)
            except OSError:
                if not wait:
                    raise
                time.sleep(wait)

    def seekable(self): return True
    def readable(self): return True
    def tell(self): return self.at

    def seek(self, offset, whence=0):
        self.at = offset + (0, self.at, self.size)[whence]
        return self.at

    def readinto(self, buffer):
        if self.at >= self.size or not len(buffer):
            return 0
        with self.get(f"bytes={self.at}-{min(self.size, self.at + len(buffer)) - 1}") as r:
            data = r.read()
        buffer[:len(data)] = data
        self.at += len(data)
        self.received += len(data)
        return len(data)


def study_file(name: str) -> str:
    """The path of the study's [name], taken out of the archive once and checked against its hash."""
    member = next(m for m in FILES if m.endswith("/" + name))
    path = os.path.join(CACHE, name)
    if not os.path.isfile(path):
        os.makedirs(CACHE, exist_ok=True)
        sys.stderr.write(f"  GET {name} out of {ARCHIVE}\n")
        with zipfile.ZipFile(io.BufferedReader(Remote(ARCHIVE), 1 << 22)) as archive:
            with archive.open(member) as src, open(path + ".tmp", "wb") as out:
                while chunk := src.read(1 << 20):
                    out.write(chunk)
        os.replace(path + ".tmp", path)
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            digest.update(chunk)
    if digest.hexdigest() != FILES[member]:
        raise SystemExit(f"error: {name} has sha256 {digest.hexdigest()}, expected {FILES[member]}")
    return path


def plain(text: str) -> str:
    """[text] with one kind of apostrophe: the study's files hold Windows' (0x91, 0x92) and typographic ones."""
    return re.sub("[\x91\x92‘’]", "'", text)


def held_out(sentence: str) -> bool:
    """Whether the benchmark keeps [sentence] for its last check: its own split, by a hash of the sentence's words."""
    words = re.sub(r"[^a-z0-9]+", " ", plain(sentence).lower().replace("'", "")).strip()
    return int(hashlib.md5(("split:" + words).encode()).hexdigest()[:8], 16) % 100 >= 60


def bare(word: str) -> str:
    return word.strip('.,!?;:"()')


WORD = re.compile(r"[A-Za-z']+")


def counted(attempts, sentences: dict):
    """(attempt, words typed, words shown) for the [attempts] (rows of test_sections_labeled.csv) that say what was typed."""
    for row in attempts:
        sentence, text = sentences.get(row["SENTENCE_ID"], ""), plain(row["USER_INPUT"])
        if not sentence or not text or held_out(sentence):
            continue
        try:
            keys, predicted, wrong = float(row["KEYSTROKES"]), float(row["PREDICTION"]), float(row["ERROR_RATE"])
        except ValueError:
            continue
        if keys >= 0.92 * len(text) and predicted <= 0 and wrong <= MOST_WRONG:
            yield row["TEST_SECTION_ID"], text.split(), sentence.split()


def typed_words(attempts, sentences: dict, corrected: dict):
    """(typed, meant) in lower case, for each word of the [attempts] that says what was meant. [sentences]: id to sentence;
    [corrected]: attempt to (text until the word, typed, meant)."""
    for attempt, got, want in counted(attempts, sentences):
        if len(got) != len(want):
            continue
        before = {}
        for until, typed, meant in corrected.get(attempt, ()):
            at = len(until.split()) - 1
            if 0 <= at < len(want) and bare(want[at]) == bare(meant):
                before[at] = bare(typed)
        for i, (g, w) in enumerate(zip(got, want)):
            typed, meant = before.get(i, bare(g)), bare(w)
            if WORD.fullmatch(typed) and WORD.fullmatch(meant):
                yield typed.lower(), meant.lower()


def is_plain_word(word: str) -> bool:
    return word.isascii() and word.isalpha()


def missed_spaces(attempts, sentences: dict) -> tuple:
    """(spaces between two words that were to be typed, how many of them were missed and nothing else before them)."""
    spaces = missed = 0
    for _, got, want in counted(attempts, sentences):
        if len(want) - len(got) not in (0, 1):
            continue
        got, want = [bare(w).lower() for w in got], [bare(w).lower() for w in want]
        spaces += sum(is_plain_word(a) and is_plain_word(b) for a, b in zip(want, want[1:]))
        if len(got) < len(want):
            at = next((i for i, word in enumerate(got) if word != want[i]), None)
            missed += at is not None and got[at] == want[at] + want[at + 1] and is_plain_word(got[at])
    return spaces, missed


class Counts:
    """What [count] finds: the words; for each kind of slip and length how often a word could have been hit so and was;
    for each cut the words and the times; and the spellings seen as slips."""

    def __init__(self):
        self.words = 0
        self.chances, self.hits = collections.Counter(), collections.Counter()
        self.cut_chances, self.cut_hits = collections.Counter(), collections.Counter()
        self.seen = collections.Counter()
        self.spaces, self.missed = 0, 0


def count(pairs) -> Counts:
    out = Counts()
    meant_times, as_typed = collections.Counter(), collections.defaultdict(collections.Counter)
    for typed, meant in pairs:
        out.words += 1
        if typed != meant and is_plain_word(typed):
            out.seen[typed] += 1
        if is_plain_word(meant):
            meant_times[meant] += 1
            if typed != meant and is_plain_word(typed):
                as_typed[meant][typed] += 1
    for word, times in meant_times.items():
        length = "short" if len(word) <= SHORT else "long"
        for spelling, kind in slips(word).items():
            out.chances[kind, length] += times
            out.hits[kind, length] += as_typed[word][spelling]
        for spelling, key in cuts(word).items():
            out.cut_chances[key] += times
            out.cut_hits[key] += as_typed[word][spelling]
    return out


def table(counts: Counts) -> list:
    """The lines of phone_slips.tsv."""
    lines = [f"words\t{counts.words}"]
    for kind in KINDS:
        for length in ("short", "long"):
            chances = counts.chances[kind, length]
            if chances:
                lines.append(f"rate\t{kind}\t{length}\t{counts.hits[kind, length] / chances:.3e}")
    for (length, left), chances in sorted(counts.cut_chances.items()):
        lines.append(f"cut\t{length}\t{left}\t{counts.cut_hits[length, left] / chances:.3e}")
    if counts.spaces:
        lines.append(f"joined\t{counts.missed / counts.spaces:.3e}")
    lines += [f"seen\t{w}\t{n}" for w, n in sorted(counts.seen.items()) if n >= SEEN_LEAST]
    return lines


class PhoneSlips:
    """phone_slips.tsv, read."""

    def __init__(self, lines):
        self.words, self.rate, self.cut, self.joined, self.seen = 0, {}, {}, 0.0, {}
        for line in lines:
            what, *cells = line.rstrip("\n").split("\t")
            if what == "words":
                self.words = int(cells[0])
            elif what == "rate":
                self.rate[cells[0], cells[1]] = float(cells[2])
            elif what == "cut":
                self.cut[int(cells[0]), int(cells[1])] = float(cells[2])
            elif what == "joined":
                self.joined = float(cells[0])
            elif what == "seen":
                self.seen[cells[0]] = int(cells[1])

    def hits(self, words: dict, wanted=None) -> dict:
        """How often each spelling is hit where another word was meant, per word typed: over every word of [words]
        (word to its share of the text) what [slips] and [cuts] make of it, at these rates. Only the spellings in
        [wanted], where given: all of them are ten million."""
        out = collections.Counter()
        for word, share in words.items():
            length = "short" if len(word) <= SHORT else "long"
            for spelling, kind in slips(word).items():
                if wanted is None or spelling in wanted:
                    out[spelling] += share * self.rate.get((kind, length), 0.0)
            for spelling, key in cuts(word).items():
                if wanted is None or spelling in wanted:
                    out[spelling] += share * self.cut.get(key, 0.0)
        return out


def load() -> PhoneSlips:
    with open(OUT, encoding="utf-8") as f:
        return PhoneSlips(line for line in f if not line.startswith("#"))


HEADER = """\
How people slip on phones, counted from the ITE Typing dataset by tools/glide-dict/phone_slips.py; edit that, not this file.
Source: Katri Leino, ITE Typing dataset, Zenodo 2024, https://doi.org/10.5281/zenodo.12528163, CC BY 4.0,
https://creativecommons.org/licenses/by/4.0/ . Changed: counted, two fifths of the sentences left out.
words: typed words counted. rate: kind of slip, words of up to 4 letters or longer ones, how often it is hit where it can be.
cut: letters of the word (9: nine or more), letters left out at its end, how often. joined: how often the space between two
words is missed. seen: a spelling, how often it was a slip."""


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--out", default=OUT)
    a = ap.parse_args()

    def rows(name):
        return csv.DictReader(open(study_file(name), encoding="latin-1", newline=""))

    sentences = {r["SENTENCE_ID"]: plain(r["SENTENCE"]) for r in rows("sentences.csv")}
    corrected = collections.defaultdict(list)
    for r in rows("ac_words_en.csv"):
        corrected[r["TEST_SECTION_ID"]].append(
            (plain(r["CURRENT_INPUT"]), plain(r["TYPED_WORD"]), plain(r["ORIGINAL_WORD"])))
    counts = count(typed_words(rows("test_sections_labeled.csv"), sentences, corrected))
    counts.spaces, counts.missed = missed_spaces(rows("test_sections_labeled.csv"), sentences)
    lines = [f"# {h}" for h in HEADER.split("\n")] + table(counts)
    with open(a.out, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")
    sys.stderr.write(f"  wrote {a.out}: {counts.words} words, {sum(counts.seen.values())} slips, {len(lines)} lines\n")


if __name__ == "__main__":
    main()
