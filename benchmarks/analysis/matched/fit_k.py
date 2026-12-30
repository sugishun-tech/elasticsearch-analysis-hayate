#!/usr/bin/env python3
"""Fit a supervised POS bigram cost model for the official Lucene Japanese Viterbi decoder."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
from math import log
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED, ZipInfo

ALPHA = 0.1
SCALE = 1000
JAR = "lucene-analysis-kuromoji-10.5.2.jar"
PACKAGE = "org.apache.lucene.analysis.ja.dict"
PREFIX = PACKAGE.replace(".", "/") + "/"
KATA = str.maketrans({c: c + 96 for c in (*range(0x3041, 0x3097), 0x309D, 0x309E)})
# TokenInfoDictionaryEntryWriter requires each left/right ID to have a unique POS and inflection.
# UnknownDictionaryBuilder automatically creates its NGRAM marker with ID 5 (symbol).
NOUN = ("名詞-一般", "*", "*")
NUMBER = ("名詞-数", "*", "*")
SPACE = ("記号-空白", "*", "*")
SYMBOL = ("記号-一般", "*", "*")
UNKNOWN = {"DEFAULT": NOUN, "SPACE": SPACE, "SYMBOL": SYMBOL, "NUMERIC": NUMBER,
           "ALPHA": NOUN, "CYRILLIC": NOUN, "GREEK": NOUN, "HIRAGANA": NOUN,
           "KATAKANA": NOUN, "KANJI": NOUN, "KANJINUMERIC": NUMBER}


def state(item):
    _, pos, sub, kind, form, *_ = item
    if pos == "名詞":
        pos = "名詞-" + {"数詞": "数", "サ変名詞": "サ変接続", "地名": "固有名詞-地域-一般",
                      "人名": "固有名詞-人名-一般", "組織名": "固有名詞-組織",
                      "普通名詞": "一般", "*": "一般"}.get(sub, sub)
    elif pos == "助詞":
        pos = "助詞-" + sub if sub in ("格助詞", "副助詞", "接続助詞", "終助詞", "係助詞") else "助詞"
    elif pos == "特殊":
        pos = "記号-" + {"空白": "空白", "句点": "句点", "読点": "読点"}.get(sub, "一般")
    else:
        pos = {"判定詞": "助動詞", "動詞": "動詞-自立", "形容詞": "形容詞-自立",
               "接頭辞": "接頭詞", "接尾辞": "名詞-接尾", "未定義語": "名詞-一般"}.get(pos, pos)
    return pos, kind, form


def rows(path):
    with path.open(encoding="utf-8") as source:
        for line in source:
            yield json.loads(line)


def cost(count, total, types):
    value = round(SCALE * log((total + ALPHA * types) / (count + ALPHA)))
    if not 0 <= value <= 32767:
        raise ValueError("Cost outside signed short range")
    return value


def line(word, tag, index, value, lemma, reading):
    pos, kind, form = tag
    fields = (word, str(index), str(index), str(value), pos, "*", "*", "*", kind, form,
              lemma, reading, reading)
    if any(not f or any(ch in f for ch in ',"\r\n\t') for f in fields):
        raise ValueError("Unexpected CSV field")
    return ",".join(fields) + "\n"


def train(work, source):
    # Start/end share index 0. Keep the reserved unknown tags in the transition matrix.
    ids = {value: i for i, value in enumerate([None, NOUN, NUMBER, SPACE, ("助詞", "*", "*"), SYMBOL])}
    transitions, outgoing = Counter(), Counter()
    observed = Counter()
    for sentence in rows(work / "train.jsonl"):
        prev = 0
        for item in sentence:
            observed[tuple(item)] += 1
            nxt = ids.setdefault(state(item), len(ids))
            outgoing[prev] += 1
            transitions[prev, nxt] += 1
            prev = nxt
        transitions[prev, 0] += 1
        outgoing[prev] += 1
    n = len(ids)
    if n >= 8192:
        raise ValueError("Context ID overflow")
    with (source / "matrix.def").open("w") as matrix:
        matrix.write(f"{n} {n}\n")
        for a in range(n):
            for b in range(n):
                matrix.write(f"{a} {b} {cost(transitions[a, b], outgoing[a], n)}\n")

    lexicon = list(rows(work / "lexicon.jsonl"))
    totals, types = Counter(), Counter()
    for *item, count in lexicon:
        if observed[tuple(item)] != count or count < 1:
            raise ValueError("Lexicon is not a train-only frequency table")
        tag = state(item)
        totals[tag] += count
        types[tag] += 1
    # Conditional emission over each tag's entries plus one unseen bucket.
    with (source / "terms.csv").open("w", encoding="utf-8") as out:
        for entry in lexicon:
            word, _, _, _, _, lemma, reading, count = entry
            tag = state(entry)
            emission = cost(count, totals[tag], types[tag] + 1)
            kana = (word if reading == "*" else reading).translate(KATA)
            out.write(line(word, tag, ids[tag], emission, lemma, kana))
    with (source / "unk.def").open("w", encoding="utf-8") as out:
        for category, tag in UNKNOWN.items():
            # Use the generic noun OOV cost if this class is absent in training.
            ref = tag if totals[tag] else NOUN
            emission = cost(0, totals[ref], types[ref] + 1)
            out.write(line(category, tag, ids[tag], emission, "*", "*").rsplit(",", 2)[0] + "\n")
    # The stock character category map is restored when repacking. No original unknown costs survive.
    (source / "char.def").write_bytes(b"")
    return dict(states=n, train_sentences=outgoing[0], train_tokens=observed.total(),
                entries=len(lexicon), surfaces=len({row[0] for row in lexicon}),
                token_frequency=totals.total(), alpha=ALPHA, scale=SCALE,
                estimator="supervised POS/inflection bigram and lexical emission negative log costs",
                unknown="train-derived unseen bucket; fixed class-to-tag map; original character classes")


def replace(archive, replacements):
    data = BytesIO()
    with ZipFile(data, "w") as dest:
        for name in archive.namelist():
            # Keep unmodified content (including all class files) byte-for-byte.
            body = replacements[name] if name in replacements else archive.read(name)
            dest.writestr(ZipInfo(name), body, compress_type=ZIP_DEFLATED)
    return data.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("work", "es", "official"):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    work, es = args.work.resolve(), args.es.resolve()
    (work / "k").mkdir(exist_ok=True)
    with TemporaryDirectory(dir=work / "k") as tmp, ZipFile(args.official) as plugin:
        tmp = Path(tmp)
        source, built, jar = tmp / "src", tmp / "built", tmp / JAR
        source.mkdir()
        jar.write_bytes(plugin.read(JAR))
        stats = train(work, source)
        cp = os.pathsep.join([str(tmp), str(jar), str(es / "lib/*")])
        java = [es / "jdk/bin/java", "-XX:TieredStopAtLevel=1", "-XX:ActiveProcessorCount=2",
                "-Xmx512m", "-cp", cp]
        subprocess.run([*java, PACKAGE + ".DictionaryBuilder", "IPADIC", source, built, "UTF-8", "false"], check=True)
        with ZipFile(jar) as orig:
            names = {s for s in orig.namelist() if s.startswith(PREFIX) and s.endswith(".dat")}
            names.remove(PREFIX + "CharacterDefinition.dat")
            if len(names) != 8:
                raise ValueError("Unexpected dictionary files")
            files = {name: (built / name).read_bytes() for name in names}
            if any(orig.read(key) == value for key, value in files.items()):
                raise ValueError("Unchanged lexical or cost table")
            modified = replace(orig, files)
        jar.write_bytes(modified)
        subprocess.run([es / "jdk/bin/javac", "-J-XX:TieredStopAtLevel=1", "-proc:none", "-encoding", "UTF-8",
                        "-d", tmp, "-cp", cp, Path(__file__).with_name("KuroCheck.java")], check=True)
        subprocess.run([*java, PACKAGE + ".KuroCheck", source], check=True)
        package = replace(plugin, {JAR: modified})
        (work / "kuromoji.zip").write_bytes(package)
        stats.update(train_sha256=sha256((work / "train.jsonl").read_bytes()).hexdigest(),
                     lexicon_sha256=sha256((work / "lexicon.jsonl").read_bytes()).hexdigest(),
                     plugin_sha256=sha256(package).hexdigest(), verified_fst=True,
                     table_sha256={k.split("/")[-1]: sha256(files[k]).hexdigest() for k in sorted(names)})
        (work / "fit-k.json").write_text(json.dumps(stats, indent=2) + "\n")


if __name__ == "__main__":
    main()
