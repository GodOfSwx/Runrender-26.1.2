#!/usr/bin/env python3
"""Compare two RunRender frame CSVs. See docs/VFX-VOLUME-CSV-COMPARISON.md."""

import argparse
import csv
import json
from collections import Counter, defaultdict
from pathlib import Path

MS = 1_000_000
CAPACITY = 65_536
GPU = {"gpu_mesh_ns": 1, "gpu_distortion_ns": 2, "gpu_raymarch_ns": 4, "gpu_soft_ns": 8}
TIMERS = (
    "frame_ns", "quadbatch_cpu_ns", "interp_ns", "geom_ns", "submit_cpu_ns",
    "extract_and_submit_cpu_ns", "terrain_extract_cpu_ns", "custom_pass_cpu_ns",
    "volume_extract_cpu_ns", "volume_slice_cpu_ns", "raymarch_prepare_cpu_ns",
    "raymarch_encode_cpu_ns", "raymarch_depth_copy_cpu_ns", "raymarch_composite_cpu_ns",
    "geom_pose_cpu_ns", "geom_elements_cpu_ns", "geom_element_mesh_cpu_ns", "geom_lod_cpu_ns",
    "geom_ribbon_cpu_ns", "geom_arc_cpu_ns", "geom_particle_cpu_ns", "geom_trail_cpu_ns",
    "geom_volume_cpu_ns", *GPU,
)
COUNTERS = (
    "visible_playbacks", "sampled_playbacks", "budget_limited", "dropped_quads",
    "volume_vanilla_quads", "volume_soft_quads", "volume_overflow_calls",
    "raymarch_full_boxes", "raymarch_half_boxes", "raymarch_depth_copies",
    "geom_ribbon_points", "geom_trail_points", "geom_particle_inputs", "geom_volume_inputs",
    "geom_ribbon_quads", "geom_trail_quads",
)
REQUIRED = {"frame_seq", "epoch", "frame_ns", "gpu_status", "gpu_pass_mask"}
RIFT_MS = {"effect": (0, 6300), "preceding": (1680, 2830), "third_volume": (2830, 3980)}


def parse_row(columns, fields):
    if len(fields) != len(columns):
        raise ValueError(f"expected {len(columns)} fields, got {len(fields)}")
    row = {}
    for name, field in zip(columns, fields):
        if name == "gpu_status":
            if field not in ("none", "pending", "complete", "dropped", "canceled"):
                raise ValueError("invalid gpu_status")
            row[name] = field
        elif field:
            if not field.isascii() or not field.isdecimal() or len(field) > 19:
                raise ValueError(f"invalid {name}: expected nonnegative integer")
            row[name] = int(field)
            if row[name] >= 2**63:
                raise ValueError(f"invalid {name}: exceeds signed long")
        elif name in REQUIRED and name != "frame_ns":
            raise ValueError(f"missing {name}")

    for name in ("vertex_timing_on", "budget_limited", "trail_lod_on"):
        if name in row and row[name] not in (0, 1):
            raise ValueError(f"invalid {name}: expected 0 or 1")
    # Raw timings are already joined to the right row by sequence and epoch.
    # Never treat another pass completing (or an unresolved query) as a sample.
    for name, bit in GPU.items():
        if row["gpu_status"] != "complete" or not row["gpu_pass_mask"] & bit:
            row.pop(name, None)
    if row.get("vertex_timing_on") == 0:
        row.pop("quadbatch_cpu_ns", None)
    return row


