"""Offline checks for the published experiment; only the standard library is needed."""
import copy
import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import kyoto

from inputs import subset, RATES, SEEDS
from report_grid import read, render, validate

RESULTS = Path(__file__).resolve().parent / "results"


class Checks(unittest.TestCase):
    def test_nested(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            base = root / "sample"
            base.mkdir()
            lines = [str(i) for i in range(119)]
            (base/"train.jsonl").write_text("\n".join(lines) + "\n")
            subset(root, "sample")
            orders = set()
            for seed in SEEDS:
                prev = []
                for pct in RATES:
                    cur = (base/f"p{pct}-s{seed}/train.jsonl").read_text().splitlines()
                    self.assertEqual(len(cur), (len(lines)*pct + 50)//100)
                    self.assertEqual(cur[:len(prev)], prev)
                    prev = cur
                self.assertCountEqual(prev, lines)
                orders.add(tuple(prev))
            self.assertEqual(len(orders), len(SEEDS))

    def test_kyoto_reader(self):
        # Synthetic KNP, including a missing reading and a supplementary code point.
        with TemporaryDirectory() as tmp:
            source = Path(tmp)/"sample.knp"
            text = ("# S-ID:001-1\n* -1D\n+ -1D\n"
                    "猫 ねこ 猫 名詞 6 普通名詞 1 * 0 * 0 NIL\n"
                    "𠮷 𠮷 名詞 6 人名 5 * 0 * 0 NIL\nEOS\n")
            source.write_text(text)
            with patch.object(kyoto, "SENTENCE_IDS", kyoto.sha(b"001-1\n")):
                [(part, doc, original, tags, gold)] = list(kyoto.sentence_rows([source], {"001":"test"}))
                self.assertEqual((part, doc, original), ("test", "001", "猫𠮷"))
                self.assertEqual(tags[1][-1], "*")
                self.assertEqual(tuple(gold[1][:2]), (1,3))
                source.write_text(text + text)
                with self.assertRaisesRegex(ValueError, "Unexpected sentence ID"):
                    list(kyoto.sentence_rows([source], {"001":"test"}))
                source.write_text(text[:-4])
                with self.assertRaisesRegex(ValueError, "Missing EOS"):
                    list(kyoto.sentence_rows([source], {"001":"test"}))

    def test_reject_wrong_pair(self):
        with (RESULTS / "pairs.jsonl").open() as f:
            row = json.loads(next(f))
        meta = read(RESULTS / "experiment.json")
        validate(row, meta)
        for path, bad in [(("train",), "bad"), (("lexicon",), "bad"), (("h", "param"), 0),
                          (("k", "raw", "hit"), 0), (("k", "ndcg"), []), (("h", "ns"), [0]*3)]:
            item = copy.deepcopy(row)
            at = item
            for key in path[:-1]:
                at = at[key]
            at[path[-1]] = bad
            with self.assertRaises(ValueError):
                validate(item, meta)

    def test_exact_replay(self):
        with TemporaryDirectory() as tmp:
            dest = Path(tmp)
            for name in ("pairs.jsonl", "experiment.json", "isolated.json", "full-search.json"):
                shutil.copyfile(RESULTS / name, dest / name)
            render(dest)
            for name in ("trials.tsv", "summary.tsv", "REPORT.md", "ranking.tsv"):
                self.assertEqual((dest/name).read_bytes(), (RESULTS/name).read_bytes(), name)
            for name, key in [("isolated.json", "hash"), ("full-search.json", "sha256")]:
                path = dest / name
                data = read(path)
                record = data["rows"][0] if name == "isolated.json" else data["kwdlc"]["h"]
                record[key] = "changed"
                path.write_text(json.dumps(data))
                with self.assertRaisesRegex(ValueError, "mismatch"):
                    render(dest)
                shutil.copyfile(RESULTS/name, path)
            p = dest / "pairs.jsonl"
            lines = p.read_text().splitlines(keepends=True)
            p.write_text("".join(lines[1:]))
            with self.assertRaisesRegex(ValueError, "Incomplete grid"):
                render(dest)
            p.write_text("".join(lines + lines[:1]))
            with self.assertRaisesRegex(ValueError, "Duplicate"):
                render(dest)


if __name__ == "__main__":
    unittest.main()
