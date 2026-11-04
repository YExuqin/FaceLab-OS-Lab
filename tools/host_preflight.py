"""Real Windows CPU model checks and repeated microbenchmarks, never phone results."""
import csv
import hashlib
import json
import platform
import statistics
import time
from pathlib import Path

import numpy as np
import onnxruntime as ort

ROOT = Path(__file__).resolve().parents[1]


def main():
    manifest = json.loads((ROOT / "models-manifest.json").read_text(encoding="utf-8"))
    models = ROOT / "app/src/main/assets/models"
    output = ROOT / "evidence/host"
    output.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(2026)
    raw, summaries = [], []
    cases = [("scrfd_500m.onnx", 320), ("scrfd_500m.onnx", 640), ("edgeface_xxs.onnx", 112), ("edgeface_xxs_int8.onnx", 112), ("minifasnet_v2.onnx", 80)]
    for file, side in cases:
        record = next(value for value in manifest["models"] if value["file"] == file)
        assert hashlib.sha256((models / file).read_bytes()).hexdigest() == record["sha256"]
        sample = rng.uniform(0, 255, (1, 3, side, side)).astype(np.float32)
        if not file.startswith("minifasnet"):
            sample = (sample - 127.5) / (128 if file.startswith("scrfd") else 127.5)
        for threads in (1, 2, 4):
            options = ort.SessionOptions()
            options.intra_op_num_threads = threads
            options.inter_op_num_threads = 1
            session = ort.InferenceSession(str(models / file), sess_options=options, providers=["CPUExecutionProvider"])
            inputs = {session.get_inputs()[0].name: sample}
            for _ in range(5):
                values = session.run(None, inputs)
                assert all(np.isfinite(value).all() for value in values)
            for repeat in range(1, 4):
                durations = []
                for index in range(30):
                    start = time.perf_counter_ns()
                    session.run(None, inputs)
                    milliseconds = (time.perf_counter_ns() - start) / 1e6
                    durations.append(milliseconds)
                    raw.append({"scope": "host_cpu_synthetic_input", "model": file, "side": side, "threads": threads, "repeat": repeat, "sample": index + 1, "milliseconds": milliseconds})
                summaries.append({"model": file, "side": side, "threads": threads, "repeat": repeat, "n": len(durations), "mean_ms": statistics.mean(durations), "p50_ms": float(np.percentile(durations, 50)), "p95_ms": float(np.percentile(durations, 95))})
            print("benchmarked", file, side, threads, flush=True)
    # Quantization deviation on paired numerical inputs. This is not biometric accuracy.
    sessions = [ort.InferenceSession(str(models / name), providers=["CPUExecutionProvider"]) for name in ("edgeface_xxs.onnx", "edgeface_xxs_int8.onnx")]
    paired = []
    for index in range(10):
        sample = rng.uniform(-1, 1, (1, 3, 112, 112)).astype(np.float32)
        a, b = [session.run(None, {session.get_inputs()[0].name: sample})[0].ravel() for session in sessions]
        paired.append({"sample": index + 1, "cosine": float(np.dot(a, b) / (np.linalg.norm(a) * np.linalg.norm(b))), "max_absolute_error": float(np.max(np.abs(a - b)))})
    result = {"scope": "Windows host CPU, synthetic numeric inputs; excludes camera, JPEG, Binder and UI; not device performance or face accuracy", "platform": platform.platform(), "processor": platform.processor(), "python": platform.python_version(), "runtime": ort.__version__, "warmup": 5, "repeats": 3, "samples_per_repeat": 30, "benchmarks": summaries, "quantized_embedding_numerical_pairs": paired, "models": [{k: item[k] for k in ("file", "bytes", "sha256")} for item in manifest["models"]]}
    (output / "model-preflight.json").write_text(json.dumps(result, ensure_ascii=False, indent=2, allow_nan=False), encoding="utf-8")
    with (output / "model-timings.csv").open("w", newline="", encoding="utf-8-sig") as stream:
        writer = csv.DictWriter(stream, fieldnames=list(raw[0]));writer.writeheader();writer.writerows(raw)
    print(f"Saved {len(raw)} genuine timing observations, {len(summaries)} repeat summaries", flush=True)


if __name__ == "__main__":
    main()
