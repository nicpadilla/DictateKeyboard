#!/usr/bin/env python3
"""
What is known about a spelling the English word list may lack: how often people write it, in English and in other
languages, how often slips of listed words would put it there, how often phone typists hit it by mistake, which two words
it may be without the space between them, and which
dictionaries, lists of names and lists of misspellings know it. generate_left_as_typed.py and generate_added_words.py
decide by it.

    python word_evidence.py gettin teh davido        # prints what is known about each
    python word_evidence.py --rates                  # counts STANDING again

Two questions tell a word from a slip, and frequency alone answers neither: `teh` is frequent too.
  * Is it a word? How often it stands in text, against how often slips of listed words that nobody put right would put it
    there (Evidence.slips, at the rates of STANDING). A misspelling stands about as often as its rate says, a word far
    more often.
  * What does it cost to leave it alone? How often people writing English mean it (Evidence.used), against how often phone
    typists hit it by mistake (Evidence.hits, at the rates of phone_slips.tsv).

The sources are downloaded once into dist/evidence and checked against the hashes below. Two of them move: Wiktionary's
extract is made anew every week or two, and so is the copy of the first names; then the hash has to be renewed here, and
what it changes read. No source's text is copied into a table: they say how frequent or what kind of thing a spelling is.

  * GloVe's Twitter vectors (Stanford, PDDL 1.0): the 1.2 million commonest words of 2 billion tweets, in order. Only the
    order is used, as Zipf's law reads it (from_rank);
  * wordfreq (Robyn Speer, data CC BY-SA 4.0): word frequencies in eight kinds of English text until 2021, and the
    commonest words of 26 other languages;
  * OPUS OpenSubtitles 2024: the words of subtitles, with their spelling;
  * web_counts.py: English web pages of 2024 and 2025 (FineWeb, ODC-BY 1.0);
  * Wiktionary's English entries, as wiktextract reads them (CC BY-SA 4.0): what kind of word each spelling is;
  * first names of England and Wales (ONS, Open Government Licence v3) and surnames of the US census of 2000 (public
    domain, FiveThirtyEight's copy, CC BY 4.0);
  * the most read articles of the English Wikipedia, month by month (Wikimedia, CC0): the names of today, which every count
    of text is too old for;
  * the misspellings of Wikipedia and codespell (generate_corrections.py).

Standard library only, about 1 GB of memory.
"""
import argparse, collections, csv, gzip, hashlib, io, json, os, re, sys, time, unicodedata, urllib.request, zipfile
from typing import NamedTuple

import phone_slips
from generate_corrections import TABLES, source_pairs
from phone_slips import Remote
from slips import slips

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(HERE, "dist", "evidence")
WEB_COUNTS = os.path.join(HERE, "dist", "web_counts.tsv")

