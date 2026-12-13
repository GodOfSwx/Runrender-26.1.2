"""Exercise the actual CLI using synthetic frames exported by VfxFrameCapture."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
CLI = HERE.parent / "compare_vfx_captures.py"
VOLUME = HERE / "fixtures" / "volume.csv"
ORDINARY = HERE / "fixtures" / "ordinary.csv"
OFFSETS = ("--a-onset-ms", "100", "--b-onset-ms", "400")
HEADER = "frame_seq,epoch,frame_ns,gpu_status,gpu_pass_mask\n"


class ComparisonTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "capture A.csv"

    def invoke(self, *args, expected=0):
        result = subprocess.run([sys.executable, CLI, *args], capture_output=True, text=True)
        self.assertEqual(expected, result.returncode, result.stderr)
        self.assertNotIn("Traceback", result.stderr)
        return result

    def reports(self, a, b, *args):
        data = json.loads(self.invoke(a, b, *args, "--json").stdout)
        return data["A"], data["B"]

    def test_relative_windows_are_half_open_and_use_distinct_onsets(self):
        a, b = self.reports(VOLUME, ORDINARY, *OFFSETS)
        for run in (a, b):
            sections = run["sections"]
            self.assertEqual(12, sections["capture"]["rows"])
            self.assertEqual(11, sections["capture"]["timers"]["frame_ns"]["n"])
            self.assertEqual(10, sections["effect"]["rows"])
            self.assertEqual(2, sections["preceding"]["rows"])
            window = sections["third_volume"]
            self.assertTrue(window["covered"])
            self.assertEqual(7, window["rows"])
            self.assertEqual(2, window["at_least_25ms"])  # 25 canceled + 1067 complete
            self.assertEqual(7, window["timers"]["frame_ns"]["n"])
            self.assertEqual(4, window["timers"]["quadbatch_cpu_ns"]["n"])
            self.assertEqual(3, window["timers"]["gpu_raymarch_ns"]["n"])
            self.assertEqual(2, window["timers"]["gpu_soft_ns"]["n"])
            self.assertEqual(1, window["timers"]["gpu_mesh_ns"]["n"])

    def test_draw_group_uses_submitted_boxes_not_query_status(self):
        a, b = self.reports(VOLUME, ORDINARY, *OFFSETS)
        detail = a["sections"]["third_volume"]
        groups = detail["groups"]
        self.assertEqual(2, groups["full/copy=no"]["ray_bit_rows"])
        self.assertEqual(0, groups["full/copy=no"]["gpu_raymarch_ns"]["n"])
        self.assertEqual(0.3, groups["half/copy=yes"]["gpu_raymarch_ns"]["p99_ms"])
        self.assertEqual(0.7, groups["mixed/copy=no"]["gpu_raymarch_ns"]["p95_ms"])
        self.assertEqual(1, groups["none/copy=no"]["rows"])
        self.assertEqual(8, detail["counters"]["volume_soft_quads"]["total"])
        ordinary = b["sections"]["third_volume"]
        self.assertEqual(["unknown/copy=unknown"], list(ordinary["groups"]))
        self.assertIsNone(ordinary["timers"]["volume_slice_cpu_ns"]["p95_ms"])
        self.assertNotIn("volume_soft_quads", ordinary["counters"])

    def test_no_inferred_onset_and_nearest_rank(self):
        rows = [f"{i},0,{i * 1_000_000},none,0\n" for i in range(1, 101)]
        self.path.write_text(HEADER + "".join(rows), encoding="utf-8-sig")
        a, _ = self.reports(self.path, VOLUME)
        self.assertEqual(["capture"], list(a["sections"]))
        section = a["sections"]["capture"]
        self.assertEqual({"n": 100, "p95_ms": 95, "p99_ms": 99}, section["timers"]["frame_ns"])
        self.assertEqual(76, section["at_least_25ms"])
        output = self.invoke(self.path, VOLUME).stdout
        self.assertIn("No Rift windows inferred", output)
        self.assertIn(">=25ms=76/100", output)

    def test_mask_status_blanks_and_zero_are_independent(self):
        self.path.write_text(HEADER.strip() + ",gpu_raymarch_ns\n"
                             "0,1,,complete,8,93000\n1,1,1,pending,4,45000\n"
                             "2,1,2,complete,4,\n3,1,3,complete,4,0\n")
        a, _ = self.reports(self.path, VOLUME)
        stats = a["sections"]["capture"]["timers"]
        self.assertEqual({"n": 1, "p95_ms": 0, "p99_ms": 0}, stats["gpu_raymarch_ns"])
        self.assertEqual(3, stats["frame_ns"]["n"])

    def test_gap_reset_and_unknown_timeline_keep_all_known_intervals(self):
        self.path.write_text(HEADER + "1,1,,pending,4\n5,2,2930000000,canceled,4\n"
                             "6,2,,none,0\n7,2,30000000,dropped,4\n")
        a, _ = self.reports(self.path, ORDINARY, *OFFSETS)
        self.assertEqual((3, 1, 2), (a["sequence_gaps"], a["epoch_changes"], a["unaligned_rows"]))
        self.assertEqual(2, a["sections"]["capture"]["at_least_25ms"])
        self.assertEqual(1, a["sections"]["third_volume"]["rows"])
        self.assertFalse(a["sections"]["third_volume"]["covered"])
        text = self.invoke(self.path, ORDINARY, *OFFSETS).stdout
        self.assertIn("WARNING: discontinuity", text)
        self.assertIn("no window delta", text)

    def test_header_only_and_no_intervals(self):
        self.path.write_text(HEADER)
        a, _ = self.reports(self.path, VOLUME, *OFFSETS)
        for section in a["sections"].values():
            self.assertIsNone(section["at_least_25ms"])
            self.assertIsNone(section["timers"]["frame_ns"]["p99_ms"])
        self.path.write_text(HEADER + "1,1,,none,0\n")
        self.assertIn("rows=1 >=25ms=-", self.invoke(self.path, ORDINARY).stdout)

    def test_geometry_detail_keeps_nested_times_and_optional_counts(self):
        keys = ",geom_ns,geom_elements_cpu_ns,geom_element_mesh_cpu_ns,geom_ribbon_quads"
        self.path.write_text(HEADER.strip() + keys + "\n"
                             "1,1,,none,0,400000,240000,110000,21\n")
        a, b = self.reports(self.path, ORDINARY)
        section = a["sections"]["capture"]
        self.assertEqual(.4, section["timers"]["geom_ns"]["p99_ms"])
        self.assertEqual(.24, section["timers"]["geom_elements_cpu_ns"]["p99_ms"])
        self.assertEqual(.11, section["timers"]["geom_element_mesh_cpu_ns"]["p99_ms"])
        self.assertEqual(21, section["counters"]["geom_ribbon_quads"]["total"])
        self.assertEqual(0, b["sections"]["capture"]["timers"]["geom_element_mesh_cpu_ns"]["n"])

    def test_malformed_input_reports_cli_error_without_traceback(self):
        for bad in ("", "frame_ns\n", HEADER.strip() + ",epoch\n", HEADER + "1,1,,none\n",
                    HEADER + "1,1,NaN,none,0\n", HEADER + "1,1,-4,none,0\n",
                    HEADER + "1,1,,unknown,0\n", HEADER + "1,1,,none,0\n1,2,5,none,0\n",
                    HEADER + "1,2,,none,0\n2,1,5,none,0\n", HEADER + '1,2,"unclosed'):
            with self.subTest(csv=bad):
                self.path.write_text(bad)
                error = self.invoke(self.path, ORDINARY, expected=2)
                self.assertIn("capture A.csv:", error.stderr)
        self.invoke(VOLUME, ORDINARY, "--a-onset-ms", "100", expected=2)
        self.invoke(VOLUME, ORDINARY, "--a-onset-ms", "NaN", "--b-onset-ms", "0", expected=2)


if __name__ == "__main__":
    unittest.main()
