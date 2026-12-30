"""Nested, seed-paired training subsets and external dictionaries independent of split labels."""
from hashlib import sha256
from pathlib import Path
import json
import random
import sys
import tarfile

SIZES = (10000, 20000, 50000, 100000, 300000, 700000)
RATES = (1, 5, 10, 25, 50, 100)
SEEDS = tuple(range(317, 322))
JUMAN = "https://distfiles.macports.org/mecab/mecab-jumandic-7.0-20130310.tar.gz"
JHASH = "eaf216758edee9a159bc3d02507007318686b9537943268c4565cc1f9ef07f15"
HIRA = str.maketrans({i: i - 96 for i in range(0x30a1, 0x30f7)})


def digest(p):
    return sha256(p.read_bytes()).hexdigest()


def subset(root, dataset):
    lines = (root / dataset / "train.jsonl").read_bytes().splitlines(keepends=True)
    log = {}
    for seed in SEEDS:
        ids = list(range(len(lines)))
        random.Random(seed).shuffle(ids)
        for pct in RATES:
            n = max(1, (len(ids) * pct + 50) // 100)
            name = f"p{pct}-s{seed}"
            directory = root / dataset / name
            directory.mkdir(exist_ok=True)
            p = directory / "train.jsonl"
            p.write_bytes(b"".join(lines[i] for i in ids[:n]))
            log[name] = dict(sentences=n, sha256=digest(p))
    (root / dataset / "subsets.json").write_text(json.dumps(log, indent=2) + "\n")


def ipa(fields):
    word, _, _, _, p, sub, _, _, kind, form, base, yomi, *_ = fields
    p = {"記号": "特殊", "接頭詞": "接頭辞"}.get(p, p)
    if p == "名詞":
        sub = {"数": "数詞", "サ変接続": "サ変名詞", "固有名詞": "固有名詞"}.get(sub, "普通名詞")
    elif p != "助詞":
        sub = "*"
    return [word, p, sub, kind, form, base, yomi.translate(HIRA)]


def dictionary(root, source):
    if digest(root / "juman.tar.gz") != JHASH:
        raise ValueError("Wrong JUMAN archive")
    words = {}

    def add(fields, category):
        word, *_, base, reading = fields
        if not 1 <= len(word) <= 8 or not 1 <= len(base) <= 15 or not 1 <= len(reading) <= 63:
            return
        row = ",".join([word, "0", "0", "0", *fields[1:], "*"])
        if (max(row) > "\uffff" or any(c.isspace() for c in row) or '"' in row
                or "\0" in row or row.count(",") != 10 or ",," in row):
            return
        # Keep handcrafted entries ahead of automatically harvested entries. Resolve
        # homographs by source then lexical order. Never use a pretrained word cost.
        value = bytes([category]) + row.encode()
        key = word.encode()
        if key not in words or value < words[key]:
            words[key] = value

    with tarfile.open(root / "juman.tar.gz") as tar:
        for member in tar:
            if not member.name.endswith(".csv"):
                continue
            kind = Path(member.name).stem
            category = 2 if kind in ("Auto", "Wikipedia") else int(kind == "ContentW")
            for line in tar.extractfile(member):
                row = line.decode("utf-8", errors="replace")
                fields = row.rstrip().split(",", 10)
                if "\ufffd" not in row and len(fields) == 11 and fields[1].isdecimal():
                    add([fields[0], *fields[4:10]], category)
    print("JUMAN distinct", len(words), flush=True)
    for p in sorted((source / "vendor/ipadic").glob("*.csv")):
        for line in p.read_text(encoding="euc_jp", errors="replace").splitlines():
            fields = line.split(",")
            if "\ufffd" not in line and len(fields) == 13:
                add(ipa(fields), 3)
    if len(words) < max(SIZES):
        raise ValueError(f"Only {len(words)} usable surfaces")

    def order(word):
        return words[word][:1] + bytes([len(word.decode())]) + sha256(word).digest()
    sorted_words = sorted(words, key=order)
    manifest = {}
    for size in SIZES:
        path = root / f"dict-{size}.csv"
        with path.open("wb") as out:
            for key in sorted(sorted_words[:size]):
                out.write(words[key][1:] + b"\n")
        manifest[size] = digest(path)
        print(size, manifest[size], flush=True)
    (root / "dictionaries.json").write_text(json.dumps(manifest, indent=2) + "\n")


if __name__ == "__main__":
    root, src = map(Path, sys.argv[1:3])
    for dataset in sys.argv[3:]:
        subset(root, dataset)
    dictionary(root, src)