GLOVE = "https://huggingface.co/stanfordnlp/glove/resolve/1db2080b2d94def6e5b0386a523102f9d8849e9d/glove.twitter.27B.zip"
GLOVE_SHA256 = "a04914f7c687200d42d0d2a687b7f3b714022db2b0dcd67d3c55478457125b9f"  # of the words alone
WORDFREQ = "https://raw.githubusercontent.com/rspeer/wordfreq/912caf64b657478d1dff1138efdc078947d54bb1/wordfreq/data"
WORDFREQ_SHA256 = {
    "large_en": "dffae8066b78dce0a6667cf5f58e567054f902674667090a7ac8a8a44628b05c",
    "small_ca": "13fa468e915d70f3b2991244f71fa5c160ab1d097d3f084546b8a7f15e8a5f03",
    "small_cs": "213812b32ab2b2cdb626e5e1ced308d0d89e2990ae1eb5cf183c5e1f16d52940",
    "small_da": "80db682ff7bb30e7c8fd3e5dac2b9fe8c12faa206c45438f1a799a048ab10d8b",
    "small_de": "2115b5bb4adb671a3352555a480b9c2f5b03493e9f7e4047997361d62310017a",
    "small_es": "ff5853040f65bcc9cb3ed3721d1d09d4405389c1741ebbf529612220829ff5af",
    "small_fi": "7c33d07743908b9ae43347d96f60e4d1d30fa3529f59fdefcbf16441040183d7",
    "small_fil": "e18224d2efa12c3ca6e8eaee76ec4eae0cf4c437988545e8e8dae36a1a7a940d",
    "small_fr": "8fbbf619ff2e6ff5b3d99d41e69c105daf5795771ce8ef36529f210d571abe6e",
    "small_hu": "84130f74f9ea8f097bfb25d3778d03d26449dba255df7e60f42bbef463fdc582",
    "small_id": "6fd891027cd6395b5c038c0e6402fa7e107ffd8973f862053246b897beb1bcd3",
    "small_is": "2c4d79aa407c827278c145d394e4843c6ce3b7c7d56847fba548b9170def87a4",
    "small_it": "07a4355d735d9cc864ce9fe679d94a13dee4cefa2495b6b013ecdb214b231c66",
    "small_lt": "36ea5906d64376a4ad1eef03b4d03f5f86b374a50018a1ac7b45dc49dd8f2044",
    "small_lv": "fa1996db4bb977099205d4fb57aa9181f320573cab9ac477c89b90cf4a67c639",
    "small_ms": "dca0d42e666ae1998b74685963570d35407fb3d7c4a4796b21b3cd33954ffc1a",
    "small_nb": "f979e2d16f41758572ce8c3992047f015cbef65c012702a86e7c416ab8d83659",
    "small_nl": "ae0d64f10e9d11898b2b9481c0b20698ec40c79b8025edfdd70856bd593ad4b0",
    "small_pl": "95691a55cc2afe0719c11f187fe55a8956bef0654ec476e945af3c495b4aa285",
    "small_pt": "fe4e551f6da739583d66cd5ef4fca28a1ccfa2ae5a53a5cbf48aa73dd7c91e0c",
    "small_ro": "c17fe82952ed209bb45b95c56cb5c7f077ca921a84578c3807d48ddc1dd842e2",
    "small_sh": "aea3996335662bd8101383ba69d49123f7b5bc82d7f907f69f477d040bf74d89",
    "small_sk": "ed772a1d7efd8125d025b2ee21736cfcf186847e059ada62ea3fd7ecf4437a71",
    "small_sl": "68fa0bfb6c083e90cef397435832fd744f7e7a6b90e60319ab969fb266124ae1",
    "small_sv": "a7c52a3d3576db1b7d4280be47aafccabdc70f9a56c5a40bc94b9139e271adf6",
    "small_tr": "10980704ee3ac5b52f226579251905412a04ead57092a12182dd0b8be6a765df",
    "small_vi": "bde76e2846f38fc8f4ad5112493d524c0c7f5e5545072b4de773d0a83159f15f",
}
FILES = {
    "opus2024.freq.gz": ("https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2024/freq/en.freq.gz",
                         "6b34b6952cb3ecaf87f62beb74ece07613750cd4737a0cdb65afc060f600e4af"),
    "ons.csv": ("https://datahub.io/core/baby-names-england-wales/_r/-/data/baby-names.csv",
                "3a2aed92956b8da97b0247cdc52c566a5ea079118c6c23901eaf00dd1f0903fd"),
    "surnames.csv": ("https://raw.githubusercontent.com/fivethirtyeight/data/6d880e939ad3d11d94c137c911681b3cf718fd74"
                     "/most-common-name/surnames.csv",
                     "1498e6a40db61e5edcbd93d9dded9e5249e1a2e9db7571ecc8468c6d6e6acdf7"),
}
WIKTIONARY = "https://kaikki.org/dictionary/English/kaikki.org-dictionary-English.jsonl.gz"  # of 30 October 2026
WIKTIONARY_SHA256 = "4d03b6cba283744756c57ff661c2c6cbfe34fcf8ff513a966576cf7d97e91a99"

