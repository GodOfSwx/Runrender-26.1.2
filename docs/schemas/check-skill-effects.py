"""Check skill authoring contracts (requires jsonschema >= 4)."""

import json
from pathlib import Path

from jsonschema import Draft202012Validator

schema = Path(__file__).with_name("runrender-skill.schema.json")
validator = Draft202012Validator(json.loads(schema.read_text(encoding="utf-8")))
Draft202012Validator.check_schema(validator.schema)


def check(field, value, expected):
    skill = {
        "id": "test:effects",
        "vfx": {"asset": "test:effects"},
        "stage": {"motion": {"mode": "STATIONARY"}, "effects": {field: value}},
    }
    if validator.is_valid(skill) != expected:
        raise SystemExit(f"Unexpected verdict for stage.effects.{field} = {value!r}")


# SkillStageReader uses optExpr for these fields. Expression syntax is checked by Java.
expression = "2 + 3 * charge_ratio"
for field in ("direct_hit_bonus", "end_pop_damage", "recast_damage"):
    for value in (0, 1.5, expression):
        check(field, value, True)
    for value in (-1, "", True, None, [], {}):
        check(field, value, False)

# Adjacent optDouble fields must still reject expressions.
for field in ("end_pop_knockback", "recast_force_strength", "break_damage"):
    check(field, 1.5, True)
    check(field, expression, False)

cooldown_skill = {
    "id": "test:cooldown",
    "vfx": {"asset": "test:cooldown"},
    "stage": {"motion": {"mode": "STATIONARY"}},
    "damage_immunity": {"on_incoming_hit": {"health_below": 0.5, "cooldown_ticks": 6001}},
}
for value, expected in ((0, True), (6000, True), (6001, False), (-1, False), (1.5, False), (expression, True)):
    if validator.is_valid(cooldown_skill | {"cooldown_ticks": value}) != expected:
        raise SystemExit(f"Unexpected verdict for top-level cooldown_ticks = {value!r}")

stage_skill = {"id": "test:stages", "vfx": {"asset": "test:stages"}}
stationary = {"motion": {"mode": "STATIONARY"}}
for stages, expected in (
    ({"stage": stationary}, True),
    ({"stages": [stationary | {"id": "main"}]}, True),
    ({"stages": [stationary]}, False),
    ({"stages": [stationary | {"id": "  "}]}, False),
):
    if validator.is_valid(stage_skill | stages) != expected:
        raise SystemExit(f"Unexpected verdict for skill stages = {stages!r}")

print("Skill effect, cooldown and stage schema checks passed.")
