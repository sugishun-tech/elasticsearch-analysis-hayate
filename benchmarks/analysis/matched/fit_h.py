#!/usr/bin/env python3
"""Fit Hayate 0.5.0 offline using the shared train lexicon from prepare.py.

Run with a little-endian host, Python 3, a C17 compiler and JDK 21 after
building the ES9 plugin from this checkout. The boundary trainer concatenates
the gold surfaces in each sentence. Epoch 20 is always used (cost 0.18,
seed 317). Dev boundary counts are diagnostics only. Context trees learn
from train annotations, with synthetic numeral dictionary entries removed.
The benchmark ZIP changes only the two models and Engine's resource checks.
"""
import argparse
from hashlib import sha256
from importlib.util import module_from_spec, spec_from_file_location
from io import BytesIO
import json
from pathlib import Path
import re
import struct
import subprocess
import sys
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[3]
PACKAGE = "tech/sugishun/hayate/"
COST = "0.18"
CHECKPOINTS = [1, 5, 10, 15, 20]


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def read(path):
    with path.open(encoding="utf-8") as stream:
        for row in stream:
            yield json.loads(row)


def inputs(base, work):
    # Both trainers see exactly the same ordered list of entries. The upstream
    # boundary compiler uses the first coarse POS for an ambiguous surface.
    words = set()
    entries = set()
    with (work / "dict").open("w", encoding="utf-8") as out:
        for word, pos, sub, kind, form, lemma, reading, freq in read(base / "lexicon.jsonl"):
            fields = [word, "0", "0", str(-freq), pos, sub, kind, form, lemma, reading, "*"]
            if (not 1 <= len(word) <= 8 or max(word) > "\uffff" or word.isspace()
                    or any(re.search(r'[,"\t\r\n\x00]', value) for value in fields)):
                raise ValueError("Invalid shared dictionary entry")
            out.write(",".join(fields) + "\n")
            words.add(word)
            entries.add((word, pos, sub, kind, form, lemma, reading))
    for split in ("train", "dev"):
        # Only the surfaces and EOS boundaries are read by precision/train.py.
        with (work / (split + ".JAG")).open("w", encoding="utf-8") as out:
            for sentence in read(base / (split + ".jsonl")):
                for token in sentence:
                    word = token[0]
                    if split == "train" and word in words and tuple(token) not in entries:
                        raise ValueError("Train tag absent from shared dictionary")
                    if not word or re.search(r"[\t\r\n\x00]", word):
                        raise ValueError("Invalid JAG surface")
                    out.write(word + "\t*\n")
                out.write("EOS\n")
    return words


def fit_boundary(source, work, words):
    model = work / "refine.bin"
    path = work / "refine"
    command = [sys.executable, "-B", source / "precision/train.py", work, "--work", path,
               "--cost", COST, "--epochs", str(max(CHECKPOINTS)), "-o", model]
    proc = subprocess.run(command, text=True, stderr=subprocess.PIPE)
    print(proc.stderr, file=sys.stderr, end="", flush=True)
    proc.check_returncode()
    if not re.search(rf"^{len(words)} surfaces,", proc.stderr, re.MULTILINE):
        raise ValueError("Hayate boundary vocabulary mismatch")
    scores = {}
    for line in proc.stderr.splitlines():
        stats = re.fullmatch(r"dev epoch=(\d+) float=\S+ q8=\S+ TP=(\d+) FP=(\d+) FN=(\d+)", line)
        if stats:
            epoch, tp, fp, fn = map(int, stats.groups())
            scores[epoch] = 2 * tp / (2 * tp + fp + fn)
    if list(scores) != CHECKPOINTS:
        raise ValueError("Unexpected checkpoints")
    # Checkpoints are diagnostics only. Both arms use fixed hyperparameters.
    return {"cost": float(COST), "epochs": max(CHECKPOINTS), "seed": 317,
            "dev_q8_boundary_f1": scores}


