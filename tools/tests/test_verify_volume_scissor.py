"""Independent shader-site and view-ray checks, never a GPU image test."""

from itertools import product
from math import cos, inf, nan, sin
from pathlib import Path
from random import Random
import re
import unittest

from tools import verify_volume_scissor as ref


SIZE = (1919, 1079)
# Finite OpenGL perspective with near=1 and far=101, off-axis in X and Y.
P = ((1.2, 0, 0.125, 0), (0, 1.7, -0.1, 0), (0, 0, -1.02, -2.02), (0, 0, -1, 0))


def model(x=0, y=0, z=-8, angle=0, radii=(1, 1, 1)):
    c, s = cos(angle), sin(angle)
    a, b, d = radii
    return ((c*a, 0, s*d, x), (0, b, 0, y), (-s*a, 0, c*d, z), (0, 0, 0, 1))


def bounds(*boxes, size=SIZE, projection=P, **overrides):
    state = dict(full_viewport=ref.Rect(0, 0, *size), verified_state=True,
                 half_viewport=ref.Rect(0, 0, *map(ref.half, size)))
    state.update(overrides)
    return ref.composite_bounds(size, projection, boxes, **state)


def hits(x, y, size, center, angle, radii):
    """Independent oracle: intersect a half-texel center ray with a yawed box."""
    dx = ((2*x + 1) / ref.half(size[0]) - 1 + P[0][2]) / P[0][0]
    dy = ((2*y + 1) / ref.half(size[1]) - 1 + P[1][2]) / P[1][1]
    c, s = cos(angle), sin(angle)
    tx, ty, tz = center
    origin = (s*tz - c*tx, -ty, -s*tx - c*tz)
    direction = (c*dx + s, dy, s*dx - c)
    entry, exit_ = 0, inf
    for o, d, r in zip(origin, direction, radii):
        if d == 0:
            if abs(o) > r:
                return False
            continue
        t0, t1 = (-r - o) / d, (r - o) / d
        entry = max(entry, min(t0, t1))
        exit_ = min(exit_, max(t0, t1))
    return entry <= exit_


class VolumeScissorTest(unittest.TestCase):
    def test_shader_contract(self):
        # A changed kernel or vertex transform requires a new audit.
        shaders = Path(__file__).resolve().parents[2] / 'src/runtime/resources/assets/runrender/shaders/core'
        vertex = re.sub(r'\s+', '', (shaders / 'volume_raymarch.vsh').read_text(encoding='utf-8'))
        self.assertIn('vec4viewPos=ModelViewMat*vec4(Position,1.0);', vertex)
        self.assertIn('vec4clipPos=ProjMat*viewPos;gl_Position=clipPos;', vertex)
        composite = re.sub(r'\s+', '', (shaders / 'volume_composite.fsh').read_text(encoding='utf-8'))
        self.assertIn('ivec2fullCoord=clamp(ivec2(gl_FragCoord.xy),ivec2(0),fullMax);', composite)
        self.assertIn('if((s00.a+s10.a+s01.a+s11.a)<0.002)discard;', composite)
        self.assertIn('vec2halfPos=gl_FragCoord.xy*0.5-0.5;', composite)
        self.assertIn('ivec2base=ivec2(floor(halfPos));', composite)
        self.assertEqual(5, composite.count('texelFetch(InSampler,'))
        for coord in ('base', 'base+ivec2(1,0)', 'base+ivec2(0,1)', 'base+ivec2(1,1)', 'fullCoord/2'):
            self.assertIn(f'clamp({coord},ivec2(0),halfMax)', composite)

    def test_axis_support_and_negative_control(self):
        intervals, sites, missed = ref.verify_footprint()
        self.assertGreater(intervals, 100000)
        self.assertGreater(sites, 30000000)
        self.assertGreater(missed, 0)
        self.assertEqual((1, 5), ref.lift(1, 2, 7))  # Not just [2, 4).
        self.assertEqual((0, 1), ref.lift(0, 1, 1))
        self.assertEqual((3, 7), ref.lift(2, 3, 7))

    def test_unknown_state_or_projection_preserves_native(self):
        native = ref.Rect(7, 11, 1910, 1001)
        for change in (dict(verified_state=False), dict(full_viewport=None),
                       dict(half_viewport=ref.Rect(1, 0, 960, 539)),
                       dict(half_viewport=ref.Rect(0, 0, 960, 540)),
                       dict(projection=None), dict(projection=model()),
                       dict(projection=((inf, 0, 0, 0), *P[1:])),
                       dict(projection=(*P[:2], (0, 0, 1.02, 2.02), P[3]))):
            with self.subTest(change=change):
                self.assertEqual(native, bounds(model(), native=native, **change))

    def test_one_ambiguous_draw_rejects_entire_batch(self):
        native = ref.Rect(5, 7, 1900, 1065)
        for bad in (model(z=0), model(z=2), model(z=-1.5), model(z=-2),
                    model(z=-2.0000001), model(z=-100), model(x=nan), model(y=inf),
                    (*model()[:3], (0, 0, 0.5, 1)), None):
            with self.subTest(bad=bad):
                self.assertEqual(native, bounds(model(), bad, native=native))

    def test_single_union_no_empty_draw_or_overlap_replay(self):
        left, right, outside = model(x=-0.75), model(x=0.75), model(x=100)
        a, b = bounds(left), bounds(right)
        self.assertEqual(ref.Rect(547, 459, 1131, 727), a.union_bounds(b))
        self.assertGreater(a.intersect(b).right, 0)
        self.assertEqual(a.union_bounds(b), bounds(right, outside, left, left))
        self.assertEqual(ref.Rect(0, 0, *SIZE), bounds(outside))
        self.assertEqual(ref.Rect(0, 0, *SIZE), bounds())
        native = ref.Rect(703, 541, 1800, 1000)
        self.assertEqual(a.intersect(native), bounds(left, native=native))
        self.assertEqual(ref.Rect(0, 0, 0, 0), bounds(left, native=ref.Rect(8, 4, 8, 99)))
        self.assertEqual(a, bounds(left, native=ref.Rect(-7, -3, 2100, 1800)))

    def test_view_rays_and_every_full_pixel_including_clipped_edges(self):
        rng = Random(7713)
        useful, edge = 0, 0
        for trial in range(80):
            size = ((1, 1), (1, 37), (46, 1), (39, 21), (48, 32))[trial % 5]
            w, h = size
            native = ref.Rect(0, 0, w, h) if trial % 2 else ref.Rect(w//5, h//7, w, h)
            center = (rng.uniform(-5, 5), rng.uniform(-3, 3), rng.uniform(-10, -5))
            angle = rng.uniform(-3, 3)
            radii = tuple(rng.uniform(0.2, 2.5) for _ in range(3))
            rect = bounds(model(*center, angle, radii), size=size, native=native)
            self.assertEqual(rect, rect.intersect(native))
            colored = {(x, y) for x in range(ref.half(w)) for y in range(ref.half(h))
                       if hits(x, y, size, center, angle, radii)}
            if colored and rect != native:
                useful += 1
            for x in range(native.left, w):
                for y in range(native.bottom, h):
                    if colored.isdisjoint(product(ref.taps(x, w)[:2], ref.taps(y, h)[:2])):
                        continue
                    edge += int(w > 1 and h > 1 and (x == w - 1 or y == h - 1))
                    self.assertTrue(rect.left <= x < rect.right and rect.bottom <= y < rect.top,
                                    (trial, x, y, rect))
        self.assertGreater(useful, 20)
        self.assertGreater(edge, 0)
