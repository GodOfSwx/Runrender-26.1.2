"""Optional: python3 docs/schemas/check-particle-emit.py (requires jsonschema >= 4)."""

import json
from pathlib import Path

from jsonschema import Draft202012Validator

root = Path(__file__).resolve().parents[2]
schema = root / "docs/schemas/runrender-vdf.schema.json"
fixture = root / "src/core/test/resources/schema/particle-emit.json"
validator = Draft202012Validator(json.loads(schema.read_text(encoding="utf-8")))
Draft202012Validator.check_schema(validator.schema)
cases = json.loads(fixture.read_text(encoding="utf-8"))

count = 0
for group in ("valid", "invalid"):
    for index, emit in enumerate(cases[group]):
        element = {"id": "a", "emit": emit}
        vdf = {"vdf_version": 2, "id": "test:mesh", "phases": {"p": {"elements": [element]}}}
        if validator.is_valid(vdf) != (group == "valid"):
            raise SystemExit(f"Unexpected verdict for {group}[{index}]: {emit}")
        count += 1

# Only the loader can compare two independently authored dimensions.
print(f"{count} schema cases passed; {len(cases['loaderOnlyInvalid'])} ratio cases in ParticleMeshContractTest.")
