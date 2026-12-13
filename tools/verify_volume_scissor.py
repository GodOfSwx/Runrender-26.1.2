"""Offline reference for the *final* half-res volume composite. No render hooks."""

from fractions import Fraction
from itertools import product
from math import ceil, floor, isfinite
from typing import NamedTuple


class Rect(NamedTuple):
    """Half-open edges in framebuffer coordinates, not x/y/width/height."""
    left: int
    bottom: int
    right: int
    top: int

    def intersect(self, other):
        x, y = max(self.left, other.left), max(self.bottom, other.bottom)
        r, t = min(self.right, other.right), min(self.top, other.top)
        return Rect(x, y, r, t) if x < r and y < t else Rect(0, 0, 0, 0)

    def union_bounds(self, other):
        return Rect(min(self.left, other.left), min(self.bottom, other.bottom),
                    max(self.right, other.right), max(self.top, other.top))


def half(n):
    return max(1, n // 2)


def taps(x, n):
    """Two clamped color taps on one axis and the low-weight fallback tap."""
    frag = x + 0.5
    base = floor(frag * 0.5 - 0.5)
    last = half(n) - 1
    return max(0, min(base, last)), min(base + 1, last), min(int(frag) // 2, last)


def lift(lo, hi, n):
    """Support in a full axis of size n for nonempty half interval [lo, hi)."""
    return max(0, 2 * lo - 1), min(n, 2 * hi + 1)


def verify_footprint():
    """Compare exact site bitsets. Count misses of naive doubling as a control."""
    intervals = sites = misses = 0
    sizes = (*range(1, 130), 719, 720, 1079, 1080, 1081, 1919, 1920, 1921, 3839, 3840)
    for n in sizes:
        masks = [0] * half(n)
        for x in range(n):
            a, b, fallback = taps(x, n)
            if fallback not in (a, b):
                raise AssertionError(("fallback", n, x))
            masks[a] |= 1 << x
            masks[b] |= 1 << x
        for lo in range(half(n)):
            touched = 0
            # Exhaust small targets. At display sizes, every singleton suffices
            # because the support of an interval is the union of its singletons.
            last = half(n) if n <= 129 else lo + 1
            for hi in range(lo + 1, last + 1):
                touched |= masks[hi - 1]
                left, right = lift(lo, hi, n)
                if touched != (1 << right) - (1 << left):
                    raise AssertionError(("support", n, lo, hi))
                naive = (1 << (2 * hi)) - (1 << (2 * lo))
                misses += (touched & ~naive).bit_count()
                intervals += 1
                sites += n
    return intervals, sites, misses


def _matrix(rows):
    """Exact rational model of the supplied finite entries, not GPU arithmetic."""
    if rows is None or len(rows) != 4 or any(len(row) != 4 for row in rows):
        return None
    if any(not isfinite(v) for row in rows for v in row):
        return None
    return tuple(tuple(Fraction(v) for v in row) for row in rows)


def _perspective(p):
    # Row notation, column vectors. Allow off-axis shifts; standard finite
    # perspective only, -w < z < w, looking down negative view Z.
    return (p is not None and p[0][0] > 0 and p[1][1] > 0
            and p[0][1] == p[0][3] == p[1][0] == p[1][3] == 0
            and p[2][0] == p[2][1] == 0 and p[2][2] < -1 and p[2][3] < 0
            and p[3] == (0, 0, -1, 0))


def _transform(matrix, point):
    return tuple(sum(a * b for a, b in zip(row, point)) for row in matrix)


def _project_box(p, mv, target):
    if mv is None or mv[3] != (0, 0, 0, 1):
        return None
    xs, ys = [], []
    for corner in product((-1, 1), repeat=3):
        view = _transform(mv, (*corner, 1))
        x, y, z, w = _transform(p, view)
        eps = max(1, abs(w)) * Fraction(1, 100000)
        if w <= eps or w + z <= eps or w - z <= eps:
            return None  # Any ambiguity invalidates the entire batch.
        xs.append((x / w + 1) * target.right / 2)
        ys.append((y / w + 1) * target.top / 2)
    # One extra half texel is a guard, NOT a bound on native raster error.
    box = Rect(floor(min(xs)) - 1, floor(min(ys)) - 1,
               ceil(max(xs)) + 1, ceil(max(ys)) + 1)
    return box.intersect(target)


def composite_bounds(size, projection, model_views, *, native=None,
                     full_viewport=None, half_viewport=None, verified_state=False):
    """Return one composite rectangle; retain native bounds if uncertain.

    verified_state is an explicit assumption for synthetic tests. See the audit
    for the conditions on the actual bound uniforms, targets, clear and origin.
    """
    w, h = size
    full = Rect(0, 0, w, h)
    target = Rect(0, 0, half(w), half(h))
    baseline = full if native is None else full.intersect(native)
    if not verified_state or full_viewport != full or half_viewport != target:
        return baseline
    p = _matrix(projection)
    if not _perspective(p):
        return baseline
    union = None
    for model_view in model_views:
        box = _project_box(p, _matrix(model_view), target)
        if box is None:
            return baseline
        if box.right:
            union = box if union is None else union.union_bounds(box)
    if union is None:
        return baseline  # Never infer permission to drop a draw.
    x0, x1 = lift(union.left, union.right, w)
    y0, y1 = lift(union.bottom, union.top, h)
    candidate = baseline.intersect(Rect(x0, y0, x1, y1))
    return candidate if candidate.right else baseline


if __name__ == "__main__":
    cases, sites, missed = verify_footprint()
    print(f"{cases:,} axis intervals; {sites:,} pixel/interval pairs; "
          f"0 support mismatches; naive doubling misses {missed:,} pairs")
