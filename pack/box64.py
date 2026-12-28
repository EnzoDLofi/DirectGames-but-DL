#!/usr/bin/env python3
"""Puts a new build of Box64 into finished parts.

box64.py PARTS BOX64 WORK
  PARTS  folder with base.json and its files; changed in place
  BOX64  output of the box64 build
"""
import hashlib, json, shutil, subprocess, sys
from pathlib import Path

parts, new, work = map(Path, sys.argv[1:4])
base = json.loads((parts / "base.json").read_text())
entry = next(e for e in base if e.get("dir") == "box64")
out, folder = parts / entry["file"], work / "box64"
folder.mkdir(parents=True)
zstd = subprocess.Popen(["zstd", "-dc", "--long=27", out], stdout=subprocess.PIPE)
subprocess.run(["tar", "xf", "-", "-C", folder], stdin=zstd.stdout, check=True)
assert zstd.wait() == 0
for name in ("box64", "box64-LICENSE.txt", "libgcc_s.so.1", "libstdc++.so.6", "libdgglibc.so"):
    shutil.copy(new / name, folder / name)
(folder / "box64").chmod(0o755)
print(*sorted(p.name for p in folder.iterdir()))
tar = subprocess.Popen(["tar", "--sort=name", "--owner=0", "--group=0", "--numeric-owner", "--mtime=2026-01-01", "-cf", "-", "-C", folder, "."], stdout=subprocess.PIPE)
subprocess.run(["zstd", "--ultra", "-22", "--long=27", "-T4", "-q", "-f", "-o", out], stdin=tar.stdout, check=True)
assert tar.wait() == 0
d = out.read_bytes()
print("changed", entry["file"], entry["bytes"], "->", len(d))
entry.update(bytes=len(d), sha256=hashlib.sha256(d).hexdigest())
(parts / "base.json").write_text(json.dumps(base, indent=1))
print("base.json", hashlib.sha256((parts / "base.json").read_bytes()).hexdigest())
