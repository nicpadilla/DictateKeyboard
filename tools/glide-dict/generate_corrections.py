#!/usr/bin/env python3
"""
Generate the English misspelling table, `en_corrections.txt`: common misspellings and the word (or words)
each one stands for, which autocorrect puts right on Space.

The word list cannot do this by itself: it can say that a misspelling is not a word, and the edit-distance
search then guesses from how fingers slip, not from how people spell. Two openly licensed lists of real
misspellings say what was meant:

  * Wikipedia's "Lists of common misspellings/For machines", at a pinned revision — CC BY-SA 4.0;
  * codespell's `codespell_lib/data/dictionary.txt`, at a pinned commit — CC BY-SA 3.0. Only the word list
    is used; codespell's code is GPL-2.0 and none of it is copied here.

Most of each list is no use to a keyboard, so a pair is kept only when it can do nothing but turn a string
the keyboard does not know into words it does:

  * it has exactly one correction — several fixes are a question for the user, not an answer for the
    space bar (codespell writes them with a trailing comma, and a fix it will not apply by itself with a
    reason after the comma) — and no pair of either source gives its misspelling several;
  * the misspelling is lower-case letters (and apostrophes), so an acronym or a name never matches;
  * the misspelling is not in the shipped word list in any case, and neither Hunspell en_US nor en_GB
    accepts it: a real word the list is too short to hold (`wont`, `cant`) is not a misspelling;
  * every word of the correction is in the word list. The correction is written the way the list spells
    it, so a name keeps its capital (`febuary` → `February`) even where a source has it in lower case;
  * no word of the correction is a spelling only en_GB accepts. The list holds those so that a British
    `colour` is never corrected, not so that an American's `analise` becomes `analyse`.

A misspelling whose surviving pairs disagree (`eles`: Wikipedia says `eels`, codespell `else`) is dropped
whole. Two sources that cannot agree on what was meant are no reason to choose for the user.

Then whole misspellings go (prune_keys): names and brands, which Hunspell takes capitalised (`segway`), words
cut short of a word other than their fix (`gir`, on its way to `girl` rather than `git`), which are for
completion to finish rather than for this table to replace, what people write on purpose (`gettin`, `gud`,
`homogenous`: whatever en_left_as_typed.txt always leaves as typed), what would become a swear word, and the few in
LEFT_OUT. The few in READ_BY_HAND come in: a reader sees only one correction where the sources give several, or none.

A misspelling that is a name's spelling as well (`carmel`, `cleary`) is marked `lower`, and the keyboard answers it only
when typed in lower case: `carmel` becomes `caramel`, while `Carmel` and `Cleary` stay, at the start of a sentence too. It
is one where a list of names knows it and web_counts.py's pages write it with a capital inside sentences (name_keys). The
marks of the table there is are kept: the corpus they come from, Leipzig's, is served no more. --corpus-case counts
another one like it as well.

    python web_counts.py && python generate_left_as_typed.py     # what this script reads of theirs
    python generate_corrections.py [--words en.json] [--out PATH]

`--hold-out` takes a benchmark's split of Wikipedia's list, which keeps a development and a test share of the misspellings
for scoring. Every pair in those shares, and every pair from either source with the same misspelling or word family, is
left out before anything else, so that the table holds no case that benchmark scores.

When the word list only gains words or capitals (add_words.py; english_words.py --keep, --case-from), the table needs no new
run: `--refit` spells the corrections of the table there is as the list now does, and drops the misspellings the list now
holds, those of LEFT_OUT and those en_left_as_typed.txt always leaves as typed. It puts in those of READ_BY_HAND.

    python generate_corrections.py --refit

The app reads the table from a pack: after either, run pack_tables.py.

The table is shared under CC BY-SA 4.0: it adapts Wikipedia's text (CC BY-SA 4.0) and codespell's
dictionary (CC BY-SA 3.0, which allows an adaptation to be shared under a later version).

Standard library only, so it runs on Windows' Python as it is. Hunspell is not needed either: its
dictionary's affix rules are expanded here (see hunspell_forms). The sources are downloaded once into
dist/corrections and checked against the hashes below, so the table cannot change under a moving source.
"""
import argparse, bisect, collections, hashlib, json, os, re, sys, urllib.request

import generate

