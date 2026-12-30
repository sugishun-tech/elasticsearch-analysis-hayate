"""Offline regression tests. No corpus, trainer or Elasticsearch installation required."""
import csv
import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
from unittest import TestCase, main
import numpy as np

import report
import score
from measure import HERE

RESULTS = HERE / "results"


class MatchedTests(TestCase):
    def test_exact_replay(self):
        with TemporaryDirectory() as tmp:
            dest = Path(tmp) / "results"
            shutil.copytree(RESULTS, dest)
            files = ("speed.tsv", "metrics.tsv", "differences.tsv", "REPORT.md")
            for name in files:
                (dest / name).unlink()
            report.render(dest)
            for name in files:
                self.assertEqual((dest / name).read_bytes(), (RESULTS / name).read_bytes(), name)

    def test_bad_lexicon(self):
        with TemporaryDirectory() as tmp:
            dest = Path(tmp) / "results"
            shutil.copytree(RESULTS, dest)
            p = dest / "kwdlc/fit-k.json"
            data = json.loads(p.read_text())
            data["lexicon_sha256"] = "x"
            p.write_text(json.dumps(data))
            with self.assertRaisesRegex(ValueError, "training mismatch"):
                report.metadata(dest)

    def test_bad_timing(self):
        splits = report.metadata(RESULTS)
        with TemporaryDirectory() as tmp:
            dest = Path(tmp)
            rows = list(report.read(RESULTS / "times.tsv"))
            rows[0]["checksum"] = "0"
            with (dest / "times.tsv").open("w") as out:
                writer = csv.DictWriter(out, fieldnames=rows[0].keys(), delimiter="\t")
                writer.writeheader()
                writer.writerows(rows)
            with self.assertRaisesRegex(ValueError, "Output changed"):
                report.throughput(dest, splits)

    def test_document_counts(self):
        with TemporaryDirectory() as tmp:
            base = Path(tmp) / "gsd"
            base.mkdir()
            (base / "dev.txt").write_text("山\n海\n")
            (base / "dev.groups").write_text("0\n0\n")
            (base / "dev.gold").write_text('[[0,1,"山","山",null,true]]\n[[0,1,"海","海",null,true]]\n')
            for v, e in score.SYSTEMS:
                folder = base / v / e
                folder.mkdir(parents=True)
                for p in score.profiles("gsd"):
                    drop = e == "kuromoji" and p == "search"
                    data = '[[0,1,"山",0,1]]\n' + ('[]\n' if drop else '[[0,1,"海",0,1]]\n')
                    (folder / f"dev.{p}.jsonl").write_text(data)
            rows = list(score.documents(base, "dev", {"山"}))
            self.assertEqual(len(rows), 4)
            self.assertEqual(rows[-1], ("gsd", "dev", 0, "search", 2, 2, 1, *(2, 2, 1, 1, 1, 0)*2))

    def test_pairing_and_direction(self):
        # Both arms have equal system outputs in release, perfect vs zero in refit.
        docs = np.array([[n, 0, n, n//2, 0, n, n//2, 0, n, n, 0, n, 0, 0] for n in (1, 2, 5)])
        self.assertEqual(report.intervals({"base": docs})["base"].tolist(), [[0, 0], [1, 1]])


if __name__ == "__main__":
    main()