def read_capture(path):
    rows = []
    gaps = resets = 0
    post_ns = 0  # First exported Post is the origin, not necessarily VFX onset.
    with path.open(encoding="utf-8-sig", newline="") as source:
        reader = csv.reader(source, strict=True)
        try:
            columns = next(reader, [])
            if len(columns) > 64:
                raise ValueError("too many columns; expected an ordinary or volume CSV")
            if not REQUIRED.issubset(columns) or "" in columns or len(set(columns)) != len(columns):
                raise ValueError("invalid capture header; require unique columns including "
                                 + ", ".join(sorted(REQUIRED)))
            for fields in reader:
                if len(rows) == CAPACITY:
                    raise ValueError(f"more than {CAPACITY} rows; use one raw capture per input")
                row = parse_row(columns, fields)
                if rows:
                    prev = rows[-1]
                    gap = row["frame_seq"] - prev["frame_seq"] - 1
                    if gap < 0 or row["epoch"] < prev["epoch"]:
                        raise ValueError("frame_seq must increase and epoch must not decrease")
                    gaps += gap
                    resets += row["epoch"] != prev["epoch"]
                    # The writer records Post-to-Post elapsed time even across a
                    # sequence gap/reset. A missing interval, unlike a gap in IDs,
                    # makes this and every subsequent relative timestamp unknown.
                    if "frame_ns" not in row:
                        post_ns = None
                    elif post_ns is not None:
                        post_ns += row["frame_ns"]
                row["post_ns"] = post_ns
                rows.append(row)
        except (csv.Error, ValueError) as exc:
            raise ValueError(f"{path}:{reader.line_num}: {exc}") from exc
    return rows, gaps, resets


