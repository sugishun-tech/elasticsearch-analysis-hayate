#!/usr/bin/env python3
"""Use the server JARs and bundled JDK to run integration tests without a running node."""
import argparse
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("home", type=Path, help="Elasticsearch tar distribution (lib and jdk)")
    parser.add_argument("archive", type=Path, help="built plugin ZIP")
    parser.add_argument("--kuromoji", type=Path, help="official plugin ZIP for comparison with --coexist builds")
    args = parser.parse_args()
    home = args.home.resolve()
    jdk = home / "jdk/bin"
    lib = home / "lib"
    source = Path(__file__).resolve().parents[1] / "src/integration/RegistryTest.java"
    with TemporaryDirectory(prefix="hayate-registry-") as tmp:
        root = Path(tmp)
        (root / "config").mkdir()
        classes = root / "classes"
        classes.mkdir()
        with ZipFile(args.archive) as plugin:
            plugin.extractall(root / "plugins/analysis-hayate")
        if args.kuromoji:
            with ZipFile(args.kuromoji) as plugin:
                plugin.extractall(root / "plugins/analysis-kuromoji")
        subprocess.run([jdk / "javac", "-proc:none", "-encoding", "UTF-8", "-cp", str(lib / "*"),
                        "-d", classes, source], check=True)
        subprocess.run([jdk / "java", "-Xmx512m", f"-Des.path.conf={root / 'config'}", "-XX:ActiveProcessorCount=2", "--module-path", lib,
                        "--add-modules", "ALL-MODULE-PATH", "-cp", classes, "RegistryTest", root],
                       check=True, cwd=root)


if __name__ == "__main__":
    main()
