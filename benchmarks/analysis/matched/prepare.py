#!/usr/bin/env python3
"""Build split files and the one train-only lexicon consumed by both trainers."""
import argparse
from collections import Counter
import csv
import io
import json
from pathlib import Path, PurePosixPath
import re
import sys
import tarfile

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from corpora import SOURCES, KATAKANA, add_token, fetch, sha


PARTS = ("train", "dev", "test")
GSD_HASHES = {
    "train": "99f67fd88257e7cfe81d81c4b8ee98aff85fc22bb525d907475a2856c8cfa9f3",
    "dev": "18d266e29336ef619787a928d89d20f2e64188be70d5b37829e3aadc5bb6b841",
    "test": SOURCES["gsd"]["sha256"],
}
HIRAGANA = str.maketrans({v: k for k, v in KATAKANA.items()})
UPOS = {
    "ADJ": "形容詞", "ADP": "助詞", "ADV": "副詞", "AUX": "助動詞", "CCONJ": "接続詞",
    "DET": "連体詞", "INTJ": "感動詞", "NOUN": "名詞", "NUM": "名詞", "PART": "助詞",
    "PRON": "指示詞", "PROPN": "名詞", "PUNCT": "特殊", "SCONJ": "助詞", "SYM": "特殊",
    "VERB": "動詞",
}


def label(value):
    # A comma in a training label would introduce an extra JAG field.
    return value if value and not any(c in value for c in ',\t\r\n\0') else "*"


def encode(row):
    return json.dumps(row, ensure_ascii=False, separators=(",", ":")) + "\n"


def kwdlc(raw):
    files = {}
    with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as archive:
        for member in archive:
            if not member.isfile():
                continue
            path = member.name.split("/", 1)[1]
            if path.startswith("id/split_for_pas/") or (path.startswith("knp/") and path.endswith(".knp")):
                with archive.extractfile(member) as stream:
                    files[path] = stream.read().decode("utf-8")
    assignment = {}
    for part in PARTS:
        for doc in files[f"id/split_for_pas/{part}.id"].splitlines():
            if doc in assignment:
                raise ValueError(f"Repeated KWDLC document {doc}")
            assignment[doc] = part
    seen = set()
    for path in sorted(files):
        doc = PurePosixPath(path).stem
        if not path.endswith(".knp") or doc not in assignment:
            continue
        seen.add(doc)
        tags, gold, start = [], [], 0
        for line in files[path].splitlines():
            if line.startswith(("#", "*", "+")):
                continue
            if line == "EOS":
                yield assignment[doc], doc, "".join(t[0] for t in tags), tags, gold
                tags, gold, start = [], [], 0
                continue
            cols = re.split(" +", line, maxsplit=11)
            surface, reading, lemma = cols[:3]
            pos, sub, ct, cf = cols[3:10:2]
            kana = reading.translate(KATAKANA)
            if not re.fullmatch("[ァ-ヶヽヾー]+", kana):
                kana = None
            start = add_token(gold, start, surface, None if lemma == "*" else lemma, kana,
                              pos in SOURCES["kwdlc"]["content_pos"])
            if pos == "未定義語":
                pos, sub, ct, cf = "名詞", "普通名詞", "*", "*"
            tags.append((surface, pos, sub, ct, cf, label(lemma), kana.translate(HIRAGANA) if kana else "*"))
        if tags:
            raise ValueError(f"Missing EOS in {path}")
    if seen != assignment.keys():
        raise ValueError("Incomplete KWDLC split")


def gsd_tag(fields):
    word, lemma, upos, xpos = fields[1:5]
    pos, sub, ct = UPOS[upos], "*", "*"
    parts = xpos.split("-")
    if upos == "NOUN":
        sub = "サ変名詞" if "サ変" in xpos else "普通名詞"
        if parts[0] in ("接頭辞", "接尾辞"):
            pos, sub = parts[0], "名詞性名詞助数辞" if "助数詞" in xpos else "*"
    elif upos == "PROPN":
        sub = next((s for s in ("地名", "人名") if s in parts), "固有名詞")
    elif upos == "NUM":
        sub = "数詞"
    elif upos == "PRON":
        sub = "名詞形態指示詞"
    elif parts[0] == "助詞" or pos == "特殊":
        sub = parts[1] if len(parts) > 1 else "*"
    elif upos in ("VERB", "ADJ", "AUX"):
        ct = "-".join(parts[2:]) or "*"
    # UniDicInfo field 5 is pronunciation, not gold surface kana. Use in training only.
    info = next((x[11:] for x in fields[9].split("|") if x.startswith("UnidicInfo=")), "")
    values = next(csv.reader([info]))
    reading = values[4] if len(values) >= 5 else ""
    reading = reading.translate(HIRAGANA) if re.fullmatch("[ァ-ヶヽヾー]+", reading) else "*"
    return word, pos, sub, ct, "*", label(lemma) if lemma != "_" else "*", reading


