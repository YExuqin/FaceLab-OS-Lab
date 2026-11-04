"""Summarize genuine device JSONL; no inputs means no invented result rows."""
import argparse
import csv
import json
import math
import statistics
from collections import defaultdict
from pathlib import Path


def percentile(values, fraction):
    ordered = sorted(values)
    if not ordered:
        return None
    position = (len(ordered) - 1) * fraction
    lo, hi = math.floor(position), math.ceil(position)
    return ordered[lo] + (ordered[hi] - ordered[lo]) * (position - lo)


def read_rows(paths):
    rows, seen = [], set()
    for path in paths:
        for number, line in enumerate(path.read_text(encoding="utf-8-sig").splitlines(), 1):
            if not line.strip():
                continue
            # Also accept raw `adb logcat -v raw -s FaceLab:I` output.
            if not line.lstrip().startswith("{"):
                continue
            value = json.loads(line)
            if value.get("schema") != 1 or "elapsed_ns" not in value:
                raise ValueError(f"{path}:{number}: not a FaceLab event")
            identity = (value.get("pid"), value.get("tid"), value["elapsed_ns"], value["event"], value.get("request_id"))
            if identity not in seen:
                rows.append(value)
                seen.add(identity)
    return sorted(rows, key=lambda x: x["elapsed_ns"])


