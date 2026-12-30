"""Small, offline checks for the scoring and the published raw measurements."""
import json
from pathlib import Path
import shutil
import tempfile
import unittest

import numpy as np

import accuracy
import ranking
import summarize

HERE = Path(__file__).resolve().parent
RESULTS = HERE / "results"


class MetricsTest(unittest.TestCase):
    def test_relevance(self):
        self.assertEqual(ranking.metrics("0000000000", 4), (0, 0, 0, 0, 0))
        self.assertEqual(ranking.metrics("1111111111", 20), (1, 1, 0.5, 1, 1))
        ndcg, rr, recall, hit1, hit10 = ranking.metrics("0100000000", 2)
        self.assertAlmostEqual(ndcg, 1 / (np.log2(3) + 1))
        self.assertEqual((rr, recall, hit1, hit10), (0.5, 0.5, 0, 1))

    def test_paired_bootstrap(self):
        values = np.arange(60, dtype=float).reshape(10, 2, 3)
        sampled = ranking.bootstrap(values)
        # Drawing each engine's indices independently would break this invariant.
        np.testing.assert_allclose(sampled[:, 1, :] - sampled[:, 0, :], 3.0)
        self.assertEqual(sampled.shape, (ranking.RESAMPLES, 2, 3))

    def test_offsets_and_labels(self):
        original = "𠮷田と海。"
        gold = [[0, 3, "𠮷田", "𠮷田", None, True], [3, 4, "と", "と", "ト", False],
                [4, 5, "海", "海", "ウミ", True], [5, 6, "。", "。", None, False]]
        source, expected, readable = accuracy.reference(json.dumps(gold), original, ("raw", "base", "reading", *accuracy.CONTENT))
        self.assertEqual(expected["raw"], {(0, 3), (3, 4), (4, 5)})
        self.assertEqual(expected["standard"], {(0, 3, "𠮷田"), (4, 5, "海")})
        reading = [[0, 3, "ヨシダ", 0, 1], [3, 4, "と", 1, 1], [4, 5, "うみ", 2, 1]]
        _, actual = accuracy.predictions(json.dumps(reading), "reading", source, readable)
        self.assertEqual(actual, expected["reading"])
        with self.assertRaises(ValueError):
            accuracy.predictions('[[0,1,"x",0,1]]', "base", source, readable)
        self.assertEqual(accuracy.key("search", 0, 4, "ｻｰﾊﾞｰ"), (0, 4, "サーバ"))
        self.assertEqual(accuracy.key("search", 0, 2, "カー"), (0, 2, "カー"))

    def test_archived_measurements(self):
        meta = json.loads((RESULTS / "environment.json").read_text(encoding="utf-8"))
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "results"
            shutil.copytree(RESULTS, dest)
            timings = summarize.speed(dest, meta)
            self.assertEqual(len(timings), 21)
            checks = summarize.cases(dest, meta)
            self.assertEqual(sum(x["total"] for x in checks), 132)
            scores = ranking.load(dest)
            ranking.write_reports(dest, scores, ranking.bootstrap(scores))
            summarize.tables(dest, timings, checks)
            for name in ("speed.tsv", "cases.tsv", "ranking.tsv", "filter-effect.tsv", "REPORT.md"):
                self.assertEqual((dest / name).read_bytes(), (RESULTS / name).read_bytes(), name)
            sample = dest / "times-1-hayate.tsv"
            lines = sample.read_text().splitlines()
            sample.write_text("\n".join(lines[:-1]) + "\n")
            with self.assertRaisesRegex(ValueError, "Incomplete timing"):
                summarize.speed(dest, meta)


if __name__ == "__main__":
    unittest.main()
