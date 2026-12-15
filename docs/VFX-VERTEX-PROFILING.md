# VFX vertex CPU diagnostic (diag branch)

This captures the CPU time spent **inside** `QuadBatch.render` transforming and
writing vanilla-style vertices. It is not the time to build geometry, enqueue a
render callback, execute all vanilla GPU work, or finish the frame. Both the
single-material and mixed-material submission paths use this callback.

## Run on the client

Use the existing 1080p benchmark scene and keep FOV, view distance, shader mode,
Light Pool, and camera fixed. Warm the scene first. Turn on `/vdf perf on`.

For GPU raymarch trials, repeat the same warm-up effect and camera approach
before each trial. Half-res switches on above 18% estimated coverage and back
off below 12%. If no raymarch volumes draw, the last mode is retained. Within
the same world, waiting in an empty scene or resetting perf counters does not
reset this mode.
This CSV does not expose full-res vs half-res; do not attribute a difference to
VFX overlap alone if the warm-up path differed.

To check the 120 FPS target, use matched 0- and 6-VFX runs along the same
route in a representative world with loaded chunks. A frame-time p99 of
8.33 ms or better means at least 99% of frames met the target; count frames at
or above 25 ms separately. Record first-time chunk loading in a separate run.
If the 0-VFX baseline already misses the target, report that baseline rather
than attributing the whole deficit to VFX.

1. Run `/vdf perf vertices off`, then `/vdf perf capture start`. Play the same
   six VFX in the Front view and run `/vdf perf capture save` after the trial.
2. Repeat with `/vdf perf vertices on` for the same six VFX. Reverse the trial
   order on the next pair to estimate timing overhead independently of warm-up.
3. With vertex timing still on, repeat matched Front trials of **0 vs 6 VFX**.
   The capture limit is 65,536 frames. Save each run before starting the next.

`capture save` writes to the profile's `runrender-perf/` folder and prints the
path in chat. Save retains unsignaled GPU samples as pending; waiting a few
frames after the effects stop allows already issued queries to resolve without
waiting synchronously on the GPU. Use `/vdf perf capture` for status, or
`/vdf perf capture discard` to discard only the unsaved run. No capture files
are written automatically. Avoid changing profiler mode or resetting counters
mid-trial. Turning Perf off stops collection but keeps unsaved rows.

## Read the CSV

All timing columns use **nanoseconds**. `frame_ns` is the unsmoothed interval
between render-frame Post events; the first row has no interval. Long frames
are retained. `quadbatch_cpu_ns`, calls, and plain/textured vertices are per
frame; they are **blank when the probe is off**, not zero. This callback can
include auxiliary RunRender batches such as terrain light pools.

`interp_ns` / `geom_ns` are the existing playback CPU split.
`submit_cpu_ns` is the enqueue step and is already included in
`extract_and_submit_cpu_ns`. `visible_playbacks` counts candidates, while
`sampled_playbacks` counts actual playback sampling calls (close Workbench).
Do not sum overlapping or nested timers or subtract the CPU total from wall
time to estimate GPU time.

The asynchronous GPU pass results are joined by `frame_seq` + `epoch`. Only
`gpu_status=complete` has timings. The other statuses leave GPU timings blank:
`none` means no sample, `pending` means still outstanding at save time, and
`dropped` means the query ring or frame slots ran out. A reset, turning Perf
off, or releasing GPU queries on logout marks unresolved rows `canceled`:
their results can no longer be joined. CPU data and pass masks are retained.
`gpu_pass_mask` bits 0/1/2/3 denote mesh/distortion/raymarch/soft volume. This
does not measure all Minecraft GPU work. Compare matched frame-time
distributions; track frames at or above 25 ms separately from the steady run.

## Optional volume capture

Choose `/vdf perf capture start volume` instead of `start` to append volume
columns to that CSV. The ordinary capture keeps its original columns and does
not run volume timers. No shader, draw, quality setting, or GPU query changes.
The optional 65,536-row buffer reserves an additional 6 MiB during capture.

- `volume_extract_cpu_ns` covers playback volume extraction and already sits
  inside `geom_ns`. Its `volume_slice_cpu_ns` subset measures only CPU slicing,
  not vertex emission or the later draw.
- `volume_vanilla_quads` and `volume_soft_quads` count queued slice quads after
  limits. `volume_overflow_calls` counts playback calls using the limited slice
  fallback after raymarch admission stopped, even if no quad was emitted.
- `raymarch_prepare_cpu_ns` and `raymarch_encode_cpu_ns` cover CPU preparation
  and command encoding of submitted raymarch work. Depth copy and half-res
  composite CPU columns are subsets of encode time, not separate GPU times.
  These CPU stages already contribute to `custom_pass_cpu_ns`.
- `raymarch_full_boxes`, `raymarch_half_boxes` and `raymarch_depth_copies` count
  submitted work. Zero boxes means neither mode submitted boxes that frame,
  even if the hysteresis is retaining a mode for the next draw.
- Existing `gpu_raymarch_ns` remains an asynchronous **aggregate** for the
  optional depth copy, raymarch and optional composite. It does not isolate
  shader or composite GPU time. Use only completed samples with the raymarch
  pass bit set for GPU comparisons, but keep all frames in frame-time p99.

For Rift, keep camera, world, shader mode, Light Pool, and warm-up fixed. Compare
the 2.83–3.98 s third-volume window against the preceding window; separate
vanilla slicing from AUTO raymarch, and group AUTO results by actual half/full
mode and depth-copy presence. A warmed ordinary/volume capture pair checks
probe overhead. A mode or vertex-count change alone does not prove where GPU
time went.