HERE = os.path.dirname(os.path.abspath(__file__))
# The text tables that ship, packed by pack_tables.py, and where the packs and the tables that ship as text are.
TABLES = os.path.join(HERE, "bundled")
ASSETS = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "ime", "dict")
CACHE = os.path.join(HERE, "dist", "corrections")

WIKIPEDIA_REVISION = 1199637275
WIKIPEDIA_PAGE = "Wikipedia:Lists_of_common_misspellings/For_machines"
WIKIPEDIA_URL = (f"https://en.wikipedia.org/w/index.php?title={WIKIPEDIA_PAGE}"
                 f"&oldid={WIKIPEDIA_REVISION}&action=raw")
WIKIPEDIA_SHA256 = "3b6a9290e5aaad968da7ec769a5174adb45247688ef7ae097fd2dd80237a3050"

CODESPELL_COMMIT = "0e4af6b3663d384c2388fa415b4bb1a115ba5c8c"
CODESPELL_URL = (f"https://raw.githubusercontent.com/codespell-project/codespell/{CODESPELL_COMMIT}"
                 "/codespell_lib/data/dictionary.txt")
CODESPELL_SHA256 = "4b135404b8b26b14f992554f712951192707fbdcf69a0b40ab9ba2b09125ef82"

# Hunspell dictionaries from wooorm/dictionaries, both made from SCOWL: en_US is the one generate.py's
# `--dict en` reads (from `main`, which matched this commit byte for byte when the English list was built);
# en_GB is for the British spellings the one English list also has to hold (english_words.py --british).
WOOORM_COMMIT = "8cfea406b505e4d7df52d5a19bce525df98c54ab"
WOOORM_URL = f"https://raw.githubusercontent.com/wooorm/dictionaries/{WOOORM_COMMIT}/dictionaries"
HUNSPELL_SHA256 = {
    "en": {"dic": "f0b1a234bd178bdd01875b2a392a9647f888b8fe879f79c52aae62c2759b3647",
           "aff": "8ae1f19d4840d957728ad90555d5a8dff6cc5c046279c95ff0c00fc0a0136c7b"},
    "en-GB": {"dic": "869fe17ba4ee4b5401c60a666ee2d6a3dcc237f460b7294435df1cc6a799aa57",
              "aff": "8ae1f19d4840d957728ad90555d5a8dff6cc5c046279c95ff0c00fc0a0136c7b"},
}

# The shares of the benchmark's split that it keeps for itself.
HELD_SHARES = ("development", "test")

# What a misspelling may be made of: lower-case letters, and apostrophes.
MISSPELLING = re.compile(r"[a-z']*[a-z][a-z']*")


def fetch(url: str, sha256: str, name: str) -> bytes:
    """[url]'s bytes, downloaded once into dist/corrections and checked against [sha256]. A source that has
    changed is an error, never a quietly different table."""
    path = os.path.join(CACHE, name)
    if not os.path.isfile(path):
        os.makedirs(CACHE, exist_ok=True)
        sys.stderr.write(f"  GET {url}\n")
        req = urllib.request.Request(url, headers={"User-Agent": "dictate-dict-gen"})
        with urllib.request.urlopen(req) as r:
            data = r.read()
        with open(path + ".tmp", "wb") as f:
            f.write(data)
        os.replace(path + ".tmp", path)
    data = open(path, "rb").read()
    got = hashlib.sha256(data).hexdigest()
    if got != sha256:
        raise SystemExit(f"error: {name} has sha256 {got}, expected {sha256} ({url})")
    return data


# ── Sources ───────────────────────────────────────────────────────────────────────────────────────────
# ENTRY, parse_wikipedia, SUFFIXES and stem are copied unchanged from the keyboards benchmark's
# split_misspellings.py (parse is renamed here). They must stay identical to it: the hold-out file is that
# script's reading of the same list, row for row, and a word family means its stem().

ENTRY = re.compile(r"^\s*([^\s>][^>]*?)->(.+?)\s*$")


def parse_wikipedia(text: str) -> list[tuple[str, list[str]]]:
    body = text.split("==The Machine-Readable List==", 1)[1]
    entries = []
    for line in body.splitlines():
        m = ENTRY.match(line)
        if m:
            corrections = [c.strip() for c in m.group(2).split(",") if c.strip()]
            entries.append((m.group(1).strip(), corrections))
    return entries