# The thousand most read articles of each month of the English Wikipedia.
VIEWS = "https://wikimedia.org/api/rest_v1/metrics/pageviews/top/en.wikipedia/all-access"
VIEWS_SHA256 = {
    "2024-12": "77a30b708218bb8a99268b4892a5f1ef568834c577eef08768646aba5fdf0314",
    "2025-01": "c018d69d964059726034a354108df84dcfcef05e41700b470f03fda4c781cc99",
    "2025-02": "97c2190bdfc7c6da9ef9ee9038251616e5c9ec62397a288cde56d0da8eeb954a",
    "2025-03": "31fe4fe6676b2d0975714e9d14f1af45346befd50c34d23701261978faf1b927",
    "2025-04": "acf344e69d5a6c4a014e1474f44fe0879c94ceddda5f09778cbca331fec27a96",
    "2025-05": "2e969c916309bcfbdb63ba1ba366fd2c4e2a9a63f1a371137b613d8dec780746",
    "2025-06": "0fcd1d04ace96c3638acc974794e67e31717f1fa1bdec1fe0e54fe5719467003",
    "2025-07": "b7312cde4b36c0eaee5d665bdda1e8391ef87aa67267740cdb588cfba9a6844f",
    "2025-08": "16805a2c08c6b8bb9b12ea96f4114983e0251b3eaee233f2f96571bd4cd705f6",
    "2025-09": "d90d594a8ef982cfe8356f4c7056d3cf9e753070937fa4a3a0036d172db4c156",
    "2025-10": "dccc7cfcbac57e328a6a7b852ceea3954179b37b6b1af4ba911eec9a7321aeef",
    "2025-11": "e0c56ae2d3f2ef6ace592a44f813b6441808fafc19a99b9bc90b3a8f714282be",
    "2025-12": "01a2562815d58f480ca0d4dd2a3ae8a983c516189cd8b664aad861e949e8b23a",
    "2026-01": "ef46e08a1d240615aa05273b2415ec1ebf25d39cf9b1fc70159ef9e08b54f1b0",
    "2026-02": "d4f0aaf07928e3dd573101d0c27854a150525d7d448ded5376030f6996dd33ca",
    "2026-03": "b34b28975545001b279c6242c963b4aa27c13daac4e20f271e0faf5dbaaf3018",
    "2026-04": "49e9f50564652de087d3c120198cd6f2e81dd400c3addfda740d48662eef731f",
    "2026-05": "b31eb799cca7ecc065abe155612e5ccf99ba7feead9eedca7755f46619e5f467",
    "2026-06": "9e44e9e0456ee7bb7a66b42a596a6fa5c1b9df2f5503874535d984b5c4d36495",
    "2026-07": "7242c0a3686ba9bad3e0cdd0b53c31adb3445e5081ef4214c414e9e4c8415776",
    "2026-08": "78284217bd772e8c1f160da21a0f749486e0dd544778779ee8788fbfa10da4f4",
    "2026-09": "3fc71a3986ae966d637cc00e15fe671086f71c1b4ea2c2329eb65e351af27683",
    "2026-10": "191d5eb9604fa30d69d3d9c1839d2f660aeeda408090dafecdae59f0bc7f6811",
    "2026-11": "b30f795dd43036451671381207f85280daaf90430a3bdc97183720a1812e76c3",
}
VIEWS_PAUSE = 15  # seconds between two requests: the server refuses more

# How often a slip of each kind (slips.py) is still there in tweets, per word that can take it, over the common words of
# seven letters or more, whose slips are seldom words of their own (standing_rates). Two are set by hand. `last` counts
# 1.1e-2, but most of that is no slip: a dropped g (`gettin`) and tweets cut off in mid-word. It is taken to be as
# frequent as another letter left out. And `swap`, 3.4e-4, is rounded up, to be on the safe side with `teh` and its kind.
STANDING = {"last": 2.0e-3, "undouble": 1.0e-2, "drop": 1.7e-3, "first": 1.1e-3, "double": 6.0e-4, "vowel": 4.6e-4,
            "swap": 5.0e-4, "near": 1.1e-4, "extra": 5.0e-5}

# Below this, slips say nothing: a spelling no listed word is one slip from is still somebody's slip.
LEAST_SLIPS = 1e-10

