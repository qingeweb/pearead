#!/usr/bin/env python3
"""Only smbj uses BouncyCastle, and only 15 low-level crypto classes.

bcprov-jdk15on-1.60.jar ships 3330 classes (~4.2MB) that end up as ~3.5MB
of classes.dex in the 4.4 lite APK. Compute the exact transitive dependency
closure from the other jars and emit a minimal jar for d8, so no functionality
or screen changes.
"""
import re
import sys
import zipfile
from pathlib import Path

PROJ = Path(__file__).resolve().parent.parent
EXT = PROJ / 'libs' / 'ext'
OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else PROJ / 'build' / 'bc-min.jar'
BC = EXT / 'bcprov-jdk15on-1.60.jar'
PAT = re.compile(rb'org/bouncycastle/[A-Za-z0-9_/$]+')

with zipfile.ZipFile(BC) as z:
    classes = {n[:-6] for n in z.namelist() if n.endswith('.class')}
    refs = {
        c: set(m.decode() for m in PAT.findall(z.read(c + '.class'))) & classes
        for c in classes
    }

seed = set()
for jar in sorted(EXT.glob('*.jar')):
    if jar == BC:
        continue
    with zipfile.ZipFile(jar) as z:
        for n in z.namelist():
            if n.endswith('.class'):
                for m in PAT.findall(z.read(n)):
                    s = m.decode()
                    if s in classes:
                        seed.add(s)

keep = set(seed)
stack = list(seed)
while stack:
    for dep in refs[stack.pop()]:
        if dep not in keep:
            keep.add(dep)
            stack.append(dep)

OUT.parent.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(BC) as src, zipfile.ZipFile(OUT, 'w') as dst:
    for c in sorted(keep):
        dst.writestr(c + '.class', src.read(c + '.class'))

print(f'bcprov classes: {len(classes)} -> {len(keep)} (seed {len(seed)}), {OUT.name} {OUT.stat().st_size}B')
