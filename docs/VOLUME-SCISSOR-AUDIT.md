# Half-resolution volume composite: offline bounds audit

**Decision: keep the existing draw.** This is a Python reference, not a runtime
switch. `VolumeRaymarchPipeline.renderAll` gets the model-view from the render
event, but binds the projection through `RenderSystem.bindDefaultUniforms`.
An earlier camera projection is not proof of the matrix actually bound here.
Target dimensions alone cannot establish viewport, origin or clear behavior.
The reference defaults to `verified_state=False`: retain the current full-target
draw **including** its native scissor.

From the repository root, Python 3.10+ standard library only:

```sh
python -B tools/verify_volume_scissor.py
python -B -m unittest discover -s tools/tests -p "test_verify_volume_scissor.py" -v
```

## Which pixels can read a colored texel?

For each full axis of positive length `n`, the half texture has `max(1, n // 2)`
texels. In `volume_composite.fsh`, pixel `x` has fragment coordinate `x + 0.5`.
The two clamped indices are `floor(x/2 - 0.25)` and its successor. Their
Cartesian product gives the four color taps. The clamped fallback `fullCoord / 2`
is one of these taps on each axis. Depth weights cannot add new color sites;
four zero-alpha taps already cause discard.

A half texel `j` therefore influences full pixels from `2j - 1` through
`2j + 2` inclusive, clipped to the target. Lift a nonempty half-open interval
`[lo, hi)` to **`[max(0, 2lo - 1), min(n, 2hi + 1))`**. For example, at
`n = 7`, texel 1 reaches pixels 1 through 4, not only 2 and 3.

The verifier compares exact bitsets from direct taps for all intervals at
sizes 1–129 and every singleton at ten larger sizes (719–3840). Result:
100,577 intervals, 31,410,805 pixel/interval pairs, no mismatches. Simply
doubling both edges misses 194,898 pairs. These are synthetic axis cases,
not distinct missing pixels in a captured frame.

## Which half texels could be colored?

* Model every accepted proxy cube, not a sphere, a center ray or the summed
  18%/12% mode heuristic. Use `ProjMat × ModelViewMat × (±1, ±1, ±1, 1)` as
  in `volume_raymarch.vsh`; the uploaded model-view already includes
  `cameraModelView × localToCamRel`. The reference uses rows acting on column
  vectors, not the storage order of JOML. Affine model-views end in
  `(0,0,0,1)`. The finite perspective looks down negative view Z, with last
  row `(0,0,-1,0)`, so `w = -viewZ`.
* Reject the **whole batch** for unknown/nonfinite matrices, unsupported
  projections, or any corner with `min(w, w+z, w-z) <= 1e-5 × max(1, |w|)`
  in clip space. This includes eye/near/far crossings and camera-inside
  boxes. With positive W, every projected interior point is a convex
  combination of projected corners (weights proportional to original
  weights times W). Side clipping cannot enlarge those extrema.
* Map extrema into the actual floor-sized half viewport, round out, pad
  one half texel, and clamp. Exact rationals model the supplied entries;
  the padding is **not** proof of GPU rounding or rasterization. The tests
  also check 80 synthetic scenes against a separate ray/box intersection
  oracle at half-texel centers, including rotated, clipped and one-pixel axes.
* Bound the union once, lift it, then intersect the native full scissor.
  In the 1919×1079 test, two overlapping boxes give one rectangle
  `[547,1131) × [459,727)`. Never replay the premultiplied composite per
  box: overlap would blend twice. An empty or ambiguous result keeps the
  baseline. Do not change raymarch order, the half clear, the existing
  half-pass scissor (including odd-origin rounding), depth copy or mode.

## Before a client experiment

`verified_state=True` assumes the exact bound matrices for **all** draws,
zero-origin whole-target viewports, consistent framebuffer/scissor/texture Y,
ordinary pixel centers, matching active color/depth views and a complete
transparent half clear. Unknown overrides, alternate clip conventions,
offset viewports or stale texels invalidate the experiment. Confirm on the
actual backend, then compare images for moving edges, thin walls, overlaps,
camera crossings, odd sizes and native scissors, including a previously
occupied region. Keep vanilla/Iris fallback separate. No image or speedup
is established here: the current shader already discards after four color
reads, and the raymarch GPU timer includes more than this composite.
