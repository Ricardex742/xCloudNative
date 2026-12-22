#!/usr/bin/env python3
"""Prepare private field runs or summarize one structured session, without evaluating a release."""
import argparse
import json
from bisect import bisect_right
from itertools import groupby
from pathlib import Path

from compare_release_matrix import number, percentiles
from release_validation import read_json, require, sha256, valid_count

MATRIX = Path(__file__).with_name("playback_matrix.json")
MAX_PROFILE_CHANGES = 96
ROUTES = {"EGL", "DIRECT", "DIRECT_SYNC", "DIRECT_ASYNC", "DIRECT_SYNC_FALLBACK"}
MEASURES = ("receivedRate", "decodedRate", "submittedFps", "droppedFramesPerSecond",
            "cpuMsPerSecond", "inputSchedulerMaxMs", "rttMs", "jitterMs", "bufferMs", "decodeMs",
            "h264Qp", "lossPercent", "bitrateMbps")
MOTION_COUNTS = ("inputFrames", "originals", "generated", "duplicates", "replaced", "missed",
                 "late", "lateDuringPrepare", "unavailable", "backlogSkips", "backlogDiscards",
                 "gpuQueued", "gpuDrawn", "gpuDiscarded", "overloadSkips", "idleSkips",
                 "syncFailures", "timingSkips", "workloadReductions", "workloadRecoveries")
PHASES = ("OFF", "WAITING", "WAITING_60", "ACTIVE", "ORIGINAL", "WAITING_DISPLAY", "UNSUPPORTED",
          "NEXT_SESSION", "POWER_SAVE", "THERMAL", "MEMORY", "PROTECTED", "LATE", "UNAVAILABLE",
          "ERROR", "COMPARISON")
IMAGE_ENUMS = {
    "profile": ("ORIGINAL", "LIGHT", "FSR", "HDR", "CINEMA_BRIGHT", "CINEMA_DARK", "CUSTOM"),
    "scaling": ("OFF", "FSR1"),
    "comparison": ("PROCESSED", "ORIGINAL", "SPLIT"),
    "output": ("AUTO", "QHD_1440", "UHD_4K"),
    "fsrStage": ("OFF", "PENDING", "BYPASSED", "FAILED", "RCAS", "EASU", "EASU_RCAS"),
}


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


def image_fields(value, *, nested=True):
    """Keep only known settings, without guessing the applied state from a selection."""
    if value is None:
        return {}
    require(isinstance(value, dict), "Dados de imagem inválidos.")
    result = {k: value[k] for k, allowed in IMAGE_ENUMS.items() if value.get(k) in allowed}
    for key in ("intensity", "simpleSharpness", "autoStrength", "nativeSharpness", "labLevel", "restoration"):
        if valid_count(value.get(key)) and value[key] <= 100:
            result[key] = value[key]
    for key in ("surfaceWidth", "surfaceHeight", "sourceWidth", "sourceHeight", "width", "height"):
        if valid_count(value.get(key), 1) and value[key] <= 16384:
            result[key] = value[key]
    for key in ("tv", "reduced", "fixed1080p", "economy", "neural"):
        if isinstance(value.get(key), bool):
            result[key] = value[key]
    if number(value.get("scale")) and 1 <= value["scale"] <= 2:
        result["scale"] = value["scale"]
    if nested:
        for key in ("requested", "labStage"):
            fields = image_fields(value.get(key), nested=False)
            if fields:
                result[key] = fields
    return result


def profile_changes(changes):
    require(isinstance(changes, list) and len(changes) <= MAX_PROFILE_CHANGES, "Histórico de imagem inválido.")
    edits = []
    for change in changes:
        require(isinstance(change, dict) and valid_count(change.get("ms"))
                and isinstance(change.get("requested"), dict), "Troca de imagem inválida.")
        require(not edits or change["ms"] >= edits[-1]["ms"], "Trocas de imagem fora de ordem.")
        edit = {"ms": change["ms"], "requested": image_fields(change["requested"])}
        applied = image_fields(change.get("applied"))
        if applied:
            edit["applied"] = applied
        edits.append(edit)
    return edits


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
        state = {}
        if mode.get("phase") in PHASES:
            state["phase"] = mode["phase"]
        if number(mode.get("displayHz")) and mode["displayHz"] > 0:
            state["displayHz"] = mode["displayHz"]
        key = (point["segment"], source, target, state)
        counts = {k: mode[k] for k in MOTION_COUNTS if valid_count(mode.get(k))}
        if (previous is None or key != previous[0] or
                any(counts[k] < previous[1][k] for k in counts.keys() & previous[1].keys())):
            runs.append((state, []))
        runs[-1][1].append((point["ms"], counts, mode))
        previous = key, counts
    for state, run in runs:
        start, first, mode = run[0]
        end, last, _ = run[-1]
        continuous = set(first).intersection(*(row[1] for row in run[1:]))
        timing = {}
        for k in ("queueP95Ms", "originalSubmitP95Ms", "workP95Ms"):
            values = [m[k] for _, _, m in run if number(m.get(k))]
            if values:
                timing[k] = distribution(values)
        yield {**state, "firstMs": start, "lastMs": end, "sourceFps": mode["sourceFps"],
               "targetFps": mode["targetFps"], "retained": len(run),
               "counterDeltas": {k: last[k] - first[k] for k in sorted(continuous)} if end > start else {},
               "snapshotDistributions": timing}


def measurements(points):
    result = {}
    for key in MEASURES:
        values = [p[key] for p in points if number(p.get(key))]
        if values:
            result[key] = distribution(values)
    return result


