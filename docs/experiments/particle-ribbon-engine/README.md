# Particle, ribbon and target lookup experiments (26.1.2)

Historical results for commit `bd6c675` on base `56fae02`. The commands and defaults below describe that experiment. On current main, deferred GPU basis interpolation defaults to enabled. Use the [current capture guide](../../VFX-VERTEX-PROFILING.md) for supported commands.

## Choose a comparison

- **Core particle roll:** compare `diag(runtime): capture client tick and VFX playback frame intervals` (A) with `Reuse exact particle roll trigonometry` (B) in this branch's history. Both commits have the same CSV diagnostics. The one-column shortest-arc variant is deliberately not applied: see [its patch](https://github.com/GodOfSwx/Runrender-26.1.2/blob/bd6c675d72f9daa2b89fd88b3942befd8d5d4e05/docs/experiments/particle-ribbon-engine/one-column-arc.patch).
- **Ribbon:** compare the roll commit with `Reuse RibbonSpline knot increments and segment tangents`; use the stable ribbon window, not a transition out of the particle phase.
- **Runtime GPU basis:** on the branch tip, launch both variants separately with `gradlew.bat :runClient -PrunrenderDeferredParticleBasis=false` (A) and `gradlew.bat :runClient -PrunrenderDeferredParticleBasis=true` (B). The default is false. This experiment only defers exact basis sampling under fair-mesh pressure for eligible pose paths, never changes draw/vertex caps, and leaves Vanilla and non-triangle fallback intact.
- **Server ordered lookup:** test large groups of living targets separately. Sphere/cylinder/direct radial impact reuse safe ranked indices, falling back to the old ID search when the index disagrees. Cone and chain are unchanged.

Use the same copied forest world, fixed Front camera and pack, 1920×1080, AUTO, no shader pack, uncapped, AFK limit off. Run six synchronised Rate100 `phase_cycle`, warm up each client launch and balance A/B order (ABBA then BAAB if possible). Compare seconds 5.25–5.75 relative to actual replay onset (for Core and GPU basis), keeping pack and rate unchanged. For Ribbon use a stable Ribbon interval before the particle phase. See [tick capture](https://github.com/GodOfSwx/Runrender-26.1.2/blob/bd6c675d72f9daa2b89fd88b3942befd8d5d4e05/docs/VFX-VERTEX-PROFILING.md#optional-client-tick-attribution); also use normal capture without detailed instrumentation for per-run P99 and count over 8.33 ms. Do not report P99 of a single half-second slice's handful of tick-only frames as a stable percentile. For GPU basis compare total extract, counts and visual stability, not just the interpolation timer whose work moves.

## What headless measured (not client FPS)

- **Roll cache:** two JVMs, 40 balanced Core comparisons, typical paired reduction 5.27%; 30/40 faster. One-column arc alone had a median reduction of 0.19% (22/40), within noise; combining did not clearly improve on roll alone. Raw snapshot and mesh basis parity checked at both fixed and residual 120 Hz step lengths.
- **Ribbon:** the isolated smoothing loop improved 9.24–12.90% in two batches; full extracted TUBE geometry did not demonstrate a consistent gain above A/A noise. 739,189 spline points and 3,145,440 near/far TUBE vertices matched bitwise in the test harness.
- **Deferred GPU basis:** frozen tick 110, 101 subframe fractions, full extraction with mesh planning and no GPU backend. 6 × Rate100 headless CPU 1.296 → 0.626 ms median (paired −51.34%, 16/16); 6 × Rate60 −42.06%; one unsaturated VFX retains eager sampling. 152,089 emitted draw comparisons matched.
- **Engine:** ordered lookup harness at N=K=256: 32,896 → 256 list accesses, not an MSPT measurement. End-to-end NeoForge GameTest covers radial paths.