SPELLING = re.compile(r"[a-z]{2,20}")

# Another language's word: at least this common there, and this many times as common as in English.
FOREIGN_LEAST, FOREIGN_TIMES = 1e-5, 30
# A word the web counts hold on fewer pages may be one site's own.
WEB_PAGES = 5

# How much of what people write is first names, and how much is surnames: that times the share of people who bear a name is
# how often it is written. Half of the listed names borne by 2,000 children or 20,000 grown-ups are written at least so
# often, in every kind of text there is a count of.
NAMED = 3e-3


class Evidence(NamedTuple):
    """What is known about one spelling. Shares are of all words of that kind of text."""
    tweets: float = 0.0
    written: float = 0.0
    spoken: float = 0.0
    web: float = 0.0
    pages: int = 0
    abroad: float = 0.0          # the language where it is commonest
    slips: float = LEAST_SLIPS   # what slips nobody put right would make of it in text
    hits: float = 0.0            # how often phone typists hit it where another word was meant
    joined: float = 0.0          # how often they hit it for two words, the space between them missed
    seen: int = 0                # how many times the phone study saw it as a slip
    seen_share: float = 0.0      # the same, per word typed
    kinds: frozenset = frozenset()  # Wiktionary's, see kind_of
    given: int = 0               # children of that name in England and Wales
    surname: int = 0             # people of that name in the US
    borne: float = 0.0           # how often a name so many people bear is written, whatever the counts of texts say
    misspelling: bool = False    # on a list of misspellings

    @property
    def english(self) -> float:
        """How common it is in English text that is not tweets, which come in every language."""
        return max(self.written, self.spoken, self.web if self.pages >= WEB_PAGES else 0.0)

    @property
    def foreign(self) -> bool:
        return self.abroad >= FOREIGN_LEAST and self.abroad > FOREIGN_TIMES * self.english

    @property
    def used(self) -> float:
        """How often people writing English mean it. Tweets do not count for a word of another language."""
        return max(self.english, 0.0 if self.foreign else self.tweets, self.borne)

    @property
    def most(self) -> float:
        """How common it is anywhere but on the web, whose pages prove less."""
        return max(self.tweets, self.written, self.spoken)

    @property
    def is_borne(self) -> bool:
        """Whether a list of names says that people are called so."""
        return self.given >= 10 or self.surname >= 100

    @property
    def is_name(self) -> bool:
        return "name" in self.kinds or self.is_borne

    def is_word(self, times: float) -> bool:
        """The first question of the module's docstring: whether some text holds it [times] times as often as slips
        would put it there."""
        return self.most >= times * self.slips or self.pages >= WEB_PAGES and self.web >= times * self.slips


def folded(text: str) -> str:
    """[text] in lower case, without its accents: as it is typed on an English keyboard."""
    plain = "".join(c for c in unicodedata.normalize("NFD", text) if not unicodedata.combining(c)).lower()
    return plain.translate(str.maketrans("ıøł", "iol"))


def from_rank(rank: int) -> float:
    """The share of the text the word of that [rank] makes up, by Zipf's law, for a source that gives only the order."""
    return 0.09 / (rank + 2.7) ** 1.02


# ── Sources ───────────────────────────────────────────────────────────────────────────────────────────