def window(samples, start, end, edit_times):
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

    # The graph is thinned independently from edits. A brief A → B → A between
    # retained points must still interrupt cumulative counters, even on the same route.
    def condition(point):
        route = point.get("renderer")
        path = (route if route in ROUTES else None, point.get("segment"))
        image = image_fields(point.get("imageFilter"))
        epoch = bisect_right(edit_times, point["ms"])
        # Once the history fills, older edits may have been evicted. Isolate
        # points before the earliest known edit rather than assume continuity.
        if epoch == 0 and len(edit_times) == MAX_PROFILE_CHANGES:
            epoch = -1 - point["ms"]
        return path, (image, epoch)

    groups = [(key, list(group)) for key, group in groupby(points, condition)]
    first_path, first_image = groups[0][0]
    result["mixedPath"] = any(path != first_path for (path, _), _ in groups)
    result["mixedImage"] = any(state != first_image for (_, state), _ in groups)
    result["measurements"] = {}
    if len(groups) > 1:
        result["runs"] = []
    for ((route, segment), (image, _)), group in groups:
        run = result
        if len(groups) > 1:
            run = {"firstMs": group[0]["ms"], "lastMs": group[-1]["ms"], "retained": len(group)}
            if route:
                run["renderer"] = route
            if valid_count(segment):
                run["segment"] = segment
            result["runs"].append(run)
        if image:
            run["imageFilter"] = image
        run["measurements"] = measurements(group)
        generation = list(generation_runs(group))
        if generation:
            run["generationRuns"] = generation
    return result


def direct_windows(rows):
    """Keep resets and batched codec notifications separate from the sampled WebRTC graph."""
    require(isinstance(rows, list) and len(rows) <= 150, "Histórico da Saída direta inválido.")
    result = []
    for row in rows:
        require(isinstance(row, dict) and valid_count(row.get("ms")) and
                isinstance(row.get("route"), str) and row["route"] in ROUTES - {"EGL"} and
                (not result or row["ms"] >= result[-1]["ms"]), "Janela da Saída direta inválida.")
        item = {"ms": row["ms"], "route": row["route"]}
        for stage in ("input", "submitted", "rendered"):
            timing = row.get(stage)
            fields = ("count", "under8Ms", "over25Ms", "over33Ms", "over50Ms", "maxUs")
            require(isinstance(timing, dict) and all(valid_count(timing.get(k)) for k in fields)
                    and timing["over50Ms"] <= timing["over33Ms"] <= timing["over25Ms"]
                    and timing["under8Ms"] + timing["over25Ms"] <= timing["count"] <= 1_000_000,
                    "Intervalos da Saída direta inválidos.")
            item[stage] = {k: timing[k] for k in fields} if timing["count"] else None
        for field in ("superseded", "inputTimeouts", "lateSubmitted", "maxDecodeUs", "maxReleaseUs",
                      "menuOpened", "menuDrawn", "menuRetried", "menuTimeouts"):
            require(valid_count(row.get(field)), "Contador da Saída direta inválido.")
            item[field] = row[field]
        if "menuCommitted" in row:
            require(valid_count(row["menuCommitted"]), "Contador de composição inválido.")
            item["menuCommitted"] = row["menuCommitted"]
        if "feedback" in row:
            values = row["feedback"]
            fields = ("matched", "unmatched", "betweenMatches", "maxRenderUs",
                      "delayedCallbacks", "maxCallbackDelayUs", "adjusted", "maxLeadUs")
            require(isinstance(values, dict) and all(valid_count(values.get(k)) for k in fields)
                    and values["delayedCallbacks"] <= values["matched"] + values["unmatched"]
                    and values["maxLeadUs"] <= 3000, "Tempos da Saída direta inválidos.")
            item["feedback"] = {k: values[k] for k in fields}
        require(item["lateSubmitted"] <= row["submitted"]["count"], "Total de envios atrasados inválido.")
        result.append(item)
    return result


def summarize(report):
    require(report.get("schema") == 1 and isinstance(report.get("health"), dict),
            "Use o JSON pós-partida com a linha do tempo.")
    samples = report["health"].get("samples")
    require(isinstance(samples, list) and len(samples) <= 240 and
            all(isinstance(p, dict) and valid_count(p.get("ms")) for p in samples), "Amostras inválidas.")
    require(all(a["ms"] < b["ms"] for a, b in zip(samples, samples[1:])), "Linha do tempo fora de ordem.")
    require(all(p.get("frameGeneration") is None or isinstance(p["frameGeneration"], dict)
                for p in samples), "Geração inválida.")
    require(all(p.get("renderer") is None or isinstance(p["renderer"], str) for p in samples),
            "Renderizador inválido.")
    require(all(p.get("segment") is None or valid_count(p["segment"]) for p in samples), "Segmento inválido.")
    direct = direct_windows(report["health"].get("directMinutes", []))
    edits = profile_changes(report["health"].get("profileChanges", []))
    edit_times = [edit["ms"] for edit in edits]
    boundaries = read_json(MATRIX)["windowsSeconds"]
    if samples and samples[-1]["ms"] >= boundaries[-1] * 1000:
        boundaries.append(samples[-1]["ms"] // 1000 + 1)
    return {"schema": 1, "matrixSha256": sha256(MATRIX),
            "sessionVersion": report.get("sessionVersion"), "durationMs": report.get("durationMs"),
            "observedMs": report.get("observedMs"), "sampleStride": report["health"].get("sampleStride"),
            "sessionFailed": report["end"] == "FAILURE" if "end" in report else None,
            "interrupted": report.get("interruption") is not None,
            **({"directWindows": direct} if direct else {}),
            "profileChanges": edits, "profileHistoryAtCapacity": len(edits) == MAX_PROFILE_CHANGES,
            "windows": [window(samples, start, end, edit_times) for start, end in zip(boundaries, boundaries[1:])]}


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