SUFFIXES = [("'s", ""), ("ies", "y"), ("ied", "y"), ("ing", ""), ("ed", ""), ("es", ""), ("s", ""), ("ly", "")]


def stem(word: str) -> str:
    """A rough word stem, enough to keep inflected forms of one word in one family."""
    w = word.lower().replace("’", "'")
    for suffix, replacement in SUFFIXES:
        if w.endswith(suffix) and len(w) - len(suffix) >= 3:
            w = w[:len(w) - len(suffix)] + replacement
            if suffix in ("ing", "ed") and len(w) > 3 and w[-1] == w[-2] and w[-1] not in "aeioulsz":
                w = w[:-1]  # stopped -> stop
            break
    if w.endswith("e") and len(w) > 4:
        w = w[:-1]  # achieve, achieved -> achiev
    return w


def parse_codespell(text: str) -> list[tuple[str, list[str], bool]]:
    """(misspelling, corrections, automatic) for each line of a codespell dictionary.

    codespell writes several fixes with a trailing comma (`fiel->feel, field, file, phial,`), and a single
    fix it will not apply by itself with a reason after the comma (`clas->class, disabled because …`). Any
    comma therefore means codespell itself would not make the change unasked: [automatic] is false.
    """
    out = []
    for line in text.splitlines():
        typed, arrow, data = line.partition("->")
        if not arrow:
            continue
        data = data.strip()
        if "," in data:
            fixes = [c.strip() for c in data.split(",")][:-1]  # drops the reason, or the empty tail
            out.append((typed.strip(), [c for c in fixes if c], False))
        else:
            out.append((typed.strip(), [data], True))
    return out


class Pair:
    """One misspelling and its corrections as one source gives them, and why the benchmark keeps it back."""

    def __init__(self, source: str, typed: str, corrections: list, automatic: bool = True, held: str = ""):
        self.source, self.typed, self.corrections = source, typed, corrections
        self.automatic, self.held = automatic, held


def held_out(rows: list, wikipedia: list) -> tuple[list, set, set]:
    """The benchmark's held-out shares, from its split of Wikipedia's list (rows of misspelling, corrections,
    family, share): which Wikipedia entries are held out, by position, and the misspellings and word
    families no pair from either source may share."""
    if len(rows) != len(wikipedia) or any(r[0] != typed for r, (typed, _) in zip(rows, wikipedia)):
        raise SystemExit(f"error: the hold-out file was not split from Wikipedia revision {WIKIPEDIA_REVISION}")
    held = [r[3] in HELD_SHARES for r in rows]
    misspellings = {r[0].lower() for r, h in zip(rows, held) if h}
    families = {r[2] for r, h in zip(rows, held) if h}
    return held, misspellings, families


def make_pairs(wikipedia: list, codespell: list, held: tuple = None) -> list:
    """Every pair from both sources, each marked with the reason the benchmark holds it out, or "".

    A Wikipedia entry in a held-out share is held out; so is a pair from either source whose misspelling is
    one of theirs, or whose first correction belongs to one of their word families.
    """
    held_rows, held_typed, held_families = held or ([False] * len(wikipedia), set(), set())

    def reason(typed: str, corrections: list) -> str:
        if typed.lower() in held_typed:
            return "held out: misspelling"
        if corrections and stem(corrections[0]) in held_families:
            return "held out: word family"
        return ""

    pairs = []
    for (typed, corrections), in_share in zip(wikipedia, held_rows):
        pairs.append(Pair("wikipedia", typed, corrections,
                          held="held out: share" if in_share else reason(typed, corrections)))
    for typed, corrections, automatic in codespell:
        pairs.append(Pair("codespell", typed, corrections, automatic, reason(typed, corrections)))
    return pairs


