"""Shared C and Java Hayate fits; the trainers are from the pinned Hayate source tree."""
import argparse
import array
import importlib.util
import json
from pathlib import Path
import struct
import subprocess
import sys

COSTS = (0.018, 0.18)


def module(source):
    spec = importlib.util.spec_from_file_location("trainer", source)
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


def setup(root, src, sizes):
    folder = src / "precision"
    for size in sizes:
        lex = root / f"lex-{size}"
        temp = lex.with_suffix(".tmp")
        module(folder / "lex.py").compile_lex(root / f"dict-{size}.csv", temp)
        temp.replace(lex)
    # A different shuffle of the training sentences and solver RNG per replicate.
    source = (folder / "train.c").read_text()
    for seed in range(317, 322):
        exe = root / f"fit-{seed}"
        if source.count("unsigned seed=317;") != 1:
            raise ValueError("unexpected C trainer")
        c = root / f"fit-{seed}.c"
        c.write_text(source.replace("unsigned seed=317;", f"unsigned seed={seed};"))
        subprocess.run(["cc", "-std=c17", "-O3", "-I", folder, c, folder / "precision.c", "-lm", "-o", exe],
                       check=True)


def sentences(path):
    with path.open(encoding="utf-8") as f:
        for line in f:
            yield [(s, tuple(tag)) for s, *tag in json.loads(line)]


def encode(path, output):
    with output.open("wb") as stream:
        for sentence in sentences(path):
            words = [s for s, _ in sentence]
            text = "".join(words)
            if not 0 < len(text) <= 65535:
                raise ValueError("invalid sentence")
            stream.write(struct.pack("<I", len(text)))
            stream.write(array.array("I", map(ord, text)))
            stream.write(b"".join(bytes(len(w)-1) + b"\1" for w in words))


def boundary(root, size, train, dest, cost, seed):
    dest.mkdir(exist_ok=True, parents=True)
    # Dev diagnostics are computed by the actual analyzer. A single train sentence
    # suffices for the solver's read-only diagnostic, with no access to held-out labels.
    binary = dest / "train.dat"
    encode(train, binary)
    with binary.open("rb") as f:
        while header := f.read(4):
            length = struct.unpack("<I", header)[0]
            record = f.read(5 * length)
            if length > 1:
                (dest / "probe.dat").write_bytes(header + record)
                break
        else:
            raise ValueError("No sentence has an internal boundary")
    subprocess.run([root / f"fit-{seed}", root / f"lex-{size}", binary, dest / "probe.dat",
                    dest / "refine.bin", str(cost), "1"], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
    binary.unlink()
    (dest / "probe.dat").unlink()


def tags(root, src, size, train, dest):
    t = module(src / "tags/train.py")
    t.corpus = sentences
    t.trace = lambda *args: None

    def dictionary(path):
        # The only training-time adapter: suppress the original 20k synthetic numerals.
        vocab, stems = {}, {}
        with path.open(encoding="utf-8") as f:
            for line in f:
                w, _, _, _, pos, sub, ct, cf, lemma, reading, _ = line.rstrip("\n").split(",")
                tag = pos, sub, ct, cf, lemma, t.normalize_yomi(w, reading)
                vocab[w] = tag
                if (pos, cf) in (("動詞", "基本連用形"), ("形容詞", "語幹")):
                    stems[w] = tag
        if len(vocab) != size:
            raise ValueError("vocabulary mismatch")
        return vocab, stems

    t.read_dictionary = dictionary
    t.compile_model(argparse.Namespace(dict=root / f"dict-{size}.csv", train=train, out=dest / "tags.bin",
                                       gain=0.9, depth=16))


def fit(root, src, size, train, dest, cost, seed):
    boundary(root, size, train, dest, cost, seed)
    tags(root, src, size, train, dest)


if __name__ == "__main__":
    setup(Path(sys.argv[1]), Path(sys.argv[2]), list(map(int, sys.argv[3:])))