For two collected captures, see [comparing volume CSVs](VFX-VOLUME-CSV-COMPARISON.md).
The [half-res scissor audit](VOLUME-SCISSOR-AUDIT.md) is an offline bounds check,
not a rendering mode or a FPS result.

The CPU slicer defers heat/color evaluation on low-alpha lattice points for
GALAXY, TORUS and SHOCK_SHELL. It still shades every corner that can reach an
emitted quad, including transparent corners, and keeps the same threshold,
quad order and budget. Dense shapes keep eager shading. This targets normal or
overflow CPU slicing, not the AUTO raymarch shaders.

## Optional geometry attribution

`/vdf perf capture start geometry` opts into **both** the volume details above and
a playback geometry breakdown. `start` (28 columns) and `start volume` (40
columns) are unchanged; `start geometry` adds 15 columns to the volume format.

- `geom_*_cpu_ns` totals name the playback CPU stage: pose application, elements,
  ribbon/trail LOD selection, ribbons, arcs, particles, trails and volume.
  These are inside `geom_ns`, not the cost of the submitted vertex callback or
  any GPU draw. `geom_element_mesh_cpu_ns` is a **subset** of elements, including
  mesh cache lookup/baking and CPU extraction/queuing, not GPU time. Particle
  meshes remain with particles. Likewise volume extraction/slicing timings
  are nested within the geometry volume stage.
- `geom_ribbon_points`, `geom_trail_points`, `geom_particle_inputs` and
  `geom_volume_inputs` describe interpolated inputs before renderer limits.
  `geom_ribbon_quads` and `geom_trail_quads` count quads emitted by the
  corresponding playback loops.
- Run identical warmed Front/6-VFX captures with ordinary `start` and with
  `start geometry` before comparing the stages. Additional timers and CSV
  columns can affect the measurement. No new clocks run for geometry
  breakdown when it is inactive; `start geometry` reserves about 7.5 MiB more
  than `start volume` at the same bounded frame limit. The offline comparer
  recognizes the extra columns; neither probe changes the draw path or shader.

## Optional six-effect headless regression

From the repository root, with JDK 25 and the original
`Doma-Runtime-Trials-26.1.2.zip` resource pack kept outside the repository:

```powershell
.\gradlew.bat :test --tests "*GeometrySixFixtureTest" "-PgeometryFixture=E:\path\Doma-Runtime-Trials-26.1.2.zip"
```

On Linux, use `./gradlew` and an absolute Linux path. The original pack SHA-256
is `19ae288bb14f3ec8ac9b3e362cedcb553deb78dbe3e4d785a1a678ecf392face`.
The pack stays external and is not downloaded or installed by the test. Without
the property the regular test suite skips this fixture.

The test replays two copies of each of Aurora, Rift, and Orrery through the
production CPU fallback, with modeled Front, Angle, and Stack cameras.
For each view it samples the same 41 ticks with ordinary capture and geometry
capture, comparing ordered raw vertex-data checksums and frame budgets.
It verifies that the ordinary CSV keeps its original columns, timer subsets
are nested, and ribbon, trail and vanilla volume output was exercised.
Successful captures are saved under `build/reports/geometry-replay/`, one
ordinary CSV and one geometry CSV per view.

This is a parity check for enabling the profiler, not an FPS benchmark or a
golden reference for rendering changes. It does not run Minecraft's render
loop, apply the client frustum, draw with OpenGL, or test GPU shaders/Iris.
The CSV intervals here are synthetic test-loop intervals; do not use their
p99 to judge the 120 FPS target.

## Optional client tick attribution

`/vdf perf capture start ticks` appends three columns to the ordinary capture.
The bounded 65,536-row buffer reserves an extra 1.5 MiB. The extra timers only
run in this mode. The ordinary, volume, and geometry capture formats do not
change.

- `client_tick_count` is the number of complete NeoForge ClientTickEvent
  Pre/Post pairs between consecutive render-frame Post events.
- `client_tick_elapsed_ns` sums wall time between the highest-priority Pre
  and lowest-priority Post observers for those ticks. This includes the usual
  priority RunRender playback callback, not all possible tick callbacks.
- `vfx_playback_tick_ns` is the existing playback HUD timer summed over those
  same ticks (local and synced playback updates, and surrounding bookkeeping
  in that callback). It is a **subset** of client tick elapsed time, not a new
  render timer. Terrain/attached VFX and server simulation are outside this
  playback timer.

A valid interval with no completed tick records `0,0,0`. The first interval,
an unmatched tick pair, or the interval spanning a profiler reset leaves the
three fields blank. Do not treat blank as zero. Multiple completed ticks in a
frame are reported as sums, not the duration of one tick.

For a client baseline use **six synchronized, full-rate** `phase_cycle` on the
forest map (fixed Front, 1080p, shader pack off, otherwise identical settings).
Warm up using the same camera/effect path before each trial. Run
`/vdf perf on`, `/vdf perf vertices off`, then
`/vdf perf capture start ticks`. Record the replay onset against the CSV frame
time, and use `/vdf perf capture save` after the effect ends. In the same client
session also run a matched 0-VFX trial and repeat in reverse order. Compare
ordinary capture versus tick capture at the same load to check probe overhead.

Use replay-relative 5.25–5.75 s for stable particles and a separate stable
Ribbon window, verified from the phase timeline; do not mix in the transitions.
Group frames by 0, 1 and 2+ completed ticks, and quote the playback median for
exactly one tick along with the sample count. For each run report whole-frame
P99, frames above 8.33 ms, and stalls at or above 25 ms. Do not discard outliers
or infer a tick P99 from a short window with only about ten ticks.