def source_pairs(hold_out: str = "") -> tuple[list, dict]:
    """[make_pairs] on the pinned sources, and the provenance to write into the table's header."""
    wikipedia = parse_wikipedia(fetch(WIKIPEDIA_URL, WIKIPEDIA_SHA256, f"wikipedia-{WIKIPEDIA_REVISION}.wikitext")
                                .decode("utf-8"))
    codespell = parse_codespell(fetch(CODESPELL_URL, CODESPELL_SHA256, f"codespell-{CODESPELL_COMMIT[:12]}.txt")
                                .decode("utf-8"))
    info = {"hold_out": "", "wikipedia": len(wikipedia), "codespell": len(codespell)}
    held = None
    if hold_out:
        blob = open(hold_out, "rb").read()
        rows = [line.split("\t") for line in blob.decode("utf-8").splitlines()][1:]
        held = held_out(rows, wikipedia)
        info["hold_out"] = f"{os.path.basename(hold_out)} (sha256 {hashlib.sha256(blob).hexdigest()})"
    return make_pairs(wikipedia, codespell, held), info


# ── Hunspell, without Hunspell ────────────────────────────────────────────────────────────────────────

# .aff features hunspell_forms does not implement. Meeting one means it would answer wrongly, so it stops.
UNSUPPORTED = ("FLAG", "COMPOUNDFLAG", "COMPOUNDBEGIN", "NEEDAFFIX", "FORBIDDENWORD", "CIRCUMFIX", "KEEPCASE")


def hunspell_forms(dic: str, aff: str) -> set:
    """Every word a Hunspell dictionary accepts, spelled as it accepts it: enough of Hunspell to ask whether
    a lower-case string is a word, since Hunspell takes a lower-case input only as a lower-case entry.

    Expands the prefix and suffix rules, cross products included. Compound rules are skipped; en_US uses
    them only for ordinals (`21st`), which have digits, and its words flagged ONLYINCOMPOUND exist only
    there. Checked against the hunspell binary on 123,765 lower-case words — every letters-only misspelling
    both sources offer, and the top of the OPUS list — and the two agreed on every one.
    """
    rules, only_in_compound = {}, ""
    for line in aff.splitlines():
        parts = line.split()
        if not parts:
            continue
        if parts[0] in UNSUPPORTED:
            raise SystemExit(f"error: the .aff uses {parts[0]}, which hunspell_forms does not implement")
        if parts[0] == "ONLYINCOMPOUND":
            only_in_compound = parts[1]
        if parts[0] not in ("PFX", "SFX") or len(parts) < 4:
            continue
        kind, flag = parts[0], parts[1]
        if flag not in rules:  # the header: SFX D Y 4
            rules[flag] = (kind, parts[2] == "Y", [])
            continue
        strip, add, cond = parts[2], parts[3], parts[4] if len(parts) > 4 else "."
        if "/" in add:
            raise SystemExit("error: the .aff uses continuation classes, which hunspell_forms does not implement")
        rules[flag][2].append(("" if strip == "0" else strip, "" if add == "0" else add,
                               re.compile(f"^{cond}" if kind == "PFX" else f"{cond}$")))

    def apply(word: str, rule: tuple) -> list:
        kind, _, entries = rule
        out = []
        for strip, add, cond in entries:
            if not cond.search(word):
                continue
            if kind == "SFX" and word.endswith(strip):
                out.append(word[:len(word) - len(strip)] + add)
            elif kind == "PFX" and word.startswith(strip):
                out.append(add + word[len(strip):])
        return out

    forms = set()
    for line in dic.splitlines()[1:]:  # the first line is the entry count
        word, _, flags = line.strip().partition("/")
        if not word or (only_in_compound and only_in_compound in flags):
            continue
        forms.add(word)
        crossable = []
        for flag in flags:
            rule = rules.get(flag)
            if rule and rule[0] == "SFX":
                made = apply(word, rule)
                forms.update(made)
                if rule[1]:
                    crossable.extend(made)
        for flag in flags:
            rule = rules.get(flag)
            if rule and rule[0] == "PFX":
                forms.update(apply(word, rule))
                if rule[1]:
                    for suffixed in crossable:
                        forms.update(apply(suffixed, rule))
    return forms


def load_hunspell(name: str = "en") -> set:
    """[hunspell_forms] of wooorm's [name] dictionary (`en` is en_US, `en-GB` en_GB), at the pinned commit."""
    files = {ext: fetch(f"{WOOORM_URL}/{name}/index.{ext}", sha, f"hunspell-{name}-{WOOORM_COMMIT[:12]}.{ext}")
             for ext, sha in HUNSPELL_SHA256[name].items()}
    return hunspell_forms(files["dic"].decode("utf-8"), files["aff"].decode("utf-8"))


