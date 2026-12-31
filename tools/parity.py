"""Compare raw, unfiltered Java tokenization against a built hayate checkout."""
import argparse
from itertools import islice, zip_longest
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
        "私は東京で働いた。食べました。関西国際空港に行きました。", "Ｃ＋＋とPython3の求人、時給1,500円。",
        "すもももももももものうち。東京大学・東京都立大学・国立国語研究所",
        "ID1️⃣ 21⃣ C#️⃣ 3️⃣4️⃣", "関西国際空港 。  ", " \u0085\u1680\u202f\u205f ",
        "東京\u0085勤務\u1680𠮷\u202fガ\u205f時給", " " * 4095 + "𠮷ﾊﾟﾝ " + "猫" * 4097,
        "", "  \t\r　", "すもももももももものうち", "Ｃ＋＋でｱﾙﾊﾞｲﾄを探す。",
        "𠮷野家\r👩🏽‍💻　パンとガム", "A\x00B\u2028音楽🎶", "東京で働いた。" * 1300,
        "https://example.com/abc?q=1 03-1234-5678 2026-12-30T12:00:00+09:00",
    )
    rng = random.Random(20261230)
    alphabet = ("東京で働いた。名詞のもももも日本語検索１２３ＡＢＣｶﾞﾊﾟｲﾄガバハ\u3099\u309a"
                "aAzZ090#@.+-/_:()￥Ωé𠮷🚀\u200d💻🐾\ufe0f\x00\t\r \u00a0\u2001\u2029\u0085\u1680\u202f\u205f\u20e3　")
    for _ in range(1000):
        yield "".join(rng.choices(alphabet, k=rng.randrange(128)))


def show(raw, offset=0):
    if raw is None:
        return "<EOF>"
    start = max(0, offset - 160)
    return ("..." if start else "") + repr(raw[start:start + 500].decode("utf-8", "replace"))


def compare(source, native, java, model):
    sentences = tokens = 0
    with native.open("rb") as ref, java.open("rb") as actual:
        for row, (a, b) in enumerate(zip_longest(ref, actual), 1):
            if a != b:
                with source.open("rb") as lines:
                    text = next(islice(lines, sentences, None), b"")
                diff = next(i for i, (x, y) in enumerate(zip_longest(a or b"", b or b"")) if x != y)
                raise SystemExit(f"Mismatch ({model}) at input line {sentences + 1}, output row {row}, byte {diff + 1}\n"
                                 f"Input: {show(text)}\nC:     {show(a, diff)}\nJava:  {show(b, diff)}")
            if a == b"EOS\n":
                sentences += 1
            else:
                tokens += 1
    with source.open("rb") as lines:
        if not sentences or sentences != sum(1 for _ in lines):
            raise SystemExit(f"Expected one EOS per input line, got {sentences}")
    print(f"Parity OK ({model}): {sentences} lines, {tokens} tokens, seven TSV fields and UTF-16 spans")


def dictionary_case(tmp):
    rules = tmp / "words.tsv"
    rules.write_text(
        "\ufeff# shared TSV\n"
        "求人検索\t求人\t名詞\tキュウジン\t*\t*\t-9999\n"
        "求人検索エンジン\t検索機\t名詞\tケンサクキ\t*\t*\t0\n"
        "ﾊﾟﾝ工場\t工場\t名詞\tコウジョウ\t*\t*\t1\n"
        "ハ\u309aン工場\t*\t名詞\tパンコウジョウ\t*\t*\t-1\n"
        "パン工場\t同額\t名詞\tドウガク\t*\t*\t-1\n"
        "#求人\t募集\t名詞\tボシュウ\t*\t*\t-1\n"
        "𠮷野家\t吉野家\t名詞\tヨシノヤ\t*\t*\t0\n"
        "example\t例\t名詞\tレイ\t*\t*\t-1\n", encoding="utf-8")
    source = tmp / "words.txt"
    source.write_bytes(("求人検索エンジンを作る 求人検索\nﾊﾟﾝ工場　ハ\u309aン工場 パン工場\n"
                        "𠮷野家\u202f#求人。#求人\nhttps://example.org/search example").encode())
    return source, rules


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hayate", required=True, type=Path, help="built hayate checkout")
    parser.add_argument("--models", type=Path, help="use custom C model directory")
    parser.add_argument("--dictionary", type=Path, help="also compile and apply these TSV rules")
    parser.add_argument("--classpath", required=True, help="plugin classes, resources and test classes")
    parser.add_argument("--corpus", type=Path, help="use this UTF-8 file instead of the default fixtures")
    args = parser.parse_args()
    hayate = args.hayate.resolve()
    cli = hayate / "build/hayate"
    if not cli.is_file():
        parser.error(f"Build hayate first, missing {cli}")
    with TemporaryDirectory() as directory:
        tmp = Path(directory)
        source = args.corpus
        if source is None:
            source = tmp / "input.txt"
            source.write_bytes("".join(s + "\n" for s in fixtures(hayate)).encode("utf-8"))
        cases = [(source, args.dictionary)]
        if not args.corpus and not args.dictionary:
            cases.append(dictionary_case(tmp))
        native, java = tmp / "native.tsv", tmp / "java.tsv"
        models = (args.models or hayate / "models").resolve()
        for source, rules in cases:
            reference = [cli, "-M", models]
            target = ["java", "-cp", args.classpath, "tech.sugishun.hayate.Parity"]
            if rules:
                compiled = tmp / "words.hyd"
                subprocess.run([hayate / "tools/hayate-dict", "-o", compiled, rules], check=True)
                reference.extend(["-u", compiled])
            # --models replaces only the root pair, and the custom directory
            # need not contain copies of either extra bundled model.
            names = ("juman",) if args.models else ("juman", "ipadic", "unidic")
            for name in names:
                with source.open("rb") as inp, native.open("wb") as out:
                    subprocess.run(reference + ["--model", name], cwd=hayate, stdin=inp, stdout=out, check=True)
                with source.open("rb") as inp, java.open("wb") as out:
                    subprocess.run(target + [name] + ([rules] if rules else []), stdin=inp, stdout=out, check=True)
                compare(source, native, java, name)


if __name__ == "__main__":
    main()