def cached(name: str, sha256: str, make) -> str:
    """The path of dist/evidence/[name], checked against [sha256]; [make] writes it to a path where it is missing."""
    path = os.path.join(CACHE, name)
    if not os.path.isfile(path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        make(path + ".tmp")
        os.replace(path + ".tmp", path)
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            digest.update(chunk)
    if digest.hexdigest() != sha256:
        raise SystemExit(f"error: {name} has sha256 {digest.hexdigest()}, expected {sha256}")
    return path


def download(url: str):
    def make(path: str):
        sys.stderr.write(f"  GET {url}\n")
        request = urllib.request.Request(url, headers={"User-Agent": "word-list-generator"})
        with urllib.request.urlopen(request, timeout=120) as r, open(path, "wb") as f:
            while chunk := r.read(1 << 20):
                f.write(chunk)
    return make


def file_of(name: str) -> str:
    url, sha256 = FILES[name]
    return cached(name, sha256, download(url))


def glove_words(path: str):
    """Writes the words of GloVe's Twitter vectors, most frequent first, one a line. The archive is 1.5 GB; what is read
    is the start of each line of its smallest member."""
    sys.stderr.write(f"  GET the words of {GLOVE}\n")
    with zipfile.ZipFile(io.BufferedReader(Remote(GLOVE), 1 << 22)) as archive, open(path, "wb") as out:
        with archive.open("glove.twitter.27B.25d.txt") as vectors:
            for line in vectors:
                out.write(line.split(b" ", 1)[0] + b"\n")


def tweet_ranks() -> dict:
    ranks = {}
    with open(cached("glove_twitter_words.txt", GLOVE_SHA256, glove_words), encoding="utf-8", errors="replace") as f:
        for rank, line in enumerate(f, 1):
            word = line.rstrip("\n")
            if SPELLING.fullmatch(word):
                ranks.setdefault(word, rank)
    return ranks


def read_cbpack(blob: bytes):
    """What a msgpack [blob] of maps, lists, strings and small numbers holds: wordfreq's files, a list whose n-th entry
    after the header lists the words of frequency 10^(-n/100)."""
    at = 0

    def take(n: int) -> bytes:
        nonlocal at
        at += n
        return blob[at - n:at]

    def value():
        kind = take(1)[0]
        if kind < 0x80:
            return kind
        if kind < 0x90:
            return {value(): value() for _ in range(kind & 15)}
        if kind < 0xa0:
            return [value() for _ in range(kind & 15)]
        if kind < 0xc0:
            return take(kind & 31).decode()
        if kind in (0xcc, 0xcd, 0xce):
            return int.from_bytes(take({0xcc: 1, 0xcd: 2, 0xce: 4}[kind]), "big")
        if kind in (0xd9, 0xda):
            return take(int.from_bytes(take(kind - 0xd8), "big")).decode()
        if kind in (0xdc, 0xdd):
            return [value() for _ in range(int.from_bytes(take(2 if kind == 0xdc else 4), "big"))]
        raise ValueError(f"msgpack type {kind:#x}")

    return value()


def wordfreq(name: str):
    """(word, share of the text) of wordfreq's list [name]."""
    path = cached(f"wordfreq/{name}.msgpack.gz", WORDFREQ_SHA256[name], download(f"{WORDFREQ}/{name}.msgpack.gz"))
    with gzip.open(path) as f:
        _, *steps = read_cbpack(f.read())
    for step, words in enumerate(steps):
        for word in words:
            yield word, 10 ** (-step / 100)


def subtitle_counts() -> tuple:
    """(spelling to its count for each word of a to z, in lower case, that subtitles hold three times or more; count of
    everything)."""
    counts, total = collections.defaultdict(dict), 0
    with gzip.open(file_of("opus2024.freq.gz"), "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            number, _, spelling = line.strip().partition(" ")
            if not number.isdigit():
                continue
            total += int(number)
            spelling = spelling.strip()
            if int(number) >= 3 and SPELLING.fullmatch(spelling.lower()) and spelling.isascii():
                counts[spelling.lower()][spelling] = int(number)
    return dict(counts), total


def web_counts() -> tuple:
    """(word to (uses, pages, spelling to its uses inside sentences), words counted) of web_counts.py."""
    if not os.path.isfile(WEB_COUNTS):
        raise SystemExit(f"error: {WEB_COUNTS} is missing: run web_counts.py first")
    out = {}
    with open(WEB_COUNTS, encoding="utf-8") as f:
        total = int(next(f).split("\t")[1])
        for line in f:
            word, uses, pages, spelled = line.rstrip("\n").split("\t")
            if SPELLING.fullmatch(word):
                pairs = (s.rpartition(":") for s in spelled.split())
                out[word] = int(uses), int(pages), {s: int(n) for s, _, n in pairs}
    return out, total


# Wiktionary's labels, by what they make of a sense.
OLD = {"obsolete", "archaic", "historical"}
SHORT_FORMS = {"abbreviation", "initialism", "acronym"}
SLANG = {"slang", "informal", "colloquial", "Internet", "pronunciation-spelling", "eye-dialect", "AAVE", "neologism",
         "text-messaging"}
NONSTANDARD = {"nonstandard", "dialectal", "proscribed"}  # `eachother`, `accidently`: widespread, and slips all the same


def kind_of(entry: dict, sense: dict) -> str:
    """What one [sense] of a Wiktionary [entry] says its spelling is."""
    tags = set(sense.get("tags", ()))
    names = [c if isinstance(c, str) else c.get("name", "") for c in sense.get("categories", ())]
    if "misspelling" in tags or any("misspelling" in n.lower() for n in names):
        return "misspelling"
    if tags & OLD:
        return "old"
    if entry.get("pos") == "name":
        return "name"
    if tags & SHORT_FORMS:
        return "abbreviation"
    if tags & SLANG or any("slang" in n.lower() for n in names):
        return "slang"
    if tags & NONSTANDARD:
        return "nonstandard"
    return "word"


def written_small(entry: dict, sense: dict) -> bool:
    """Whether [sense] is a word of its own that is written in small letters: `bob`, a haircut, but not `gmail`, which
    Wiktionary has as another way of writing `Gmail`."""
    others = sense.get("alt_of", []) + sense.get("form_of", [])
    return entry["word"].islower() and kind_of(entry, sense) not in ("misspelling", "old", "name") and \
        all(other.get("word", "").islower() for other in others)


def wiktionary_kinds() -> dict:
    """Spelling to the kinds of its senses, and "small" where one of them is written in small letters. The extract is
    3.4 GB unpacked and read once, into a small table beside it."""
    small = os.path.join(CACHE, "wiktionary.tsv")
    if not os.path.isfile(small):
        kinds = collections.defaultdict(set)
        with gzip.open(cached("kaikki-en.jsonl.gz", WIKTIONARY_SHA256, download(WIKTIONARY)), "rt", encoding="utf-8") as f:
            for line in f:
                entry = json.loads(line)
                word = folded(entry.get("word", ""))
                if entry.get("lang_code") == "en" and SPELLING.fullmatch(word):
                    for sense in entry.get("senses", ()):
                        kinds[word].add(kind_of(entry, sense))
                        if written_small(entry, sense):
                            kinds[word].add("small")
        with open(small + ".tmp", "w", encoding="utf-8") as f:
            f.writelines(f"{w}\t{','.join(sorted(k))}\n" for w, k in sorted(kinds.items()) if k)
        os.replace(small + ".tmp", small)
    with open(small, encoding="utf-8") as f:
        sets = {}  # few different ones: one object each
        return {w: sets.setdefault(k, frozenset(k.split(","))) for w, k in (line.rstrip("\n").split("\t") for line in f)}


def first_names() -> dict:
    out = collections.Counter()
    with open(file_of("ons.csv"), encoding="utf-8", newline="") as f:
        for row in csv.DictReader(f):
            out[folded(row["name"])] += int(row["count"])
    return out


def name_lists():
    """A function that says whether a spelling is a name, by Wiktionary or the lists of first names and surnames."""
    kinds, given, surname = wiktionary_kinds(), first_names(), surnames()
    return lambda word: Evidence(kinds=kinds.get(word, frozenset()), given=given.get(word, 0),
                                 surname=surname.get(word, 0)).is_name


def surnames() -> dict:
    with open(file_of("surnames.csv"), encoding="utf-8", newline="") as f:
        return {row["name"].lower(): int(row["count"]) for row in csv.DictReader(f) if row["count"].isdigit()}


def names_in_the_news() -> dict:
    """The words of the most read titles of the last two years, spelt as there, to how often articles with them were
    read. Lists, films with a year and the like count without what stands in brackets."""
    views = collections.Counter()
    for month, sha256 in VIEWS_SHA256.items():
        missing = not os.path.isfile(os.path.join(CACHE, "views", f"{month}.json"))
        path = cached(f"views/{month}.json", sha256, download(f"{VIEWS}/{month.replace('-', '/')}/all-days"))
        with open(path, encoding="utf-8") as f:
            for article in json.load(f)["items"][0]["articles"]:
                for word in words_of_title(article["article"]):
                    views[word] += article["views"]
        if missing:
            time.sleep(VIEWS_PAUSE)
    return dict(views)


def words_of_title(title: str) -> set:
    """The words of an article's title that start with a capital: `Zohran`, `Mamdani`. None for the encyclopedia's own
    pages."""
    if title.partition(":")[0] in OWN_PAGES:
        return set()
    words = (w.strip(",.!?'\":") for w in re.sub(r"_?\([^)]*\)$", "", title).split("_"))
    return {w for w in words if SPELLING.fullmatch(w.lower()) and w.isascii() and w[0].isupper()}


OWN_PAGES = {"Special", "Wikipedia", "Portal", "File", "Help", "Category", "Template", "User", "Talk", "Main_Page"}


def words_abroad() -> dict:
    """Spelling, as an English keyboard types it, to how common it is in the language where it is commonest."""
    out = {}
    for name in WORDFREQ_SHA256:
        if name.startswith("small_"):
            for word, share in wordfreq(name):
                for spelling in {word.lower(), folded(word)}:
                    if SPELLING.fullmatch(spelling) and share > out.get(spelling, 0.0):
                        out[spelling] = share
    return out


# ── Slips ─────────────────────────────────────────────────────────────────────────────────────────────

def standing_slips(words: dict, wanted) -> dict:
    """What slips nobody put right make of every word of [words] (word to its share of the text), at STANDING's rates, for
    the spellings in [wanted]."""
    out = collections.Counter()
    for word, share in words.items():
        for spelling, kind in slips(word).items():
            if spelling in wanted:
                out[spelling] += share * STANDING[kind]
    return out


def standing_rates(listed: dict, ranks: dict) -> dict:
    """STANDING, counted: how often a slip of a common word of seven letters or more is in tweets, against the word. A
    slip that is a word of its own ([listed]: word to value) is none, and one that is common for another reason counts
    for no more than 2 %."""
    seen = collections.defaultdict(list)
    for word, value in listed.items():
        if len(word) >= 7 and SPELLING.fullmatch(word) and value >= 190 and ranks.get(word, 1e9) < 6000:
            share = from_rank(ranks[word])
            for spelling, kind in slips(word).items():
                if spelling not in listed:
                    seen[kind].append(min(from_rank(ranks[spelling]) / share if spelling in ranks else 0.0, 0.02))
    return {kind: sum(rates) / len(rates) for kind, rates in seen.items()}


def joined_words(pairs: dict, words: dict) -> dict:
    """Two words written as one to how often the two stand together in text. [pairs]: (first, second) to their count;
    [words]: word to its share of the text."""
    behind = collections.Counter()
    for (first, _), times in pairs.items():
        behind[first] += times
    out = collections.Counter()
    for (first, second), times in pairs.items():
        out[first + second] += words.get(first, 0.0) * times / behind[first]
    return out


def read_pairs(path: str = os.path.join(TABLES, "en_bigrams.txt")) -> dict:
    """The pair table: (first, second) in lower case to their count."""
    pairs = collections.Counter()
    with open(path, encoding="utf-8") as f:
        for line in f:
            if not line.startswith("#"):
                words, _, times = line.rstrip("\n").partition("\t")
                first, _, second = words.lower().partition(" ")
                if second:
                    pairs[first, second] += int(times)
    return dict(pairs)


class Sources:
    """All of them, read, and [of] a spelling."""

    def __init__(self, listed: dict, more=(), pairs=None):
        """[listed]: the word list, word in lower case to value. [more]: spellings to know the slips of beside those the
        sources name. [pairs]: the pair table, where it is read already."""
        self.listed = listed
        self.ranks = tweet_ranks()
        written = dict(wordfreq("large_en"))
        self.together = joined_words(read_pairs() if pairs is None else pairs, written)
        self.written = {w: share for w, share in written.items() if SPELLING.fullmatch(w)}
        self.spoken, self.spoken_total = subtitle_counts()
        self.web, self.web_total = web_counts()
        self.kinds = wiktionary_kinds()
        self.given, self.surname = first_names(), surnames()
        self.children, self.people = sum(self.given.values()), sum(self.surname.values())
        self.abroad = words_abroad()
        misspellings = source_pairs()[0]
        self.misspelled = {p.typed.lower() for p in misspellings}
        self.fixes = {p.typed.lower(): p.corrections[0].lower() for p in misspellings if len(p.corrections) == 1}
        self.phone = phone_slips.load()
        plain = [w for w in listed if SPELLING.fullmatch(w)]
        wanted = set(self.spellings()) | set(more)
        self.slips = standing_slips({w: from_rank(self.ranks[w]) for w in plain if w in self.ranks}, wanted)
        self.hits = self.phone.hits({w: self.written[w] for w in plain if w in self.written}, wanted)

    def spellings(self) -> list:
        """Every spelling a source holds often enough to be judged, sorted."""
        found = set(self.ranks) | set(self.written)
        found.update(w for w, forms in self.spoken.items() if sum(forms.values()) >= 20)
        found.update(w for w, (_, pages, _) in self.web.items() if pages >= 2)
        found.update(w for w, k in self.kinds.items() if k & {"name", "slang"})
        found.update(w for w, n in self.given.items() if n >= 10)
        found.update(w for w, n in self.surname.items() if n >= 100)
        return sorted(w for w in found if SPELLING.fullmatch(w))

    def of(self, word: str) -> Evidence:
        uses, pages, _ = self.web.get(word, (0, 0, None))
        kinds = self.kinds.get(word, frozenset())
        return Evidence(
            tweets=from_rank(self.ranks[word]) if word in self.ranks else 0.0,
            written=self.written.get(word, 0.0),
            spoken=sum(self.spoken.get(word, {}).values()) / self.spoken_total,
            web=uses / self.web_total,
            pages=pages,
            abroad=self.abroad.get(word, 0.0),
            slips=max(self.slips.get(word, 0.0), LEAST_SLIPS),
            hits=self.hits.get(word, 0.0),
            joined=self.together.get(word, 0.0) * self.phone.joined,
            seen=self.phone.seen.get(word, 0),
            seen_share=self.phone.seen.get(word, 0) / self.phone.words,
            kinds=kinds,
            given=self.given.get(word, 0),
            surname=self.surname.get(word, 0),
            borne=NAMED * max(self.given.get(word, 0) / self.children, self.surname.get(word, 0) / self.people),
            misspelling="misspelling" in kinds or word in self.misspelled,
        )


def load_list(path: str = os.path.join(TABLES, "en.json")) -> dict:
    """The English word list: word in lower case to value."""
    with open(path, encoding="utf-8") as f:
        return {w.lower(): value for w, value in json.load(f).items()}


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("words", nargs="*", help="spellings to look up")
    ap.add_argument("--rates", action="store_true", help="count STANDING again")
    a = ap.parse_args()
    listed = load_list()
    if a.rates:
        for kind, rate in sorted(standing_rates(listed, tweet_ranks()).items()):
            print(f"{kind}\t{rate:.1e}")
        return
    sources = Sources(listed, more=a.words)
    for word in a.words:
        e = sources.of(word.lower())
        print(f"{word}: per million words, tweets {e.tweets * 1e6:.2f}, written {e.written * 1e6:.2f}, spoken "
              f"{e.spoken * 1e6:.2f}, web {e.web * 1e6:.2f} on {e.pages} pages, abroad {e.abroad * 1e6:.2f}; slips left "
              f"{e.slips * 1e6:.4f}, hit {e.hits * 1e6:.3f}, a space missed {e.joined * 1e6:.3f}, seen {e.seen} times; {','.join(sorted(e.kinds)) or '-'}; "
              f"first name {e.given}, surname {e.surname}{'; a listed misspelling' if e.misspelling else ''}"
              f"{'; in the list' if word.lower() in listed else ''}")


if __name__ == "__main__":
    main()
