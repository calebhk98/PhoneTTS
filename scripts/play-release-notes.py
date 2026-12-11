#!/usr/bin/env python3
"""Render the shared user-facing release entry as Play Console en-US text."""
import sys
from pathlib import Path

LIMIT = 500

source = Path(sys.argv[1]).read_text(encoding="utf-8")
entries = [line for line in source.splitlines() if line.startswith("- ")]
if not entries:
    entries = [source.strip()]
notes = ""
for entry in entries:
    candidate = "\n".join(filter(None, (notes, entry)))
    if len(candidate) > LIMIT:
        if not notes:
            notes = entry[: LIMIT - 1].rstrip() + "…"
        break
    notes = candidate
print(f"<en-US>\n{notes}\n</en-US>")
