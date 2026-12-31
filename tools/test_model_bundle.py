"""Check the manifest contract without compiling a plugin or downloading models."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import model_bundle


class BundleTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        self.sums = self.folder / "SHA256SUMS"
        self.data = {"refine.bin": b"HPLEX002a", "tags.bin": b"HTAG0001bc"}
        for name, data in self.data.items():
            (self.folder / name).write_bytes(data)

    def checksums(self, prefix=""):
        return "".join(f"{sha256(data).hexdigest()}  {prefix}{name}\n" for name, data in self.data.items())

    def test_repo_and_trained_layout(self):
        for prefix in ("models/", ""):
            self.sums.write_text(self.checksums(prefix))
            resources = model_bundle.resources(self.folder)
            props = dict(row.split("=") for row in resources["models.properties"].decode().splitlines())
            for name, data in self.data.items():
                self.assertEqual(data, resources[name])
                self.assertEqual(str(len(data)), props[name + ".size"])
                self.assertEqual(sha256(data).hexdigest(), props[name + ".sha256"])

    def test_bundled_and_custom(self):
        self.sums.write_text(self.checksums())
        for name in ("ipadic", "unidic", "custom"):
            directory = self.folder / name
            directory.mkdir()
            lines = []
            for filename, raw in self.data.items():
                data = raw + name.encode()
                (directory / filename).write_bytes(data)
                lines.append(f"{sha256(data).hexdigest()}  {filename}\n")
            (directory / "SHA256SUMS").write_text("".join(lines))
        standard = model_bundle.bundled(self.folder)
        custom = model_bundle.bundled(self.folder, self.folder / "custom")
        self.assertEqual(len(standard), 9)
        for filename, data in self.data.items():
            self.assertEqual(standard[filename], data)
            self.assertEqual(custom[filename], data + b"custom")
            for name in ("ipadic", "unidic"):
                key = name + "/" + filename
                self.assertEqual(standard[key], data + name.encode())
                self.assertEqual(standard[key], custom[key])
        (self.folder / "unidic/tags.bin").write_bytes(self.data["tags.bin"])
        with self.assertRaisesRegex(ValueError, "Checksum mismatch"):
            model_bundle.bundled(self.folder)

    def test_missing_duplicate_extra_and_mismatch(self):
        sums = self.checksums()
        for case in (sums.splitlines()[0], sums + sums, sums + "0  unknown.bin\n", "0" * 64 + sums[64:]):
            with self.subTest(case=case), self.assertRaises(ValueError):
                self.sums.write_text(case)
                model_bundle.resources(self.folder)

    def test_wrong_model_type(self):
        self.data["tags.bin"] = self.data["refine.bin"]
        (self.folder / "tags.bin").write_bytes(self.data["tags.bin"])
        self.sums.write_text(self.checksums())
        with self.assertRaisesRegex(ValueError, "format"):
            model_bundle.resources(self.folder)


if __name__ == "__main__":
    unittest.main()
