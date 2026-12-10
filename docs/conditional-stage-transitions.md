# Conditional stage transitions (skill schema v2)

For `on_entity_hit`, `on_block_hit`, and `on_expire`, a stage can choose its next stage on the server instead of always jumping to one destination. No extra stage or packet is needed. Put the more specific case first.

```json
"transitions": {
  "on_entity_hit": [
    {
      "when": {"has_status": "runrender:marked", "role": "TARGET"},
      "to": "consume_mark", "signal": "detonate", "exclude_trigger_target": true
    },
    {
      "when": {"left": "target.hp", "op": "<", "right": 6},
      "to": "weak_target"
    },
    {"to": "normal_impact"}
  ],
  "on_block_hit": {"when": {"sneaking": true}, "to": "plant_field"},
  "on_expire": "fade"
}
```

- First matching branch wins, with its own signal and exclusion flag. An entry without `when` is optional and must come last. If no branch matches, the event follows its normal no-transition behavior. A single object or plain stage-ID string still works. Hover/recast/kill retain their original single-destination syntax.
- Conditions use the same `ConditionSpec` grammar as passives, including `all_of`, `any_of`, `not`, expression comparisons, status stacks/tags, and environment flags. All three events can read the caster and current stage context (such as `charge_ratio` and `combo_step`). Only an entity hit supplies a target. Missing hit entities skip target-dependent branches. `overkill_amount` is unavailable here.
- Entity hits use the directly struck living entity, not a locked or splash target. Conditions see its **pre-impact** health/status; `target.distance` is caster-to-entity distance. Impact effects still run once and `on_kill`, if armed and triggered, takes priority. Block hits/expiry do not substitute a previous target. These branches select destinations on terminal events; piercing contacts and successful bounces are not new stage transitions. An interaction with an implicit destination has no hit event and only uses the unconditional entity-hit fallback.
- Limits: 1–32 entries per array, 16 condition levels and 256 condition nodes per event. Every possible destination and VDF signal is checked even when the branch is rarely taken. Potential zero-tick expiry cycles are rejected, independently of the predicates. Try `/skill validate all` after reload or use the headless pack linter.