def timing(rows, name):
    values = sorted(row[name] for row in rows if name in row)
    n = len(values)
    # Integer nearest-rank, no interpolation between observations.
    return {"n": n, **{f"p{p}_ms": values[(p * n - 1) // 100] / MS if n else None
                       for p in (95, 99)}}


def draw_group(row):
    full, half = row.get("raymarch_full_boxes"), row.get("raymarch_half_boxes")
    copies = row.get("raymarch_depth_copies")
    mode = "unknown"
    if full is not None and half is not None:
        mode = ("none", "full", "half", "mixed")[int(full > 0) + 2 * int(half > 0)]
    depth = "unknown" if copies is None else ("yes" if copies else "no")
    return f"{mode}/copy={depth}"


def summarize(rows, covered):
    groups = defaultdict(list)
    for row in rows:
        groups[draw_group(row)].append(row)
    counts = {}
    for name in COUNTERS:
        values = [row[name] for row in rows if name in row]
        if values:
            counts[name] = {"n": len(values), "total": sum(values)}
    timers = {name: timing(rows, name) for name in TIMERS}
    stalls = sum(row["frame_ns"] >= 25 * MS for row in rows if "frame_ns" in row)
    return {
        "covered": covered, "rows": len(rows),
        "at_least_25ms": stalls if timers["frame_ns"]["n"] else None,
        "gpu_status": dict(Counter(row["gpu_status"] for row in rows)),
        "timers": timers,
        "counters": counts,
        "groups": {
            label: {"rows": len(group),
                    "ray_bit_rows": sum(bool(row["gpu_pass_mask"] & 4) for row in group),
                    "gpu_raymarch_ns": timing(group, "gpu_raymarch_ns"),
                    "frame_ns": timing(group, "frame_ns")}
            for label, group in sorted(groups.items())
        },
    }


def analyze(path, onset_ms):
    rows, gaps, resets = read_capture(path)
    timed = [row for row in rows if row["post_ns"] is not None]
    sections = {"capture": summarize(rows, True)}
    if onset_ms is not None:
        for label, (start, end) in RIFT_MS.items():
            lo, hi = (onset_ms + start) * MS, (onset_ms + end) * MS
            window = [row for row in timed if lo <= row["post_ns"] < hi]
            covered = bool(timed) and lo >= 0 and timed[-1]["post_ns"] >= hi
            sections[label] = summarize(window, covered)
    return {"file": str(path), "onset_ms": onset_ms, "sequence_gaps": gaps,
            "epoch_changes": resets, "unaligned_rows": len(rows) - len(timed), "sections": sections}


def number(value):
    return "-" if value is None else f"{value:.4f}"


def pair(stats):
    return f"{stats['n']:6} {number(stats['p95_ms']):>9} {number(stats['p99_ms']):>9}"


def diff(a, b, covered):
    if not covered or not a["n"] or not b["n"]:
        return "      -         -"
    return " ".join(f"{b[p] - a[p]:+9.4f}" for p in ("p95_ms", "p99_ms"))


def show(report):
    print("RunRender | Post intervals | nearest-rank ms | delta B-A | - = unavailable")
    for side, item in report.items():
        print(f"{side}: {item['file']} | onset_ms={item['onset_ms']} | skipped IDs={item['sequence_gaps']}"
              f" | epoch changes={item['epoch_changes']} | unaligned rows={item['unaligned_rows']}")
        if item["sequence_gaps"] or item["epoch_changes"] or item["unaligned_rows"]:
            print("  WARNING: discontinuity; intervals retained. Check the raw capture before comparing.")
    if report["A"]["onset_ms"] is None:
        print("No onset supplied. No Rift windows inferred.")
    else:
        print("Approximate stock Rift windows by Post wall time, NOT simulation time or effect identity.")
    for key in report["A"]["sections"]:
        bounds = "" if key == "capture" else f" | Post in [{RIFT_MS[key][0]}, {RIFT_MS[key][1]}) ms from onset"
        print(f"\n[{key}]{bounds}")
        sections = {side: item["sections"][key] for side, item in report.items()}
        covered = all(s["covered"] for s in sections.values())
        for side, section in sections.items():
            n = section["timers"]["frame_ns"]["n"]
            slow = f"{section['at_least_25ms']}/{n}" if n else "-"
            note = "" if section["covered"] else " (PARTIAL/OUTSIDE; no window delta)"
            print(f"{side}{note}: rows={section['rows']} >=25ms={slow} GPU={section['gpu_status']}")
        print(f"{'timer (ms)':<29}    A n       p95       p99     B n       p95       p99    d.p95     d.p99")
        for name in TIMERS:
            a, b = (s["timers"][name] for s in sections.values())
            if name == "frame_ns" or a["n"] or b["n"]:
                print(f"{name[:-3]:<29} {pair(a)}  {pair(b)} {diff(a, b, covered)}")
        print(f"{'counter':<29}    A n       total       mean     B n       total       mean")
        for name in COUNTERS:
            counts = [s["counters"].get(name) for s in sections.values()]
            if any(counts):
                cells = [f"{v['n']:6} {v['total']:11} {v['total']/v['n']:10.2f}" if v else f"{'-':>29}"
                         for v in counts]
                print(f"{name:<29} {cells[0]}  {cells[1]}")
        print("Raymarch by submitted boxes and depth copy | frame and GPU times in ms")
        print("  group                  rows  frame n       p95       p99 ray bit  GPU n       p95       p99")
        for side, section in sections.items():
            for label, group in section["groups"].items():
                print(f"{side} {label:<21} {group['rows']:6} {pair(group['frame_ns'])}"
                      f" {group['ray_bit_rows']:7} {pair(group['gpu_raymarch_ns'])}")
    print("\nUse a matched 0-VFX baseline. Small samples and different camera/warm-up paths can mislead.")
    print("Repeat A/A controls and alternate A/B order: small differences can be noise.")
    print("Nested CPU timers are not additive. GPU times cover completed, masked passes only, not the frame.")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("a", type=Path, help="reference CSV")
    cli.add_argument("b", type=Path, help="comparison CSV")
    for side in ("a", "b"):
        cli.add_argument(f"--{side}-onset-ms", type=int,
                         help=f"{side.upper()} onset in whole ms relative to first Post; supply both for Rift windows")
    cli.add_argument("--json", action="store_true", help="emit machine-readable per-run measurements")
    args = cli.parse_args()
    if (args.a_onset_ms is None) != (args.b_onset_ms is None):
        cli.error("supply both --a-onset-ms and --b-onset-ms, or neither")
    for offset in (args.a_onset_ms, args.b_onset_ms):
        if offset is not None and abs(offset) * MS >= 2**63:
            cli.error("onset must fit a signed nanosecond timestamp")
    try:
        report = {"A": analyze(args.a, args.a_onset_ms), "B": analyze(args.b, args.b_onset_ms)}
    except (ValueError, OSError) as exc:
        cli.error(str(exc))
    if args.json:
        print(json.dumps(report, indent=2, allow_nan=False))
    else:
        show(report)


if __name__ == "__main__":
    main()
