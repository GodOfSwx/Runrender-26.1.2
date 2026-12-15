# GPU particle mesh budget A/B

Allocator-only change, ported from the `e8cbe7a` experiment to the audit client batch;
no particle-basis, capture or rate changes. Toggle the allocator between runs while keeping the pack and
other settings fixed:

```powershell
.\gradlew.bat runClient -PrunrenderFairParticleMesh=false
.\gradlew.bat runClient -PrunrenderFairParticleMesh=true
```

The fair allocator is ON by default on this branch. The equivalent client JVM
property is `-Drunrender.fairParticleMesh=false` to select the old behavior.
The GPU path now also uses the planner for one visible playback. Previously,
an unrelated plane entering the frustum switched a saturated particle group
from arrival order to lifetime ranking. This could replace the selected
particles despite an unchanged draw allowance. Non-GPU fallback stays direct.

The collector defers eligible GPU particle draws until ordinary meshes and
other extracted geometry have spent their shared budgets. It allocates from the
actual remaining draw slots and whole quads (four vertices each), without
raising the 512-draw or shared vertex caps. The first round maximizes the
number of covered playbacks using the cheapest viable candidates as
reservations, then uses stable particle IDs to choose the best-ranked meshes
that fit without breaking those reservations. Later rounds fill remaining
capacity one draw per group per round. Selected draws are submitted in their
original order. Changes in group visibility or budget can change the selected
set; identical candidate sets and priority order have no frame-based rotation.

The guarantee is conditional on reaching the planner: it does not remove
existing extraction/particle admission limits, and there is no guarantee to
cover every group when the available budgets cannot afford it. Candidates are
tested against the view frustum, not terrain or other transparent VFX.

## Regression checks

- `ParticleMeshExtractionTest` goes through the playback manager with the GPU
  capability supplied explicitly. At a fixed simulation time, a 600-particle
  burst keeps the same 512 distinct draw positions in the same order when a
  plain quad enters and leaves the frustum (1 → 2 → 1). The legacy route is a
  negative control, not a fallback to use when the number of groups changes.
- A later ordinary mesh retains its draw under both draw pressure (511 + 1)
  and vertex pressure (16 + 1 with only 68 vertices remaining). A switch to
  vanilla has no GPU draws. Six saturated groups across both playback maps
  share all 512 slots, 85 or 86 each.
- On the client, compare legacy and fair at matched rates (60% and 100%
  separately), with the same world, warmed camera route and resolution. Pan
  past a non-mesh effect with one saturated group in view, then try an ordinary
  mesh and six crowded bursts. Confirm that opaque world geometry and shader
  fallback still behave normally. Use total extraction and frame times: the
  particle substage ends before deferred selection and emission. This is a
  visibility fix, not a simulation speedup.