def summarize(rows):
    starts = {row["run_id"]: row for row in rows if row["event"] == "run_start"}
    ends = {row["run_id"]: row for row in rows if row["event"] == "run_end"}
    runs = []
    for run_id, start in starts.items():
        if run_id not in ends:
            continue
        end = ends[run_id]
        duration = (end["elapsed_ns"] - start["elapsed_ns"]) / 1e9
        if duration <= 0:
            raise ValueError("non-positive run duration")
        selected = [row for row in rows if row.get("run_id") == run_id and start["elapsed_ns"] <= row["elapsed_ns"] <= end["elapsed_ns"]]
        displayed = [row for row in selected if row["event"] == "ui_display"]
        callbacks = [row for row in selected if row["event"] == "frame_callback"]
        predictions = [row for row in selected if row["event"] == "prediction" and row.get("face_count") == 1]
        entry = {"run_id": run_id, "config": start["config"], "scenario": start["scenario"], "duration_s": duration, "frames": len(displayed), "callbacks_observed": len(callbacks), "effective_fps": len(displayed) / duration, "application_drop_fraction": sum(not row.get("admitted", False) for row in callbacks) / len(callbacks) if callbacks else None, "errors": sum(row["event"] == "request_error" for row in selected), "predictions": len(predictions)}
        for metric in ("e2e_ms", "detect_ms", "pad_ms", "recognize_ms", "ipc_transport_ms", "queue_ms"):
            # PAD/recognition timing is only defined for single-face frames.
            valid = displayed if metric not in {"pad_ms", "recognize_ms"} else [x for x in displayed if x.get("face_count") == 1]
            values = [row[metric] for row in valid if metric in row and math.isfinite(row[metric])]
            entry[metric + "_n"] = len(values)
            entry[metric + "_mean"] = statistics.mean(values) if values else None
            entry[metric + "_p50"] = percentile(values, 0.5)
            entry[metric + "_p95"] = percentile(values, 0.95)
        pss_by_time = defaultdict(dict)
        for row in selected:
            if row["event"] == "resource":
                pss_by_time[int((row["elapsed_ns"] - start["elapsed_ns"]) / 1e9)][row["pid"]] = row["pss_kb"]
        entry["sampled_sum_pss_kb_mean"] = statistics.mean(sum(x.values()) for x in pss_by_time.values()) if pss_by_time else None
        entry["log_loss_max"] = max((row.get("log_lost", 0) for row in selected), default=0)
        cpu_by_pid = defaultdict(list)
        for row in selected:
            if row["event"] == "resource":
                cpu_by_pid[row["pid"]].append(row)
        cpu = []
        for samples in cpu_by_pid.values():
            if len(samples) >= 2:
                elapsed_ms = (samples[-1]["elapsed_ns"] - samples[0]["elapsed_ns"]) / 1e6
                cpu.append(100 * (samples[-1]["cpu_time_ms"] - samples[0]["cpu_time_ms"]) / elapsed_ms)
        entry["cpu_percent_one_core_units"] = sum(cpu) if cpu else None
        # Frame-based error counts; these frames are temporally correlated, not independent subjects.
        live = start["scenario"] in {"live_known", "live_unknown"}
        attack = start["scenario"] in {"print", "screen_photo", "screen_video"}
        entry["pad_wrong_frames"] = sum(bool(row["live_score"] >= start["live_threshold"]) != live for row in predictions) if live or attack else None
        entry["pad_wrong_rate"] = entry["pad_wrong_frames"] / len(predictions) if predictions and entry["pad_wrong_frames"] is not None else None
        entry["pad_stable_wrong_frames"] = sum(bool(row["live_stable"]) != live for row in predictions) if live or attack else None
        entry["recognition_error_frames"] = sum(bool(row["recognition_accept"]) != (start["scenario"] == "live_known") for row in predictions) if start["scenario"] in {"live_known", "live_unknown"} else None
        entry["recognition_error_rate"] = entry["recognition_error_frames"] / len(predictions) if predictions and entry["recognition_error_frames"] is not None else None
        entry["single_face_fraction"] = sum(row.get("face_count") == 1 for row in displayed) / len(displayed) if displayed else None
        runs.append(entry)
    repeated = []
    groups = defaultdict(list)
    for run in runs:
        groups[(run["config"], run["scenario"])].append(run)
    for (config, scenario), group in groups.items():
        result = {"config": config, "scenario": scenario, "repeats": len(group), "frames_total": sum(x["frames"] for x in group)}
        for metric in ("effective_fps", "e2e_ms_mean", "e2e_ms_p50", "e2e_ms_p95", "sampled_sum_pss_kb_mean", "cpu_percent_one_core_units"):
            values = [x[metric] for x in group if x[metric] is not None]
            result[metric + "_across_runs_mean"] = statistics.mean(values) if values else None
            result[metric + "_across_runs_sd"] = statistics.stdev(values) if len(values) > 1 else None
        repeated.append(result)
    return {"scope": "Actual input event files only; frame-correlated classroom data", "runs": runs, "repeated_configurations": repeated, "incomplete_runs": sorted(set(starts) - set(ends)), "notes": ["Application drops exclude CameraX-internal overwritten frames, which are not delivered to the analyzer.", "IPC transport is round-trip minus measured service residence, and includes caller/receiver scheduling; it is not pure Binder kernel time.", "PSS sums use approximate one-second bins; verify with adb dumpsys meminfo.", "Identity error counts assume a single enrolled consenting participant per known/unknown protocol.", "Frame error rates are not independent-subject or clip-level accuracy estimates."]}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("inputs", nargs="+", type=Path)
    parser.add_argument("--output", type=Path, default=Path("evidence/device-summary.json"))
    args = parser.parse_args()
    paths = [file for value in args.inputs for file in (sorted(value.glob("*.jsonl")) if value.is_dir() else [value])]
    if not paths:
        parser.error("No real event files were found")
    result = summarize(read_rows(paths))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False), encoding="utf-8")
    if result["runs"]:
        with args.output.with_suffix(".csv").open("w", newline="", encoding="utf-8-sig") as stream:
            writer = csv.DictWriter(stream, fieldnames=list(result["runs"][0]))
            writer.writeheader()
            writer.writerows(result["runs"])
    print(f"Complete genuine runs: {len(result['runs'])}; incomplete: {len(result['incomplete_runs'])}")


if __name__ == "__main__":
    main()
