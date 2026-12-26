#!/usr/bin/env python3
"""The example in both READMEs must be the code that scripts/check-quickstart.sh runs."""
import pathlib
import sys
import textwrap

root = pathlib.Path(__file__).resolve().parent.parent
source = (root / "quickstart/src/main/java/quickstart/Quickstart.java").read_text()
example = textwrap.dedent(source.split("// naite:start\n")[1].rsplit("\n", 1)[0].split("// naite:end")[0]).strip()
wrong = [name for name in ("README.md", "README.ko.md") if example not in (root / name).read_text()]
sys.exit(f"the example differs from Quickstart.java in: {', '.join(wrong)}" if wrong else 0)
