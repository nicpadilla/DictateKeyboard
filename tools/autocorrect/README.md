# The weights of the English autocorrect

Whether Space changes an English word the list does not hold is decided by one sum of evidence: `CorrectionOdds.kt`. Its
weights are not chosen, they are fitted to typing whose meaning is known. Fit them again whenever something they lean on
changes: the word list, the context tables, how the taps are read, or a new kind of evidence.

## Three commands

From the top of the repository:

```sh
# 1. Makes about 60,000 cases: words with a slip and the word that was meant, and right words the list lacks.
python3 -I tools/autocorrect/cases.py /tmp/cases.tsv

# 2. The keyboard's own code types them and writes down the evidence it weighed.
./gradlew :app:testDebugUnitTest --tests '*CorrectionEvidenceDump' \
    -Devidence.cases=/tmp/cases.tsv -Devidence.out=/tmp/evidence.jsonl

# 3. Fits the weights and shows what they do beside the old ones, on a fifth of the cases that was not fitted.
python3 -I tools/autocorrect/fit.py /tmp/evidence.jsonl
```

With `--write`, the last one puts the numbers into `CorrectionOdds.kt`. Then run the tests of `ime/nlp`.

A new kind of evidence goes into four places: `Slips` or `Reading`, `CorrectionOdds`, `CorrectionEvidenceDump` and the
two sums at the top of `fit.py`. If one is forgotten, `fit.py` says that its sum is not the keyboard's, and stops.

A few weights are set by hand, because these cases say nothing about them or too little, and `fit.py` fits the rest
around them. They stand below its block, each with the reason. So are the bars, which say how sure Space has to be at
each strength: `fit.py` shows what the cases alone would make of them. When one of these numbers is changed, write the
evidence down again and fit the rest around it.

The tests of the scripts: `cd tools/autocorrect && python3 -m unittest`.

## Where the typing comes from

`cases.py` downloads what it needs into `tools/autocorrect/dist`, which git ignores. **None of it may be committed, nor
the cases made from it**: some of the sources name no licence. All that reaches the app is the few dozen numbers.

| Source | For | Licence |
|---|---|---|
| [Tatoeba](https://tatoeba.org) sentences, English and six more languages | the text around, slips made by the script, right words, foreign words | CC BY 2.0 FR |
| [ITE Typing dataset](https://zenodo.org/records/12528163), Leino, Laine, Kurimo and Oulasvirta, 2024 | what people typed on their own phones, and meant | CC BY 4.0 |
| [W-NUT 2015](https://noisy-text.github.io/2015/norm-shared-task.html), lexical normalisation of tweets, Baldwin et al. | right words and slips in tweets | Twitter's terms, for research |
| [spell-errors.txt](https://norvig.com/ngrams/), Birkbeck's list and others, collected by Peter Norvig | how people spell words wrong | none named |
| [US census of 1990](https://www2.census.gov/topics/genealogy/1990surnames/), names | names the list lacks | public domain |

Two of them have to be fetched by hand and put into `tools/autocorrect/dist`:

- **ITE Typing dataset**: from `ite_typing_dataset.zip` (7 GB), `processed2020/english/sentences.csv` as
  `typing-sentences.csv` and `processed2020/english/test_sections_labeled.csv` as `typing-tests.csv`.
- **W-NUT 2015**: from the lexical normalisation archive, `train_data.json` as `lexnorm.json`.
