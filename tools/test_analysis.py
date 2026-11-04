"""Synthetic unit fixtures exercise formulas only; never used as device evidence."""
import unittest
from analyze_events import percentile, summarize


class AnalysisTests(unittest.TestCase):
    def test_percentiles_use_linear_interpolation(self):
        self.assertEqual(percentile([10, 20, 30, 40], .5), 25)
        self.assertAlmostEqual(percentile([10, 20, 30, 40], .95), 38.5)
        self.assertIsNone(percentile([], .95))

    def test_only_complete_runs_and_single_face_stage_times(self):
        rows = [{"event": "run_start", "run_id": "unit-fixture", "config": "test", "scenario": "live_unknown", "elapsed_ns": 0, "live_threshold": .8},
                {"event": "frame_callback", "run_id": "unit-fixture", "elapsed_ns": 1, "admitted": True},
                {"event": "frame_callback", "run_id": "unit-fixture", "elapsed_ns": 2, "admitted": False},
                {"event": "ui_display", "run_id": "unit-fixture", "elapsed_ns": 3, "face_count": 1, "e2e_ms": 20, "pad_ms": 5, "recognize_ms": 6},
                {"event": "ui_display", "run_id": "unit-fixture", "elapsed_ns": 4, "face_count": 0, "e2e_ms": 10, "pad_ms": 0, "recognize_ms": 0},
                {"event": "prediction", "run_id": "unit-fixture", "elapsed_ns": 5, "face_count": 1, "live_score": .9, "live_stable": True, "recognition_accept": False},
                {"event": "run_end", "run_id": "unit-fixture", "elapsed_ns": 1_000_000_000},
                {"event": "run_start", "run_id": "incomplete", "config": "test", "scenario": "unlabelled", "elapsed_ns": 2_000_000_000}]
        result = summarize(rows);self.assertEqual(len(result["runs"]), 1)
        run = result["runs"][0];self.assertEqual(run["effective_fps"], 2)
        self.assertEqual(run["application_drop_fraction"], .5)
        self.assertEqual(run["e2e_ms_mean"], 15);self.assertEqual(run["pad_ms_n"], 1)
        self.assertEqual(run["recognition_error_frames"], 0)
        self.assertEqual(result["incomplete_runs"], ["incomplete"])


if __name__ == "__main__":
    unittest.main()
