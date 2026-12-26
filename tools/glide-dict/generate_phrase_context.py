"""Build the English four- and five-word counts from Tatoeba's English CC0 export."""
import argparse
import bz2
import collections
import re
from pathlib import Path


def sentences(source):
    with bz2.open(source, 'rt', encoding='utf-8') as rows:
        for row in rows:
            number, lang, text, *_ = row.split('\t')
            if lang != 'eng' or int(number) % 10 == 0:  # reserve every tenth ID for evaluation
                continue
            for part in re.split("[^a-zA-Z ']+", text.replace("’", "'")):
                yield re.findall("[a-z]+(?:'[a-z]+)?", part.lower())


def build(source, destination):
    counts = collections.Counter()
    for words in sentences(source):
        for n in (4, 5):
            for i in range(len(words) - n + 1):
                phrase = words[i:i+n]
                if not {"tom", "mary"} & set(phrase):  # names overrepresented in these examples
                    counts[str(n) + " " + " ".join(phrase)] += 1
    with destination.open('w', encoding='utf-8', newline='\n') as out:
        for key, count in sorted(counts.items()):
            if count >= 3:
                out.write(f"{key}\t{count}\n")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path)
    parser.add_argument('destination', type=Path)
    args = parser.parse_args()
    build(args.source, args.destination)
