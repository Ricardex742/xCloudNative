import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from playback_baseline import plan, summarize


class PlaybackBaselineTest(unittest.TestCase):
    def test_plans_cover_release_targets_without_assuming_physical_results(self):
        draft = plan()
        self.assertEqual(len(draft["targets"]), 8)
        for target in draft["targets"].values():
            self.assertEqual(set(target["scenarios"].values()), {"pending"})
            self.assertIn("HEAT", target["scenarios"])
            self.assertIn("INPUT", target["scenarios"])
            self.assertIn("DIRECT", target["scenarios"])
        self.assertIsNone(draft["p95MarginByMetricTemplate"]["inputToPhotonMs"])
        self.assertEqual(draft["pairedOrder"], ["AB", "BA", "AB"])
        self.assertEqual(draft["longSessionSeconds"], 3600)

    def test_no_invented_input_latency_thermal_values_or_build_for_old_exports(self):
        report = {"schema": 1, "version": "exporter", "end": "FAILURE", "health": {"samples": [
            {"ms": 1000, "decodedRate": 57, "frameGeneration": {"thermalStatus": 2}},
            {"ms": 120000, "submittedFps": 89, "renderer": "private", "segment": 2},
        ]}}
        result = summarize(report)
        self.assertTrue(result["sessionFailed"])
        self.assertIsNone(result["sessionVersion"])
        self.assertNotIn("private", str(result))
        first, warm, sustained = result["windows"][:3]
        self.assertEqual(first["thermalStatusCounts"], {"2": 1})
        self.assertEqual(set(first["measurements"]), {"decodedRate"})
        self.assertNotIn("p95", first["measurements"]["decodedRate"])
        self.assertEqual(warm["segments"], [2])
        self.assertEqual(warm["thermalStatusCounts"], {})
        self.assertEqual(sustained["retained"], 0)

    def test_separates_sustained_samples_and_keeps_sessions_beyond_one_hour(self):
        samples = [{"ms": 1000 * i, "inputSchedulerMaxMs": i % 3, "cpuMsPerSecond": 1500,
                    "renderer": "DIRECT_ASYNC"} for i in range(120)]
        samples.extend([{"ms": 600000, "thermalStatus": 3, "inputSchedulerMaxMs": 12}, {"ms": 3600000}])
        result = summarize({"schema": 1, "health": {"samples": samples, "sampleStride": 4}})
        self.assertEqual(result["sampleStride"], 4)
        initial = result["windows"][0]
        self.assertEqual(initial["routes"], ["DIRECT_ASYNC"])
        self.assertEqual(initial["measurements"]["inputSchedulerMaxMs"]["p95"], 2)
        self.assertEqual(initial["measurements"]["cpuMsPerSecond"]["p50"], 1500)
        self.assertEqual(result["windows"][2]["thermalStatusCounts"], {"3": 1})
        self.assertEqual(sum(row["retained"] for row in result["windows"]), len(samples))

    def test_reconnect_or_changed_renderer_does_not_pool_measurements(self):
        for change in ({"segment": 2}, {"renderer": "DIRECT_SYNC"}):
            sample = {"ms": 1000, "renderer": "EGL", "segment": 1, "submittedFps": 60}
            other = {**sample, **change, "ms": 3000, "submittedFps": 0}
            result = summarize({"schema": 1, "health": {"samples": [sample, other]}})
            first = result["windows"][0]
            self.assertTrue(first["mixedPath"])
            self.assertEqual(first["measurements"], {})
            self.assertIsNone(result["sessionFailed"])

    def test_motion_counter_changes_stop_at_cadence_switches_resets_and_missing_samples(self):
        samples = []
        def add(rate, total, **extra):
            samples.append({"ms": len(samples) * 1000, "segment": 0, "renderer": "EGL",
                            "frameGeneration": {"sourceFps": rate, "targetFps": rate * 2,
                                                "originals": total, **extra}})
        add(30, 100, backlogSkips=2, queueP95Ms=1.5, originalSubmitP95Ms=18)
        add(30, 130, backlogSkips=5, queueP95Ms=2, originalSubmitP95Ms=19)
        add(60, 190, generated=80)
        add(60, 1, generated=0)
        add(60, 61, generated=48)
        samples.append({"ms": 5000, "segment": 0, "renderer": "EGL"})
        add(60, 181)
        window = summarize({"schema": 1, "health": {"samples": samples}})["windows"][0]
        first, change, reset, gap = window["generationRuns"]
        self.assertEqual(first["counterDeltas"], {"originals": 30, "backlogSkips": 3})
        self.assertEqual(first["snapshotDistributions"]["queueP95Ms"]["p50"], 1.75)
        self.assertEqual(change["counterDeltas"], {})
        self.assertEqual(reset["counterDeltas"], {"originals": 60, "generated": 48})
        self.assertEqual(gap["counterDeltas"], {})

    def test_no_interpolation_of_missing_or_unsupported_motion_readings(self):
        samples = [{"ms": index, "segment": 0, "renderer": "EGL", "frameGeneration":
                    {"sourceFps": 30, "targetFps": 45, "inputFrames": 30 * index,
                     "queueP95Ms": -1, "backlogDiscards": count}}
                   for index, count in enumerate([2, None, 5])]
        report = {"schema": 1, "health": {"samples": samples}}
        run, = summarize(report)["windows"][0]["generationRuns"]
        self.assertEqual(run["counterDeltas"], {"inputFrames": 60})
        self.assertEqual(run["snapshotDistributions"], {})
        for sample in samples:
            sample["renderer"] = "DIRECT_SYNC"
        self.assertNotIn("generationRuns", summarize(report)["windows"][0])

    def test_rejects_wrong_export_and_unordered_or_unbounded_series(self):
        for data in ({}, {"samples": [{"ms": 1}, {"ms": 1}]}, {"samples": [{"ms": -1}]},
                     {"samples": [{"ms": i} for i in range(241)]}):
            with self.assertRaises(ValueError):
                summarize({"schema": 1, "health": data})
