#!/usr/bin/env python3
"""Build gold data with Python 3.10+.  No corpus text belongs in the repository.

Run: python3 corpora.py CACHE_DIR INPUT_DIR [--offline]
Each input line and its JSONL row represent one sentence. The token layout is
[start_utf16, end_utf16_exclusive, surface, lemma, katakana_reading, content].
The content flag is a POS-based evaluation convention, not a relevance judgment.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path, PurePosixPath
import re
import tarfile
from urllib.request import urlopen


KWDLC = "c6ae49d29eca4e1134c6676d682adf5ed6a25f5a"
GSD = "33e7310b58308e85fd2b33a2fc3ef3e434f821c7"
SOURCES = {
    "kwdlc": {
        "commit": KWDLC,
        "file": "KWDLC.tar.gz",
        "url": f"https://codeload.github.com/ku-nlp/KWDLC/tar.gz/{KWDLC}",
        "sha256": "0aec50c1ae4e01258567cdd5edbc794e9885cd776603b05d7da5462dcda6b81f",
        "notes": f"https://github.com/ku-nlp/KWDLC/blob/{KWDLC}/README.md",
        "split": "id/split_for_pas/test.id, excluding exact train.id sentences",
        "labels": "JUMAN/KNP, original lemma and surface reading (full-width kana only)",
        "content_pos": ["名詞", "動詞", "形容詞", "副詞"],
    },
    "gsd": {
        "commit": GSD,
        "file": "ja_gsd-ud-test.conllu",
        "url": f"https://raw.githubusercontent.com/UniversalDependencies/UD_Japanese-GSD/{GSD}/ja_gsd-ud-test.conllu",
        "sha256": "5f50ee6ed45c7ebda3787e593eaf5e9a225f25e53f6b4b32df778031862c843f",
        "notes": f"https://github.com/UniversalDependencies/UD_Japanese-GSD/blob/{GSD}/README.md",
        "split": "UD Japanese GSD r2.19 test, UD Japanese GSD contributors (CC BY-SA 4.0)",
        "labels": "short units, CoNLL-U LEMMA and UPOS, no surface reading",
        "content_pos": ["NOUN", "PROPN", "NUM", "VERB", "ADJ", "ADV"],
    },
}
KATAKANA = str.maketrans({c: c + 0x60 for c in (*range(0x3041, 0x3097), 0x309D, 0x309E)})


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def fetch(cache, source, offline):
    path = cache / source["file"]
    if path.exists() or offline:
        raw = path.read_bytes()
    else:
        with urlopen(source["url"], timeout=120) as response:
            raw = response.read()
    if sha(raw) != source["sha256"]:
        raise ValueError(f"Unexpected SHA-256 for {path}: {sha(raw)}")
    if not path.exists():
        path.write_bytes(raw)
    return raw


def add_token(tokens, start, surface, lemma, reading, content):
    if not surface:
        raise ValueError("Empty surface")
    end = start + len(surface.encode("utf-16-le")) // 2
    tokens.append([start, end, surface, lemma, reading, content])
    return end


def kwdlc(raw):
    # Read selected members in memory, without extracting paths to disk.
    files = {}
    with tarfile.open(fileobj=io.BytesIO(raw), mode="r:gz") as archive:
        for member in archive:
            if not member.isfile():
                continue
            path = member.name.split("/", 1)[1]
            if (path.startswith("knp/") and path.endswith(".knp")) or path.startswith("id/split_for_pas/"):
                with archive.extractfile(member) as stream:
                    files[path] = stream.read().decode("utf-8")
    ids = {s: set(files[f"id/split_for_pas/{s}.id"].splitlines()) for s in ("train", "test")}
    if ids["train"] & ids["test"]:
        raise ValueError("KWDLC train and test documents overlap")
    train, test = [], []
    documents = set()
    for path in sorted(files):
        doc = PurePosixPath(path).stem
        if not path.endswith(".knp") or doc not in ids["train"] and doc not in ids["test"]:
            continue
        documents.add(doc)
        tokens = []
        start = 0
        for line in files[path].splitlines():
            if line.startswith(("#", "*", "+")):
                continue
            if line == "EOS":
                text = "".join(t[2] for t in tokens)
                if doc in ids["train"]:
                    train.append(text)
                else:
                    test.append((doc, text, tokens))
                tokens = []
                start = 0
                continue
            # Split ASCII spaces only. Preserve original character width and spelling.
            surface, reading, lemma, pos, _ = re.split(" +", line, maxsplit=4)
            reading = reading.translate(KATAKANA)
            if not re.fullmatch("[ァ-ヶヽヾー]+", reading):
                reading = None
            start = add_token(tokens, start, surface, None if lemma == "*" else lemma, reading,
                              pos in SOURCES["kwdlc"]["content_pos"])
        if tokens:
            raise ValueError(f"Missing EOS in {path}")
    if documents != ids["train"] | ids["test"]:
        raise ValueError("Missing KWDLC documents")
    if sha(("\n".join(train) + "\n").encode()) != "8315f434645ba7d60a0130720f7b259a07bc9b7ce357b015e4bca90192f7158f":
        raise ValueError("KWDLC train text does not match the training split")
    return test, set(train)


def gsd(raw):
    test = []
    for block in raw.decode("utf-8").strip("\n").split("\n\n"):
        meta, tokens, pieces = {}, [], []
        start = 0
        for line in block.split("\n"):
            if line.startswith("# "):
                key, _, value = line[2:].partition(" = ")
                meta[key] = value
                continue
            fields = line.split("\t")
            if len(fields) != 10 or fields[0] != str(len(tokens) + 1):
                raise ValueError("Unexpected CoNLL-U row or multiword token")
            surface, lemma, pos = fields[1:4]
            # UniDic's lexeme reading and phonetic pronunciation are not surface readings.
            start = add_token(tokens, start, surface, None if lemma == "_" else lemma, None,
                              pos in SOURCES["gsd"]["content_pos"])
            pieces.append(surface)
            if "SpaceAfter=No" not in fields[9].split("|"):
                pieces.append(" ")
                start += 1
        text = meta["text"]
        if "".join(pieces).rstrip(" ") != text:
            raise ValueError(f"CoNLL-U surface/spacing mismatch in {meta['sent_id']}")
        test.append((meta["newdoc id"], text, tokens))
    return test, set()


def save(output, name, test, train):
    # Remove every exact train match first, then keep the first annotation for
    # each distinct test sentence in the pinned corpus order.
    unique = {}
    overlap = 0
    for doc, text, tokens in test:
        if not tokens or not text or "\n" in text or "\r" in text:
            raise ValueError(f"Invalid sentence in {doc}")
        if text in train:
            overlap += 1
        else:
            unique.setdefault(text, (doc, tokens))
    lines = "".join(text + "\n" for text in unique).encode()
    gold = "".join(json.dumps(tokens, ensure_ascii=False, separators=(",", ":")) + "\n"
                   for _, tokens in unique.values()).encode()
    (output / f"{name}.txt").write_bytes(lines)
    (output / f"{name}.jsonl").write_bytes(gold)
    words = [tok for _, tokens in unique.values() for tok in tokens]
    return {
        "source": SOURCES[name],
        "test_sentences": len(test),
        "train_matches_removed": overlap if name == "kwdlc" else None,
        "duplicates_removed": len(test) - overlap - len(unique),
        "sentences": len(unique), "documents": len({doc for doc, _ in unique.values()}),
        "tokens": len(words), "lemmas": sum(t[3] is not None for t in words),
        "readings": sum(t[4] is not None for t in words), "content": sum(t[5] for t in words),
        "utf8_bytes_without_newlines": len(lines) - len(unique),
        "txt_sha256": sha(lines), "jsonl_sha256": sha(gold),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--offline", action="store_true", help="Require both cached files")
    args = parser.parse_args()
    args.cache.mkdir(parents=True, exist_ok=True)
    args.output.mkdir(parents=True, exist_ok=True)
    metadata = {}
    for name, parse in (("kwdlc", kwdlc), ("gsd", gsd)):
        raw = fetch(args.cache, SOURCES[name], args.offline)
        stats = metadata[name] = save(args.output, name, *parse(raw))
        print(name, stats["sentences"], "sentences,", stats["tokens"], "tokens")
    (args.output / "corpora.json").write_bytes((json.dumps(metadata, ensure_ascii=False, indent=2) + "\n").encode())


if __name__ == "__main__":
    main()
