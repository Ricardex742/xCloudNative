#!/usr/bin/env python3
"""Prepare private field runs or summarize one structured session, without evaluating a release."""
import argparse
import json
from pathlib import Path

from compare_release_matrix import number, percentiles
from release_validation import read_json, require, sha256, valid_count

MATRIX = Path(__file__).with_name("playback_matrix.json")
ROUTES = {"EGL", "DIRECT", "DIRECT_SYNC", "DIRECT_ASYNC", "DIRECT_SYNC_FALLBACK"}
MEASURES = ("receivedRate", "decodedRate", "submittedFps", "droppedFramesPerSecond",
            "cpuMsPerSecond", "inputSchedulerMaxMs", "rttMs", "jitterMs", "bufferMs", "decodeMs", "h264Qp")
MOTION_COUNTS = ("inputFrames", "originals", "generated", "duplicates", "replaced", "missed",
                 "late", "lateDuringPrepare", "unavailable", "backlogSkips", "backlogDiscards",
                 "gpuQueued", "gpuDrawn", "gpuDiscarded", "overloadSkips", "idleSkips")


def plan():
    matrix = read_json(MATRIX)
    base_path = MATRIX.with_name(matrix["baseMatrix"])
    base = read_json(base_path)
    require(set(matrix["targets"]) == set(base["targets"]), "Categorias de aparelhos divergentes.")
    require(len(matrix["pairedOrder"]) == base["pairedRuns"], "Quantidade de pares divergente.")
    require(matrix["windowsSeconds"][-1] == base["longSessionSeconds"], "Duração divergente.")
    targets = {}
    for name, extra in matrix["targets"].items():
        scenarios = matrix["common"] + extra
        require(set(scenarios) <= matrix["scenarios"].keys(), "Cenário desconhecido.")
        targets[name] = {"device": dict.fromkeys(matrix["deviceFields"]), "requirements": base["targets"][name],
                         "scenarios": dict.fromkeys(scenarios, "pending")}
    return {"schema": 1, "matrixSha256": sha256(MATRIX), "releaseMatrixSha256": sha256(base_path),
            "reference": matrix["reference"], "targets": targets, "scenarioVariants": matrix["scenarios"],
            "pairedOrder": matrix["pairedOrder"], "pairedSeconds": base["pairedRunSeconds"],
            "longSessionSeconds": base["longSessionSeconds"], "windowsSeconds": matrix["windowsSeconds"],
            "checks": base["checks"], "incidents": base["incidents"],
            "runTemplate": dict.fromkeys(matrix["runFields"]),
            "p95MarginByMetricTemplate": dict.fromkeys(base["mandatoryMetrics"] | base["optionalMetrics"])}


def distribution(values):
    # Points are snapshots, never all frames. Avoid tail claims on tiny samples.
    stats = percentiles(values)
    if len(values) < 100:
        del stats["p99"]
    if len(values) < 20:
        del stats["p95"]
    return stats


def generation_runs(points):
    """Local timing samples and counter changes between comparable retained points only."""
    runs = []
    previous = None
    for point in points:
        mode = point.get("frameGeneration") or {}
        source, target = mode.get("sourceFps"), mode.get("targetFps")
        if (point.get("renderer") != "EGL" or not valid_count(point.get("segment"))
                or source not in (30, 60) or not valid_count(target, source) or target > source * 2):
            previous = None
            continue
        key = (point["segment"], source, target)
        counts = {k: mode[k] for k in MOTION_COUNTS if valid_count(mode.get(k))}
        if (previous is None or key != previous[0] or
                any(counts[k] < previous[1][k] for k in counts.keys() & previous[1].keys())):
            runs.append([])
        runs[-1].append((point["ms"], counts, mode))
        previous = key, counts
    for run in runs:
        start, first, mode = run[0]
        end, last, _ = run[-1]
        continuous = set(first).intersection(*(row[1] for row in run[1:]))
        timing = {}
        for k in ("queueP95Ms", "originalSubmitP95Ms", "workP95Ms"):
            values = [m[k] for _, _, m in run if number(m.get(k))]
            if values:
                timing[k] = distribution(values)
        yield {"firstMs": start, "lastMs": end, "sourceFps": mode["sourceFps"],
               "targetFps": mode["targetFps"], "retained": len(run),
               "counterDeltas": {k: last[k] - first[k] for k in sorted(continuous)} if end > start else {},
               "snapshotDistributions": timing}


def window(samples, start, end):
    points = [p for p in samples if start * 1000 <= p["ms"] < end * 1000]
    result = {"fromSeconds": start, "untilSeconds": end, "retained": len(points)}
    if not points:
        return result
    result.update(firstMs=points[0]["ms"], lastMs=points[-1]["ms"],
                  routes=sorted({p["renderer"] for p in points if p.get("renderer") in ROUTES}),
                  segments=sorted({p["segment"] for p in points if valid_count(p.get("segment"))}))
    modes = [p.get("frameGeneration") or {} for p in points]
    levels = [p.get("thermalStatus", mode.get("thermalStatus")) for p, mode in zip(points, modes)]
    levels = [level for level in levels if valid_count(level) and level <= 6]
    result["thermalStatusCounts"] = {str(n): levels.count(n) for n in range(7) if n in levels}
    result["generationTargetsFps"] = sorted({m["targetFps"] for m in modes if valid_count(m.get("targetFps"), 1)})
    result["mixedPath"] = len(result["routes"]) > 1 or len(result["segments"]) > 1
    result["measurements"] = {}
    if result["mixedPath"]:
        return result
    runs = list(generation_runs(points))
    if runs:
        result["generationRuns"] = runs
    for key in MEASURES:
        values = [p[key] for p in points if number(p.get(key))]
        if values:
            result["measurements"][key] = distribution(values)
    return result


def summarize(report):
    require(report.get("schema") == 1 and isinstance(report.get("health"), dict),
            "Use o JSON pós-partida com a linha do tempo.")
    samples = report["health"].get("samples")
    require(isinstance(samples, list) and len(samples) <= 240 and
            all(isinstance(p, dict) and valid_count(p.get("ms")) for p in samples), "Amostras inválidas.")
    require(all(a["ms"] < b["ms"] for a, b in zip(samples, samples[1:])), "Linha do tempo fora de ordem.")
    require(all(isinstance(p.get("frameGeneration") or {}, dict) for p in samples), "Geração inválida.")
    boundaries = read_json(MATRIX)["windowsSeconds"]
    if samples and samples[-1]["ms"] >= boundaries[-1] * 1000:
        boundaries.append(samples[-1]["ms"] // 1000 + 1)
    return {"schema": 1, "matrixSha256": sha256(MATRIX),
            "sessionVersion": report.get("sessionVersion"), "durationMs": report.get("durationMs"),
            "observedMs": report.get("observedMs"), "sampleStride": report["health"].get("sampleStride"),
            "sessionFailed": report["end"] == "FAILURE" if "end" in report else None,
            "interrupted": report.get("interruption") is not None,
            "windows": [window(samples, start, end) for start, end in zip(boundaries, boundaries[1:])]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    option = parser.add_mutually_exclusive_group(required=True)
    option.add_argument("--plan", action="store_true", help="Prepara a matriz de campo vazia.")
    option.add_argument("--report", type=Path, help="Lê um JSON pós-partida, sem enviá-lo pela rede.")
    args = parser.parse_args()
    try:
        result = plan() if args.plan else summarize(read_json(args.report))
        print(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False))
    except (OSError, ValueError, TypeError, KeyError, AttributeError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
