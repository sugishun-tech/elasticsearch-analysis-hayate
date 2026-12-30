#!/usr/bin/env python3
"""Adapt Kyoto University Text Corpus, locally converted from licensed Mainichi 1995.

Check out ku-nlp/KyotoCorpus at REVISION and run ./auto_conv -d /mnt/cdrom
there. Pass the checkout, not the CD, as SOURCE. Only dat/syn is read as
text. The distributed dat/num files do not contain the original surfaces.
"""
import argparse
from collections import Counter
from pathlib import Path
import re

from prepare import HIRAGANA, KATAKANA, SOURCES, add_token, label, sha, write

REVISION = "a8946d6f5c1d659d00af9e35b58f2e58572346a9"
ID_FILES = {
    "train.id": "d465ed763a2063a88e93419db1dd3ffd5218d62bf4a5d57d020286c539c5c80d",
    "full/dev.id": "0ab42f27af37de8e2df588a0e552c1e3043d2ece710593d4b20881837efdab30",
    "test.id": "64a24ec44cf3bb5540429c5e411ea15710432ab8a17bf04410ec25e289bf3f30",
}
SENTENCE_IDS = "18c8c0d55ff92c46d1c972a5ee2e9e2c3986555690ee62370967299321f96280"


def assignments(root):
    ids = {}
    for name, expected in ID_FILES.items():
        data = (root / "id" / name).read_bytes()
        if sha(data) != expected:
            raise ValueError(f"Unexpected KyotoCorpus id/{name}, check out {REVISION}")
        ids[name] = set(data.decode("ascii").splitlines())
    # The parsing split has no dev. Hold out the official PAS dev documents
    # from parsing train, retaining syntax-only documents in train.
    train, dev, test = ids["train.id"], ids["full/dev.id"], ids["test.id"]
    if not dev <= train or train & test:
        raise ValueError("Unexpected KyotoCorpus document overlap")
    return {doc: split for split, docs in (("train", train-dev), ("dev", dev), ("test", test))
            for doc in docs}


def validate_ids(ids):
    if sha(("\n".join(sorted(ids)) + "\n").encode("ascii")) != SENTENCE_IDS:
        raise ValueError("Expected all 38,406 unique KyotoCorpus sentence IDs")


def audit(root):
    """Audit the official split without needing or reconstructing any text."""
    parts = assignments(root)
    with_ids = []
    for path in sorted((root / "dat/num").glob("*.num")):
        with path.open(encoding="utf-8") as src:
            with_ids.extend(line.split()[1][5:] for line in src if line.startswith("# S-ID:"))
    validate_ids(with_ids)
    print("KyotoCorpus annotations only, before deduplication",
          dict(Counter(parts[sid.split("-")[0]] for sid in with_ids)))


def sentence_rows(paths, parts):
    seen = set()
    for path in paths:
        sid = None
        with path.open(encoding="utf-8") as stream:
            for n, raw in enumerate(stream, 1):
                line = raw.rstrip("\r\n")
                if line.startswith("# S-ID:"):
                    current = line.split()[1][5:]
                    if sid is not None or current in seen:
                        raise ValueError(f"Unexpected sentence ID at {path.name}:{n}")
                    seen.add(current)
                    sid = current
                    doc = sid.split("-")[0]
                    tags, gold, start = [], [], 0
                elif not line or line.startswith(("#", "* ", "+ ")):
                    continue
                elif sid is None:
                    raise ValueError(f"Missing S-ID at {path.name}:{n}")
                elif line == "EOS":
                    yield parts[doc], doc, "".join(t[0] for t in tags), tags, gold
                    sid = None
                else:
                    fields = line.split(" ", 11)
                    # 80 annotations in the pinned release omit a reading.
                    # The official converter collapses the resulting empty column.
                    if len(fields) >= 10 and fields[3].isdigit() and fields[2] in ("接尾辞", "名詞"):
                        fields.insert(1, "*")
                    if len(fields) < 11 or not all(f.isdigit() for f in fields[4:11:2]):
                        raise ValueError(f"Invalid morpheme at {path.name}:{n}")
                    word, reading, lemma = fields[:3]
                    pos, sub, kind, form = fields[3:10:2]
                    kana = reading.translate(KATAKANA)
                    if not re.fullmatch("[ァ-ヶヽヾー]+", kana):
                        kana = None
                    start = add_token(gold, start, word, None if lemma == "*" else lemma, kana,
                                      pos in SOURCES["kwdlc"]["content_pos"])
                    tags.append((word, pos, sub, kind, form, label(lemma),
                                 kana.translate(HIRAGANA) if kana else "*"))
        if sid is not None:
            raise ValueError(f"Missing EOS in {path.name}")
    validate_ids(seen)


def prepare_kyoto(source, output):
    root = Path(source)
    paths = sorted((root / "dat/syn").glob("*.knp"))
    if not paths:
        raise FileNotFoundError("KyotoCorpus dat/syn/*.knp missing. Run ./auto_conv -d /mnt/cdrom "
                                "using the licensed Mainichi 1995 CD-ROM in your KyotoCorpus checkout.")
    parts = assignments(root)
    src = {"url": f"https://github.com/ku-nlp/KyotoCorpus/tree/{REVISION}",
           "document_id_sha256": ID_FILES, "sorted_sentence_ids_sha256": SENTENCE_IDS,
           "split": "id/train.id minus id/full/dev.id, id/full/dev.id, id/test.id",
           "local_knp_sha256": {p.name: sha(p.read_bytes()) for p in paths}}
    SOURCES["kyoto"] = {"commit": REVISION, "content_pos": SOURCES["kwdlc"]["content_pos"]}
    write(Path(output), "kyoto", sentence_rows(paths, parts), src)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--audit-only", action="store_true", help="Verify only the public annotation IDs")
    args = parser.parse_args()
    if args.audit_only:
        audit(args.source)
    elif args.output:
        prepare_kyoto(args.source, args.output)
    else:
        parser.error("OUTPUT is required without --audit-only")