def accepts(forms: set, word: str) -> bool:
    """Whether Hunspell takes [word] as a dictionary entry or — the way the hunspell binary does, so that a
    word generate.py's oracle accepted is accepted here too — as hyphen-separated parts it takes one by one."""
    if word in forms:
        return True
    parts = word.split("-")
    return len(parts) > 1 and all(p and accepts(forms, p) for p in parts)


def sightings(forms: dict, word: str) -> tuple[int, int, int, int]:
    """(capitalised, lower case, all capitals, all) mid-sentence sightings of [word] in [forms] (generate.py's
    load_mid_sentence_forms), with `’` read as `'`. Capitalised means the first letter only: `CD` is not
    `Cd`. All capitals means two letters or more, a possessive `'s` aside: `CD`, `EU's`, but not `I`."""
    merged = collections.Counter()
    for key in {word, word.replace("'", "’")}:
        for spelling, n in forms.get(key, {}).items():
            merged[spelling.replace("’", "'")] += n
    capitals = 0
    for spelling, n in merged.items():
        stem = spelling[:-2] if spelling.endswith("'s") else spelling
        if stem.isupper() and sum(c.isalpha() for c in stem) > 1:
            capitals += n
    return merged[word[:1].upper() + word[1:]], merged[word], capitals, sum(merged.values())


# ── The table ─────────────────────────────────────────────────────────────────────────────────────────

def build_table(pairs: list, words, hunspell: set, british: set = frozenset()) -> tuple[dict, collections.Counter]:
    """The table [pairs] leave once every rule in the module docstring has been applied, and how many pairs
    each rule dropped (the first rule a pair fails is the one it is counted under). [hunspell] is en_US and
    [british] en_GB, both as [hunspell_forms]."""
    spelled = {}
    for w in words:
        if spelled.setdefault(w.lower(), w) != w:
            raise SystemExit(f"error: the word list holds {w!r} twice, in different cases")
    dropped = collections.Counter()
    fixes = collections.defaultdict(set)
    agreeing = collections.Counter()
    # A misspelling one source gives several corrections for is ambiguous whatever the other says: `alse` is
    # `else` to Wikipedia but `also, else, false` to codespell. Only pairs the benchmark does not hold out count.
    ambiguous = {p.typed.lower() for p in pairs if not p.held and (len(p.corrections) != 1 or not p.automatic)}
    for p in pairs:
        if p.held:
            dropped[p.held] += 1
            continue
        if len(p.corrections) != 1 or not p.automatic:
            dropped["not exactly one correction"] += 1
            continue
        if not MISSPELLING.fullmatch(p.typed):
            dropped["misspelling not lower-case letters"] += 1
            continue
        if p.typed in spelled:
            dropped["misspelling in the word list"] += 1
            continue
        if p.typed in hunspell or p.typed in british:
            dropped["misspelling accepted by Hunspell"] += 1
            continue
        parts = [spelled.get(w.lower()) for w in p.corrections[0].split()]
        if not parts or None in parts:
            dropped["correction not in the word list"] += 1
            continue
        # The list holds the British spellings so that nobody's `colour` is corrected; a fix into one would
        # correct an American's misspelling into British.
        if any(accepts(british, w) and not accepts(hunspell, w) for w in parts):
            dropped["correction in a British-only spelling"] += 1
            continue
        if p.typed in ambiguous:
            dropped["another pair lists several corrections"] += 1
            continue
        fixes[p.typed].add(" ".join(parts))
        agreeing[p.typed] += 1
    table = {}
    for typed, found in fixes.items():
        if len(found) == 1:
            table[typed] = found.pop()
        else:
            dropped["sources disagree"] += agreeing[typed]
    return table, dropped


