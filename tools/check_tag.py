"""Only bare numeric release tags matching VERSION can publish a release."""
from pathlib import Path
import re
import sys

version = (Path(__file__).resolve().parents[1] / "VERSION").read_text().strip()
if (len(sys.argv) != 2 or version != sys.argv[1] or
        not re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", version)):
    sys.exit(f"Expected tag {version} in the form 0.0.1, without a v prefix")
print(f"Release tag {version} matches VERSION")
