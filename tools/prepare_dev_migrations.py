#!/usr/bin/env python3
"""Build a Flyway location that preserves the existing dev V7–V9 checksums."""

import argparse
import re
import shutil
import subprocess
from pathlib import Path

root = Path(__file__).resolve().parents[1]
migration_dir = "src/main/resources/db/migration"
dev_migrations = (
    "V7__enrich_tourism_places_20261201.sql",
    "V8__store_flow_ideas.sql",
    "V9__create_jdbc_sessions.sql",
)

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("destination", type=Path, help="new empty Flyway directory")
parser.add_argument("--ref", default="origin/dev", help="Git ref with the already applied dev migrations")
args = parser.parse_args()
commit = subprocess.check_output(
    ["git", "rev-parse", "--verify", "--end-of-options", args.ref + "^{commit}"], cwd=root, text=True
).strip()
args.destination.mkdir(parents=True, exist_ok=False)
for path in sorted((root / migration_dir).glob("V*.sql")):
    version = re.match(r"V(\d+)__", path.name)
    if version and int(version.group(1)) not in {7, 8, 9}:
        shutil.copyfile(path, args.destination / path.name)
for name in dev_migrations:
    content = subprocess.check_output(["git", "show", f"{commit}:{migration_dir}/{name}"], cwd=root)
    (args.destination / name).write_bytes(content)
print(args.destination.resolve())
