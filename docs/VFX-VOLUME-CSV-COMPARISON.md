# Compare two VFX captures

From the repository root on Windows (Python 3.9+; standard library only):

```powershell
py tools/compare_vfx_captures.py "E:\Bench\A.csv" "E:\Bench\B.csv"
```

Use the raw files from [Perf capture](VFX-VERTEX-PROFILING.md#optional-volume-capture).
Run `/vdf perf on`, then `/vdf perf capture start volume`, play the scene, let
outstanding queries resolve for a few frames, and `/vdf perf capture save`.
Repeat for B. Ordinary `capture start` files work too, including a matched
ordinary/volume pair to check probe overhead. Without offsets, **only the whole
capture** is compared. No effect, phase, or onset is inferred.

## Optional Rift timing

If you recorded the delay from the **first exported render Post** to the effect
starting in each run, supply both offsets in whole milliseconds. Example only:
A starts 100 ms after its first Post and B starts 400 ms after its first Post.

```powershell
py tools/compare_vfx_captures.py "E:\Bench\A.csv" "E:\Bench\B.csv" --a-onset-ms 100 --b-onset-ms 400 > comparison.txt
```

Use the same cue on a matched 0-VFX control. Do not assume the first GPU pass,
first visible playback, or key press is the effect start. If uncertain, omit
both offsets. The three additional windows are **approximate wall time** for
the normally paced stock Lenticular Rift, not simulation or per-effect data:

- `effect`: [0, 6300) ms after onset.
- `preceding`: [1680, 2830) ms, the equal-length control immediately before
  `third_volume`: [2830, 3980) ms.

Each interval belongs to the window containing its **ending** Post, without
splitting it. Long stalls, pauses, low TPS, or a signal branch can move the
visual event relative to these windows. Fall back to whole captures if timing
drifts. Every other visible effect and the rest of the game still contribute.
A window not spanned by both timelines shows available data but no timing delta.

## Reading the report

- Compare frame p95 and p99 in **ms** (nearest rank), `>=25ms` counts out of
  measured intervals, and sample counts. Delta is B minus A. Negative time
  means a lower measured percentile, not proof of an improvement. With under
  100 intervals p99 is the maximum. The first row normally has no frame
  interval; its other measurements still count. Missing is `-`, not zero.
- All recorded intervals remain in the whole-capture comparison, even with
  missing GPU data. Post intervals span skipped sequence IDs and Perf resets;
  warnings flag them. A blank **later** interval makes relative time unknown
  starting on that row. Do not concatenate, edit or filter raw files.
- CPU timers overlap: slice is inside volume extraction inside geometry;
  depth-copy and composite CPU times are inside raymarch encode. Never add
  these times or subtract them from frame time to estimate GPU work.
- Draw groups use submitted full/half box counts (both = mixed, neither = none)
  and depth-copy presence, not the retained resolution mode. Ordinary files
  give `unknown`. `ray bit` counts rows with mask bit 2 set; GPU n counts only
  completed samples with that bit **and** a value. Other passes likewise need
  their own bit. Raymarch GPU time includes any copy and composite, not all
  GPU work. Compare like groups and check missing-query rates.
- Keep renderer, FOV, camera path, settings, shader pack, Light Pool and warm-up
  matched except for the variable being tested. Record actual resolution, GPU,
  build and shader state separately. Compare A/A noise and reverse A/B order
  before drawing conclusions. Use a representative world with loaded chunks
  and a 0-VFX baseline: if its p99 already exceeds 8.33 ms, a 120 FPS target
  cannot be assessed from VFX timings alone.

Add `--json` for per-run measurements (timer keys match the source CSV;
percentile values are milliseconds, missing values are null). Run the CLI
regressions with `py -B -m unittest discover -s tools/tests -v`. The two
fixtures use synthetic timings exported by `VfxFrameCapture`, not client results.