# Misspellings left out by hand, each for the reason given (keyboards project, phase 4a review).
LEFT_OUT = {word: reason for reason, words in {
    "a name (Didi) more often than `did` misspelt": "didi",
    "slang more often than `such` misspelt": "suh",
    "one key from `market`, a likelier slip than this misspelling of `marquee`": "markey",
    "one key from `shed`, which noisy taps of it produce": "ahed",
    # The table answers whatever stands around the word. These are slips of a commoner word than the one named there as
    # well (`jist` of `just`, `yot` of `you`), or are written on purpose now and then (`wth`, `ded`, `socal`), and the
    # words around them say more.
    "a slip of several words": """alo appy beling bion cace comon daa dake dout gool hases hass hax jist lits lond nees
        noo ons onw pash ptd sais swith tham toom yot""",
    "written on purpose now and then": "ded gya mayu retarted socal thq woh wth",
    "drawn out on purpose": "reallly realllly reallllly freee fulll deeep",
    "a possessive that lost its apostrophe": "anothers everythings lifes",
}.items() for word in words.split()}

# Misspellings put in by hand, which only one thing can be meant by. codespell names a second correction for the first two
# (`allot`, `obit`) and has none of the greetings, which would leave them to the search. That one asks the words around, and
# after a verb seldom seen before `a` (`she talks alot`) it let `alot` stand. For the others, which no list names
# (en_left_reviewed.txt), it finds a commoner word (`dispose`, `murder`, `noise`), or cannot tell two forms apart.
READ_BY_HAND = {"abit": "a bit", "alot": "a lot", "goodafternoon": "good afternoon", "goodevening": "good evening",
                "goodmoring": "good morning", "goodmorning": "good morning", "goodmorningg": "good morning",
                "catridge": "cartridge", "dispise": "despise", "firey": "fiery", "lastime": "last time",
                "licenced": "licensed", "licencing": "licensing", "murmer": "murmur", "noisey": "noisy",
                "shuttup": "shut up"}


def read_by_hand(spelled: dict, meant=frozenset()) -> dict:
    """What READ_BY_HAND adds to a table for the word list [spelled], lower case to its own spelling: nothing for a word the
    list holds or the keyboard always leaves as typed ([meant]), nor a correction the list lacks."""
    return {typed: " ".join(spelled[w] for w in fix.split()) for typed, fix in READ_BY_HAND.items()
            if typed not in spelled and typed not in meant and all(w in spelled for w in fix.split())}


def prune_keys(table: dict, words, hunspell: set, british: set, meant=frozenset(),
               never=frozenset()) -> tuple[dict, collections.Counter]:
    """[table] without the misspellings a keyboard must leave alone, or leave to completion, and how many
    each rule took (the first rule a misspelling fails is the one it is counted under):

      * left out by hand (LEFT_OUT);
      * written on purpose: one of [meant], what the keyboard always leaves as typed;
      * its correction holds one of [never], the words the keyboard never writes unasked;
      * a name or a brand to Hunspell: en_US or en_GB accepts it capitalised (`segway` is `Segway`);
      * cut short: a word of the list other than the fix starts with it, is one or two letters longer, and
        is at least as frequent as the fix (`gir` is on its way to `girl`, not `git`). Completing those is
        for the decoder. Where the fix is itself the completion (`alway`, `always`), the two agree and the
        entry stays.
    """
    freq = {w.lower(): f for w, f in words.items()}
    ordered = sorted(freq)
    kept, dropped = {}, collections.Counter()
    for typed, fix in table.items():
        if typed in LEFT_OUT:
            dropped["left out by hand"] += 1
            continue
        if typed in meant:
            dropped["written on purpose"] += 1
            continue
        if any(w.lower() in never for w in fix.split()):
            dropped["a swear word"] += 1
            continue
        capital = typed[:1].upper() + typed[1:]
        if accepts(hunspell, capital) or accepts(british, capital):
            dropped["a name to Hunspell"] += 1
            continue
        least = min(freq.get(w.lower(), 0) for w in fix.split())
        i = bisect.bisect_left(ordered, typed)
        cut = False
        while i < len(ordered) and ordered[i].startswith(typed):
            w = ordered[i]
            if w != fix.lower() and 1 <= len(w) - len(typed) <= 2 and freq[w] >= least:
                cut = True
                break
            i += 1
        if cut:
            dropped["cut short of a word"] += 1
            continue
        kept[typed] = fix
    return kept, dropped


# A misspelling the corpus writes capitalised in at least this share of at least NAME_MIN mid-sentence
# sightings is also a name's spelling: `carmel`, 21 of 24. Fewer sightings say too little: a typo in a
# title-cased heading (`Andriod`, `Grammer`) is a sighting too. For a word as frequent as COMMON it takes more: many a
# sentence begins with `Maybee`, `Durning` or `Nott`, and few of them with the name.
NAME_SHARE = 0.8
NAME_MIN = 3
COMMON, COMMON_NAME_MIN = 205, 10


