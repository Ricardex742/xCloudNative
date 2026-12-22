import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from playback_baseline import plan, summarize


class PlaybackBaselineTest(unittest.TestCase):
    def test_direct_timing_keeps_transport_resets_and_does_not_imply_physical_frames(self):
        stage = dict(count=12, under8Ms=1, over25Ms=3, over33Ms=2, over50Ms=1, maxUs=55_000, extra="private")
        row = dict(ms=0, route="DIRECT_SYNC", input=stage, submitted=stage,
                   rendered=dict(count=0, under8Ms=0, over25Ms=0, over33Ms=0, over50Ms=0, maxUs=0),
                   superseded=3, inputTimeouts=0, lateSubmitted=1, maxDecodeUs=75_000, maxReleaseUs=450,
                   menuOpened=2, menuDrawn=1, menuRetried=1, menuTimeouts=1, name="private")
        report = {"schema": 1, "health": {"samples": [], "directMinutes": [row, dict(row, route="DIRECT_ASYNC")]}}
        windows = summarize(report)["directWindows"]
        self.assertEqual(["DIRECT_SYNC", "DIRECT_ASYNC"], [w["route"] for w in windows])
        self.assertEqual(2, windows[0]["submitted"]["over33Ms"])
        self.assertIsNone(windows[0]["rendered"])
        self.assertNotIn("private", str(windows))
        feedback = dict(matched=10, unmatched=2, betweenMatches=1, maxRenderUs=20000,
                        delayedCallbacks=4, maxCallbackDelayUs=70000, adjusted=2, maxLeadUs=3000,
                        privatePts="private")
        report["health"]["directMinutes"] = [dict(row, menuCommitted=1, feedback=feedback)]
        data = summarize(report)["directWindows"][0]
        self.assertEqual(2, data["feedback"]["adjusted"])
        self.assertEqual(1, data["menuCommitted"])
        self.assertNotIn("private", str(data))
        for invalid in ([dict(row, feedback=dict(feedback, maxLeadUs=3001))],
                        [dict(row, feedback=dict(feedback, delayedCallbacks=13))],
                        [dict(row, menuCommitted=-1)], [dict(row, route="EGL")], [row]*151, [dict(row, input=dict(stage, over33Ms=4))],
                        [dict(row, menuDrawn=True)], [dict(row, lateSubmitted=13)]):
            report["health"]["directMinutes"] = invalid
            with self.assertRaises(ValueError):
                summarize(report)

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

    def test_edits_split_totals_without_assigning_the_transition_to_a_profile(self):
        samples = []
        for profile, count, fps in [("FSR", 10, 90), ("FSR", 20, 90), ("HDR", 200, 60), ("HDR", 220, 60)]:
            samples.append({"ms": len(samples) * 2000, "renderer": "EGL", "segment": 1, "submittedFps": fps,
                            "imageFilter": {"profile": profile, "intensity": 100},
                            "frameGeneration": {"sourceFps": 60, "targetFps": 90, "generated": count}})
        first = summarize({"schema": 1, "health": {"samples": samples}})["windows"][0]
        self.assertTrue(first["mixedImage"])
        self.assertFalse(first["mixedPath"])
        self.assertEqual(first["measurements"], {})
        self.assertNotIn("generationRuns", first)
        a, b = first["runs"]
        self.assertEqual([run["imageFilter"]["profile"] for run in (a, b)], ["FSR", "HDR"])
        self.assertEqual([run["measurements"]["submittedFps"]["p50"] for run in (a, b)], [90, 60])
        self.assertEqual([run["generationRuns"][0]["counterDeltas"]["generated"] for run in (a, b)], [10, 20])

    def test_quick_edit_between_retained_points_is_preserved_but_not_confirmed(self):
        a = {"profile": "ORIGINAL", "simpleSharpness": 0}
        b = {"profile": "HDR", "intensity": 100}
        samples = [{"ms": ms, "imageFilter": a, "segment": 0, "renderer": "EGL",
                    "frameGeneration": {"sourceFps": 60, "targetFps": 90, "generated": ms}}
                   for ms in (0, 32000)]
        edits = [{"ms": 8000, "requested": b}, {"ms": 8000, "requested": a, "applied": a},
                 {"ms": 130000, "requested": b}]
        result = summarize({"schema": 1, "health": {"samples": samples, "profileChanges": edits}})
        self.assertEqual(result["profileChanges"], edits)
        runs = result["windows"][0]["runs"]
        self.assertEqual([r["generationRuns"][0]["counterDeltas"] for r in runs], [{}, {}])
        self.assertEqual(result["windows"][1]["retained"], 0)

    def test_effective_stage_geometry_and_unknown_samples_are_separate_and_filtered(self):
        base = {"profile": "FSR", "fsrStage": "RCAS", "surfaceHeight": 976,
                "sourceWidth": 2112, "requested": {"profile": "FSR", "output": "AUTO", "raw": "private"}}
        images = [base, {**base, "surfaceHeight": 974}, {**base, "fsrStage": "BYPASSED"},
                  None, {**base, "labStage": {"scale": 1.25, "extra": "private"}},
                  {"profile": "private", "simpleSharpness": 999, "reduced": "private"}]
        samples = [{"ms": i, "imageFilter": image, "renderer": "EGL", "segment": 0}
                   for i, image in enumerate(images)]
        result = summarize({"schema": 1, "health": {"samples": samples}})
        runs = result["windows"][0]["runs"]
        self.assertEqual(len(runs), len(images))
        self.assertEqual(runs[0]["imageFilter"]["requested"], {"profile": "FSR", "output": "AUTO"})
        self.assertNotIn("imageFilter", runs[3])
        self.assertNotIn("private", str(result))
        self.assertNotIn("999", str(result))

    def test_generation_pauses_and_display_changes_break_counter_deltas(self):
        samples = [{"ms": i, "segment": 0, "renderer": "EGL", "frameGeneration":
                    {"sourceFps": 60, "targetFps": 60, "generated": i, "phase": phase, "displayHz": hz}}
                   for i, (phase, hz) in enumerate([("ACTIVE", 90), ("THERMAL", 90), ("THERMAL", 120)])]
        runs = summarize({"schema": 1, "health": {"samples": samples}})["windows"][0]["generationRuns"]
        self.assertEqual([(r["phase"], r["displayHz"], r["counterDeltas"]) for r in runs],
                         [("ACTIVE", 90, {}), ("THERMAL", 90, {}), ("THERMAL", 120, {})])

    def test_history_at_capacity_does_not_extrapolate_earlier_conditions(self):
        edits = [{"ms": ms, "requested": {"profile": "HDR"}} for ms in range(100, 196)]
        samples = [{"ms": ms, "renderer": "EGL", "segment": 0, "frameGeneration":
                    {"sourceFps": 60, "targetFps": 90, "generated": ms}} for ms in (0, 32, 195, 220)]
        result = summarize({"schema": 1, "health": {"samples": samples, "profileChanges": edits}})
        self.assertTrue(result["profileHistoryAtCapacity"])
        self.assertEqual([r["generationRuns"][0]["counterDeltas"] for r in result["windows"][0]["runs"]],
                         [{}, {}, {"generated": 25}])

    def test_route_changes_and_missing_metadata_do_not_pool_image_runs(self):
        samples = [{"ms": i, "renderer": route, "imageFilter": {"profile": "FSR"}, "submittedFps": 60}
                   for i, route in enumerate(["EGL", None, "EGL", "DIRECT_SYNC"])]
        first = summarize({"schema": 1, "health": {"samples": samples}})["windows"][0]
        self.assertTrue(first["mixedPath"])
        self.assertFalse(first["mixedImage"])
        self.assertEqual([run["retained"] for run in first["runs"]], [1, 1, 1, 1])
        self.assertNotIn("renderer", first["runs"][1])

    def test_profile_history_bounds_and_structure(self):
        change = {"ms": 1, "requested": {"profile": "FSR"}}
        for edits in ([change] * 97, [{}], [change, dict(change, ms=0)], [dict(change, applied="private")]):
            with self.assertRaises(ValueError):
                summarize({"schema": 1, "health": {"samples": [], "profileChanges": edits}})

    def test_rejects_wrong_export_and_unordered_or_unbounded_series(self):
        for data in ({}, {"samples": [{"ms": 1}, {"ms": 1}]}, {"samples": [{"ms": -1}]},
                     {"samples": [{"ms": i} for i in range(241)]}):
            with self.assertRaises(ValueError):
                summarize({"schema": 1, "health": data})
