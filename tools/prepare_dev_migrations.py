#!/usr/bin/env python3
"""Build a Flyway location that preserves an existing V7–V9 history."""

import argparse
import re
import shutil
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
migration_dir = "src/main/resources/db/migration"
historical_versions = {7, 8, 9}

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("destination", type=Path, help="new empty Flyway directory")
parser.add_argument("--ref", default="origin/dev", help="Git ref with the original V7–V9 migrations")
args = parser.parse_args()
commit = subprocess.check_output(
    ["git", "rev-parse", "--verify", "--end-of-options", args.ref + "^{commit}"], cwd=root, text=True
).strip()
ref_paths = subprocess.check_output(
    ["git", "ls-tree", "-rz", "--name-only", commit, "--", migration_dir], cwd=root, text=True
).split("\0")
originals = {}
for ref_path in ref_paths:
    match = re.fullmatch(r"V(7|8|9)__.+\.sql", Path(ref_path).name)
    if match:
        version = int(match[1])
        if version in originals:
            parser.error(f"{commit} contains multiple V{version} migrations")
        originals[version] = ref_path
missing = historical_versions - originals.keys()
if missing:
    parser.error(f"{commit} is missing migrations {', '.join(f'V{version}' for version in sorted(missing))}")

args.destination.mkdir(parents=True, exist_ok=False)
for path in sorted((root / migration_dir).glob("V*.sql")):
    version = re.match(r"V(\d+)__", path.name)
    if version and int(version.group(1)) not in historical_versions:
        shutil.copyfile(path, args.destination / path.name)
for ref_path in originals.values():
    content = subprocess.check_output(["git", "show", f"{commit}:{ref_path}"], cwd=root)
    (args.destination / Path(ref_path).name).write_bytes(content)
print(args.destination.resolve())
