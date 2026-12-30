"""Compile a scratch runner from the checked-out analyzers, without modifying their sources."""
from pathlib import Path
import subprocess
import sys
from zipfile import ZipFile

HERE = Path(__file__).resolve().parent
BASE = HERE.parent.parent
REPO = BASE.parents[1]
JAR = "lucene-analysis-kuromoji-10.5.2.jar"
PACKAGE = "tech.sugishun.hayate"


def cp(root, es):
    return f"{root}/classes:{root}/{JAR}:{es}/lib/*"


def build(root, es, official):
    with ZipFile(official) as z:
        (root / JAR).write_bytes(z.read(JAR))
    src = REPO / "src/main/java" / PACKAGE.replace(".", "/")
    engine = (src / "Engine.java").read_text()
    # Only replace the singleton/resource-loading boilerplate. All inference methods are unchanged.
    start = engine.index("    static final Engine INSTANCE")
    end = engine.index("    static boolean white")
    fields = engine[engine.index("    private final Boundary"):engine.index("    private Engine()")]
    engine = engine[:start] + fields + """
    static Engine INSTANCE;
    Engine(byte[] a, byte[] b) {
        boundary = new Boundary(a);
        tags = new Tags(b);
    }

""" + engine[end:]
    (root / "Engine.java").write_text(engine)
    timing = (BASE / "AnalysisBench.java").read_text()
    inspect = (BASE / "Evaluate.java").read_text()
    helper = f"""package {PACKAGE};
import java.io.*;
import java.util.*;
import org.apache.lucene.analysis.*;
import org.apache.lucene.analysis.tokenattributes.*;
final class Probe {{
    static volatile long sink;
    record Corpus(String[] lines, int bytes) {{}}
"""
    helper += timing[timing.index("    record Counts"):timing.index("    record Task")]
    helper += inspect[inspect.index("    static String quote"):inspect.index("    static void predict")]
    (root / "Probe.java").write_text(helper + "}\n")
    files = [p for p in src.glob("*.java") if p.name != "Engine.java"]
    subprocess.run([es / "jdk/bin/javac", "-J-XX:TieredStopAtLevel=1", "-encoding", "UTF-8",
                    "-proc:none", "-cp", cp(root, es), "-d", root / "classes", *files,
                    root / "Engine.java", root / "Probe.java", HERE / "Rank.java", HERE / "Sweep.java"], check=True)


if __name__ == "__main__":
    build(*map(Path, sys.argv[1:]))