def gsd(cache, sources, offline):
    for part, source in sources.items():
        raw = fetch(cache, source, offline)
        for block in raw.decode("utf-8").strip("\n").split("\n\n"):
            meta, tags, gold, pieces = {}, [], [], []
            start = 0
            for line in block.split("\n"):
                if line.startswith("# "):
                    key, _, value = line[2:].partition(" = ")
                    meta[key] = value
                    continue
                f = line.split("\t")
                if len(f) != 10 or f[0] != str(len(tags) + 1):
                    raise ValueError("Unexpected CoNLL-U token")
                tags.append(gsd_tag(f))
                start = add_token(gold, start, f[1], None if f[2] == "_" else f[2], None,
                                  f[3] in SOURCES["gsd"]["content_pos"])
                pieces.append(f[1])
                if "SpaceAfter=No" not in f[9].split("|"):
                    pieces.append(" ")
                    start += 1
            if "".join(pieces).rstrip(" ") != meta["text"]:
                raise ValueError(f"Surface mismatch for {meta['sent_id']}")
            yield part, meta["newdoc id"], meta["text"], tags, gold


def exclude(tag):
    # Shared bounds: Hayate's boundary lexicon and Lucene's binary dictionary layout.
    word, *_, lemma, reading = tag
    if not 1 <= len(word) <= 8:
        return "surface_length"
    if any(ord(c) > 0xffff for c in "".join(tag)):
        return "supplementary"
    if any(c.isspace() for c in word) or any(c in "".join(tag) for c in (',', '"', '\0')):
        return "space_or_delimiter"
    if len(lemma) > 15 or len(reading) > 63:
        return "attribute_length"
    return None


def write(root, name, corpus, sources):
    target = root / name
    target.mkdir(parents=True, exist_ok=True)
    result = {"corpus": name, "revision": SOURCES[name]["commit"], "sources": sources, "splits": {}}
    rows = {k: [] for k in PARTS}
    for part, doc, text, tags, gold in corpus:
        if not tags or not text or "\n" in text or "\r" in text:
            raise ValueError(f"Invalid sentence in {doc}")
        rows[part].append((doc, text, tags, gold))
    prior = {}
    vocab, excluded = Counter(), Counter()
    for part in PARTS:
        kept, docs, skipped = set(), {}, Counter()
        tokens = 0
        paths = [target / (part + ext) for ext in (".txt", ".jsonl", ".gold", ".groups")]
        with (paths[0].open("w", encoding="utf-8") as text_out, paths[1].open("w", encoding="utf-8") as train_out,
              paths[2].open("w", encoding="utf-8") as gold_out, paths[3].open("w") as group_out):
            for doc, text, tags, gold in rows[part]:
                if text in prior:
                    skipped[prior[text]] += 1
                    continue
                if part != "train" and text in kept:
                    skipped["duplicate"] += 1
                    continue
                kept.add(text)
                print(docs.setdefault(doc, len(docs)), file=group_out)
                tokens += len(tags)
                text_out.write(text + "\n")
                train_out.write(encode(tags))
                gold_out.write(encode(gold))
                if part == "train":
                    for tag in tags:
                        reason = exclude(tag)
                        if reason:
                            excluded[reason] += 1
                        else:
                            vocab[tag] += 1
        prior.update(dict.fromkeys(kept, part))
        result["splits"][part] = dict(original=len(rows[part]), sentences=len(rows[part])-sum(skipped.values()),
                                     utf8_bytes=paths[0].stat().st_size - len(rows[part]) + sum(skipped.values()),
                                     documents=len(docs), distinct=len(kept), removed=dict(skipped), tokens=tokens,
                                     sha256={p.name: sha(p.read_bytes()) for p in paths})
    path = target / "lexicon.jsonl"
    with path.open("w", encoding="utf-8") as out:
        for tag, count in sorted(vocab.items(), key=lambda x: (x[0][0], -x[1], x[0][1:])):
            out.write(encode([*tag, count]))
    result["lexicon"] = dict(source="train", rows=len(vocab), surfaces=len({t[0] for t in vocab}),
                              occurrences=sum(vocab.values()), excluded_occurrences=dict(excluded), sha256=sha(path.read_bytes()))
    (target / "split.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(name, {s: result["splits"][s]["sentences"] for s in PARTS}, result["lexicon"], flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    src = SOURCES["kwdlc"]
    write(args.output, "kwdlc", kwdlc(fetch(args.cache, src, args.offline)),
          {"archive": {k: src[k] for k in ("url", "file", "sha256")}})
    sources = {part: {"url": SOURCES["gsd"]["url"].replace("-test.", f"-{part}."),
                      "file": f"ja_gsd-ud-{part}.conllu", "sha256": GSD_HASHES[part]} for part in PARTS}
    write(args.output, "gsd", gsd(args.cache, sources, args.offline), sources)


if __name__ == "__main__":
    main()
