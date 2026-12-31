"""Inline local GLSL #include "..." directives.

Flutter's impellerc cannot resolve quoted includes when the project path
contains non-ASCII characters (e.g. C:\\Users\\张庆\\...).  Angle-bracket
includes such as <flutter/runtime_effect.glsl> are left untouched.
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

INCLUDE_RE = re.compile(r'^\s*#include\s+"([^"]+)"\s*$', re.MULTILINE)


def inline(path: Path, stack: tuple[Path, ...] = ()) -> str:
    if path in stack:
        raise RuntimeError(f"circular shader include: {' -> '.join(p.name for p in stack + (path,))}")
    text = path.read_text(encoding="utf-8")

    def replace(match: re.Match[str]) -> str:
        child = path.parent / match.group(1)
        if not child.exists():
            raise FileNotFoundError(child)
        return inline(child, stack + (path,))

    return INCLUDE_RE.sub(replace, text)


def main() -> None:
    directory = Path(sys.argv[1])
    for path in sorted(directory.glob("*.frag")):
        original = path.read_text(encoding="utf-8")
        if not INCLUDE_RE.search(original):
            continue
        result = inline(path)
        path.write_text(result, encoding="utf-8")
        print(f"inlined {path.name}")


if __name__ == "__main__":
    main()