def name_keys(table: dict, forms: dict, words, is_name=lambda word: True) -> set:
    """The misspellings of [table] that [forms] (generate.py's load_mid_sentence_forms) writes as a name, by NAME_SHARE and
    NAME_MIN, and that [is_name] knows as one. The keyboard answers them only when typed in lower case. [words]: the word
    list, for how frequent a correction is."""
    freq = {w.lower(): f for w, f in words.items()}
    names = set()
    for typed, fix in table.items():
        title, _, _, seen = sightings(forms, typed)
        least = COMMON_NAME_MIN if all(freq.get(w.lower(), 0) >= COMMON for w in fix.split()) else NAME_MIN
        if seen >= least and title >= NAME_SHARE * seen and is_name(typed):
            names.add(typed)
    return names


def marked_lower(text: str) -> set:
    """The misspellings the table [text] marks `lower`."""
    return {line.split("\t")[0] for line in text.splitlines() if line.endswith("\tlower") and not line.startswith("#")}


def write_table(table: dict, path: str, header: list, lower: set = frozenset()) -> tuple[int, str]:
    """One `misspelling<TAB>correction` a line, and a third field `lower` for the misspellings in [lower]."""
    lines = [f"# {h}".rstrip() for h in header] + [
        f"{k}\t{v}" + ("\tlower" if k in lower else "") for k, v in sorted(table.items())]
    data = ("\n".join(lines) + "\n").encode("utf-8")
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with open(path, "wb") as f:
        f.write(data)
    return len(data), hashlib.sha256(data).hexdigest()


