"""Compare raw, unfiltered Java tokenization against a built hayate 0.5.0 checkout."""
import argparse
from itertools import islice, zip_longest
import os
from pathlib import Path
import random
import subprocess
from tempfile import TemporaryDirectory


def fixtures(hayate):
    paths = sorted((hayate / "bench/data").glob("*.txt"))
    if not paths:
        raise SystemExit("Expected bench/data/*.txt in the hayate checkout")
    for path in paths:
        with path.open(encoding="utf-8") as source:
            for line in source:
                yield line.rstrip("\n")
    for name in ("gold", "gold_holdout", "practical"):
        with (hayate / f"tests/{name}.tsv").open(encoding="utf-8") as source:
            for line in source:
                if line.strip() and not line.startswith("#"):
                    yield line.split("\t")[1]
    yield from (
        "", "  \t\r　", "すもももももももものうち", "Ｃ＋＋でｱﾙﾊﾞｲﾄを探す。",
        "𠮷野家\r👩🏽‍💻　パンとガム", "A\x00B\u2028音楽🎶", "東京で働いた。" * 1300,
        "https://example.com/abc?q=1 03-1234-5678 2026-12-30T12:00:00+09:00",
    )
    rng = random.Random(20261230)
    alphabet = ("東京で働いた。名詞のもももも日本語検索１２３ＡＢＣｶﾞﾊﾟｲﾄガバハ\u3099\u309a"
                "aAzZ090#@.+-/_:()￥Ωé𠮷🚀\u200d💻🐾\ufe0f\x00\t\r \u00a0\u2001\u2029　")
    for _ in range(1000):
        yield "".join(rng.choices(alphabet, k=rng.randrange(128)))


def show(raw, offset=0):
    if raw is None:
        return "<EOF>"
    start = max(0, offset - 160)
    return ("..." if start else "") + repr(raw[start:start + 500].decode("utf-8", "replace"))


def compare(source, native, java):
    sentences = tokens = 0
    with native.open("rb") as ref, java.open("rb") as actual:
        for row, (a, b) in enumerate(zip_longest(ref, actual), 1):
            if a != b:
                with source.open("rb") as lines:
                    text = next(islice(lines, sentences, None), b"")
                diff = next(i for i, (x, y) in enumerate(zip_longest(a or b"", b or b"")) if x != y)
                raise SystemExit(f"Mismatch at input line {sentences + 1}, output row {row}, byte {diff + 1}\n"
                                 f"Input: {show(text)}\nC:     {show(a, diff)}\nJava:  {show(b, diff)}")
            if a == b"EOS\n":
                sentences += 1
            else:
                tokens += 1
    with source.open("rb") as lines:
        if not sentences or sentences != sum(1 for _ in lines):
            raise SystemExit(f"Expected one EOS per input line, got {sentences}")
    print(f"Parity OK: {sentences} lines, {tokens} tokens, seven TSV fields and UTF-16 spans")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hayate", required=True, type=Path, help="built hayate 0.5.0 checkout")
    parser.add_argument("--classpath", required=True, help="plugin classes, resources and test classes")
    parser.add_argument("--corpus", type=Path, help="use this UTF-8 file instead of the default fixtures")
    args = parser.parse_args()
    hayate = args.hayate.resolve()
    cli = hayate / "build/hayate"
    if not cli.is_file():
        parser.error(f"Build hayate first, missing {cli}")
    with TemporaryDirectory() as tmp:
        source = args.corpus
        if source is None:
            source = Path(tmp) / "input.txt"
            source.write_bytes("".join(s + "\n" for s in fixtures(hayate)).encode("utf-8"))
        native, java = Path(tmp) / "native.tsv", Path(tmp) / "java.tsv"
        env = os.environ.copy()
        env.pop("HAYATE_MODELS", None)
        with source.open("rb") as inp, native.open("wb") as out:
            subprocess.run([cli], cwd=hayate, stdin=inp, stdout=out, env=env, check=True)
        with source.open("rb") as inp, java.open("wb") as out:
            subprocess.run(["java", "-cp", args.classpath, "tech.sugishun.hayate.Parity"],
                           stdin=inp, stdout=out, check=True)
        compare(source, native, java)


if __name__ == "__main__":
    main()
