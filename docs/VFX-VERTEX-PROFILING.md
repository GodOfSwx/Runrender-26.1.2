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