def refit(text: str, words_blob: bytes, meant=frozenset()) -> tuple[str, int, int]:
    """
    The table [text] fitted to the list in [words_blob], which its header then names: every word of a correction spelled
    as the list spells it, no entry for a misspelling the list holds, LEFT_OUT names or the keyboard always leaves as typed
    ([meant]), and those of READ_BY_HAND. With how many entries were spelled anew and how many went. For a list with words
    added or spelled otherwise: a correction it lacks takes a whole run.
    """
    spelled = {w.lower(): w for w in json.loads(words_blob.decode("utf-8"))}
    header, entries, changed, gone = [], {}, 0, 0
    for line in text.splitlines():
        if line.startswith("#"):
            header.append(re.sub(r"(en\.json, sha256 )[0-9a-f]{64}",
                                lambda m: m[1] + hashlib.sha256(words_blob).hexdigest(), line))
            continue
        typed, correction, *mark = line.split("\t")
        if typed in spelled or typed in LEFT_OUT or typed in meant:
            gone += 1
            continue
        if any(w not in spelled for w in correction.lower().split(" ")):
            raise ValueError(f"{typed} -> {correction} no longer fits the word list: run the generator")
        fixed = " ".join(spelled[w] for w in correction.lower().split(" "))
        changed += fixed != correction
        entries[typed] = "\t".join([typed, fixed, *mark])
    for typed, fix in read_by_hand(spelled, meant).items():
        entries.setdefault(typed, f"{typed}\t{fix}")
    return "\n".join(header + [entries[k] for k in sorted(entries)]) + "\n", changed, gone


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--words", default=os.path.join(TABLES, "en.json"), help="the English word list it must agree with")
    ap.add_argument("--hold-out",
                    help="a benchmark's split of Wikipedia's list, whose held-out pairs then stay out of the table")
    ap.add_argument("--refit", action="store_true", help="only fit the table at --out to the word list (refit)")
    ap.add_argument("--corpus-case", default="",
                    help="a Leipzig package whose mid-sentence spellings show more misspellings that are names")
    ap.add_argument("--out", default=os.path.join(TABLES, "en_corrections.txt"))
    a = ap.parse_args()
    words_blob = open(a.words, "rb").read()

    # Read here: it reads the sources with this module's functions.
    from generate_left_as_typed import read_table

    if a.refit:
        text, changed, gone = refit(open(a.out, encoding="utf-8").read(), words_blob, read_table()[0])
        with open(a.out, "wb") as f:
            f.write(text.encode("utf-8"))
        sys.stderr.write(f"  {changed} corrections spelled as the word list spells them, {gone} entries dropped\n")
        return

    from app_words import NEVER_WRITTEN
    from word_evidence import name_lists, web_counts

    pairs, info = source_pairs(a.hold_out)
    words = json.loads(words_blob.decode("utf-8"))
    hunspell, british = load_hunspell("en"), load_hunspell("en-GB")
    table, dropped = build_table(pairs, words, hunspell, british)
    table, pruned = prune_keys(table, words, hunspell, british, read_table()[0], NEVER_WRITTEN)
    table |= read_by_hand({w.lower(): w for w in words}, read_table()[0])
    is_name = name_lists()
    lower = name_keys(table, {w: forms for w, (_, _, forms) in web_counts()[0].items()}, words, is_name)
    if a.corpus_case:
        lower |= name_keys(table, generate.load_mid_sentence_forms(a.corpus_case), words)
    if os.path.isfile(a.out):
        lower |= marked_lower(open(a.out, encoding="utf-8").read()) & table.keys()

    header = [
        "Common English misspellings, and the word(s) autocorrect puts in their place: misspelling<TAB>correction,",
        "and for some a third field, `lower`.",
        "Generated by tools/glide-dict/generate_corrections.py; edit that, not this file.",
        "",
        "Sources:",
        f"  Wikipedia, \"Lists of common misspellings/For machines\", revision {WIKIPEDIA_REVISION}, by Wikipedia contributors.",
        f"    https://en.wikipedia.org/w/index.php?title={WIKIPEDIA_PAGE}&oldid={WIKIPEDIA_REVISION}",
        "    License: CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/",
        f"  codespell, codespell_lib/data/dictionary.txt at commit {CODESPELL_COMMIT}, by the codespell contributors.",
        "    https://github.com/codespell-project/codespell",
        "    License: CC BY-SA 3.0, https://creativecommons.org/licenses/by-sa/3.0/",
        "Filtered against the English word list (en.json, sha256 "
        f"{hashlib.sha256(words_blob).hexdigest()}) and Hunspell en_US and en_GB from wooorm/dictionaries at commit "
        f"{WOOORM_COMMIT}.",
        "Without what people write on purpose (ime/dict/en_left_as_typed.txt).",
        "A misspelling that is a name as well is marked `lower`: the keyboard answers it only when typed in lower case. The",
        "names are those that English web pages (FineWeb, Hugging Face, ODC-BY 1.0) or the Leipzig Corpora Collection's",
        "eng-com_web-public_2018_1M (CC BY) write with a capital, and that Wiktionary (CC BY-SA 4.0), the Office for National",
        "Statistics (Open Government Licence v3.0) or the US Census Bureau (public domain) know as a name.",
    ]
    if info["hold_out"]:
        header.append(f"Pairs held out for a benchmark's scoring were left out: {info['hold_out']}.")
    header += [
        "",
        "This file is shared under CC BY-SA 4.0, https://creativecommons.org/licenses/by-sa/4.0/ . It adapts",
        "Wikipedia's text (CC BY-SA 4.0) and codespell's dictionary (CC BY-SA 3.0, whose terms allow an adaptation",
        "to be shared under a later version). It is not covered by the Apache-2.0 license of the app's code.",
    ]
    size, sha = write_table(table, a.out, header, lower)

    kept = sum(1 for p in pairs if not p.held) - sum(dropped[r] for r in dropped if not r.startswith("held out"))
    sys.stderr.write(f"  read {info['wikipedia']} Wikipedia pairs, {info['codespell']} codespell pairs\n")
    for reason, n in sorted(dropped.items(), key=lambda kv: -kv[1]):
        sys.stderr.write(f"  dropped {n:>6}  {reason}\n")
    sys.stderr.write(f"  kept    {kept:>6}  pairs\n")
    for reason, n in sorted(pruned.items(), key=lambda kv: -kv[1]):
        sys.stderr.write(f"  then removed {n:>5} misspellings: {reason}\n")
    sys.stderr.write(f"  marked {len(lower):>5} misspellings `lower`: a name as well\n")
    sys.stderr.write(f"  wrote {a.out}: {len(table)} misspellings, {size} bytes, sha256 {sha}\n")


if __name__ == "__main__":
    main()