def fit_tags(base, source, work, words):
    spec = spec_from_file_location("hayate_tags", source / "tags/train.py")
    trainer = module_from_spec(spec)
    spec.loader.exec_module(trainer)
    original_reader = trainer.read_dictionary

    def shared_dictionary(path):
        vocab, stems = original_reader(path)
        # Remove automatic decimal surface augmentation (0..9999 in two widths).
        # Keep any numerals that actually belong to the shared dictionary.
        return {s: t for s, t in vocab.items() if s in words}, stems

    def annotated(path):
        # Read JSONL directly: a comma in a non-dictionary token cannot
        # shift the positions of JAG's comma-separated grammatical fields.
        for row in read(path):
            yield [(word, tuple(tag)) for word, *tag in row]

    trainer.read_dictionary = shared_dictionary
    trainer.corpus = annotated
    args = argparse.Namespace(dict=work / "dict", train=base / "train.jsonl",
                              out=work / "tags.bin", depth=16, gain=0.9)
    trainer.compile_model(args)
    model = args.out.read_bytes()
    magic, _, _, _, hot, cold, pool, count, _ = struct.unpack_from("<8s8I", model)
    if magic != b"HTAG0001" or count != len(words) + 3:
        raise ValueError("Unexpected Hayate tag model header")
    first = 40 + 65536 * 4 + 8 * (hot + cold)
    vocabulary = set()
    for i in range(3, count):
        offset = struct.unpack_from("<I", model, first + i * 20 + 8)[0] + len(model) - pool
        vocabulary.add(model[offset:model.index(0, offset)].decode())
    if vocabulary != words:
        raise ValueError("Hayate tag vocabulary mismatch")
    return {"depth": args.depth, "gain": args.gain, "synthetic_numerals_added": 0}


def replace(archive, output, updates):
    with ZipFile(archive) as src, ZipFile(output, "w") as dst:
        if not updates.keys() <= set(src.namelist()):
            raise ValueError("Unexpected plugin layout")
        for info in src.infolist():
            name = info.filename
            dst.writestr(info, updates[name] if name in updates else src.read(info))


def package(plugin, base, work):
    # Leave all inference and filtering code untouched. Bind the two new
    # resources using the same length and SHA-256 checks as the release.
    with ZipFile(plugin) as archive:
        jar_name, = [name for name in archive.namelist() if name.endswith(".jar")]
        original = work / jar_name
        original.write_bytes(archive.read(jar_name))
    text = (ROOT / "src/main/java" / PACKAGE / "Engine.java").read_text(encoding="utf-8")
    updates = {}
    for name in ("refine.bin", "tags.bin"):
        data = (work / name).read_bytes()
        updates[PACKAGE + name] = data
        pattern = rf'load\("{re.escape(name)}", \d+,\s*"[a-f0-9]{{64}}"\)'
        text, count = re.subn(pattern, f'load("{name}", {len(data)},\n            "{sha256(data).hexdigest()}")', text)
        if count != 1:
            raise ValueError("Unexpected model resource check")
    source = work / "Engine.java"
    source.write_text(text, encoding="utf-8")
    subprocess.run(["javac", "-J-XX:TieredStopAtLevel=1", "--release", "21", "-encoding", "UTF-8",
                    "-proc:none", "-d", work, "-cp", original, source], check=True)
    engine = PACKAGE + "Engine.class"
    updates[engine] = (work / engine).read_bytes()
    jar = BytesIO()
    replace(original, jar, updates)
    replace(plugin, base / "hayate.zip", {jar_name: jar.getvalue()})


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("source", type=Path, help="Hayate 0.5.0 source tree")
    args = parser.parse_args()
    base, source = args.corpus.resolve(), args.source.resolve()
    version = (ROOT / "VERSION").read_text().strip()
    plugin = ROOT / "build/distributions" / f"analysis-hayate-{version}-es9.zip"
    work = base / "h"
    work.mkdir(exist_ok=True)
    words = inputs(base, work)
    boundary = fit_boundary(source, work, words)
    tags = fit_tags(base, source, work, words)
    package(plugin, base, work)
    files = [base / "train.jsonl", base / "dev.jsonl", base / "lexicon.jsonl",
             work / "refine.bin", work / "tags.bin", plugin, base / "hayate.zip"]
    info = {"engine": "hayate", "surfaces": len(words), "boundary": boundary, "tags": tags,
            "sha256": {path.name: digest(path) for path in files}}
    (base / "fit-h.json").write_text(json.dumps(info, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
