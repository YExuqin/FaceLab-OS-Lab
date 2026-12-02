"""Download official research weights, export ONNX, and check real inference.

Run in an isolated Python 3.9+ environment with requirements-models.txt.
All upstream files and final ONNX artifacts are recorded by SHA-256.
"""
import hashlib
import importlib.util
import json
import shutil
import ssl
import sys
import tempfile
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
CACHE = ROOT / "tools/.cache"
ASSETS = ROOT / "app/src/main/assets/models"
MANIFEST = ROOT / "models-manifest.json"
EDGE_REV = "ba955538e06a03249ce4f6a3217a1031b44b631f"
SOURCES = []
LOCKED_SOURCES = {
    item["file"]: item["sha256"]
    for item in (json.loads(MANIFEST.read_text(encoding="utf-8"))["upstream"] if MANIFEST.exists() else [])
}
TLS = ssl.create_default_context()
if sys.platform == "win32":
    # Conda Python may omit the Windows root store from its bundled CA file.
    for certificate, encoding, _ in ssl.enum_certificates("ROOT") + ssl.enum_certificates("CA"):
        if encoding == "x509_asn":
            TLS.load_verify_locations(cadata=ssl.DER_cert_to_PEM_cert(certificate))


def fetch(relative, url):
    path = CACHE / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        for attempt in range(4):
            try:
                print("download", relative, flush=True)
                request = urllib.request.Request(url, headers={"User-Agent": "FaceLab-academic/1.0"})
                with urllib.request.urlopen(request, timeout=45, context=TLS) as response, path.with_suffix(".part").open("wb") as output:
                    shutil.copyfileobj(response, output)
                path.with_suffix(".part").replace(path)
                break
            except (urllib.error.URLError, TimeoutError, ConnectionError) as error:
                if attempt == 3:
                    raise
                print(type(error).__name__, "retry", flush=True)
                time.sleep(2 + attempt)
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    if relative in LOCKED_SOURCES and digest != LOCKED_SOURCES[relative]:
        raise ValueError(f"Upstream hash changed for {relative}; inspect source before updating the manifest")
    SOURCES.append({"file": relative, "url": url, "bytes": path.stat().st_size, "sha256": digest})
    return path


def main():
    import numpy as np
    import onnx
    import onnxruntime as ort
    import torch
    from onnxruntime.quantization import QuantType, quantize_dynamic

    CACHE.mkdir(exist_ok=True)
    ASSETS.mkdir(parents=True, exist_ok=True)
    torch.set_num_threads(2)
    torch.manual_seed(2026)
    buffalo = fetch("buffalo_sc.zip", "https://github.com/deepinsight/insightface/releases/download/v0.7/buffalo_sc.zip")
    with zipfile.ZipFile(buffalo) as archive:
        names = [name for name in archive.namelist() if name.endswith("det_500m.onnx")]
        if len(names) != 1:
            raise ValueError("SCRFD-500M was not uniquely found in official model pack")
        (ASSETS / "scrfd_500m.onnx").write_bytes(archive.read(names[0]))
    for name in ("__init__.py", "timmfr.py"):
        fetch("edge/backbones/" + name, f"https://raw.githubusercontent.com/otroshi/edgeface/{EDGE_REV}/backbones/{name}")
    fetch("edge/LICENSE", f"https://raw.githubusercontent.com/otroshi/edgeface/{EDGE_REV}/LICENSE")
    weights = fetch("edge/edgeface_xxs.pt", f"https://raw.githubusercontent.com/otroshi/edgeface/{EDGE_REV}/checkpoints/edgeface_xxs.pt")
    sys.path.insert(0, str(CACHE / "edge"))
    from backbones import get_model
    edge = get_model("edgeface_xxs")
    edge.load_state_dict(torch.load(weights, map_location="cpu", weights_only=True))
    edge.eval()
    edge_input = torch.randn(1, 3, 112, 112)
    edge_path = ASSETS / "edgeface_xxs.onnx"
    torch.onnx.export(edge, edge_input, str(edge_path), input_names=["input"], output_names=["embedding"], opset_version=17, dynamo=False)

    pad_base = "https://raw.githubusercontent.com/minivision-ai/Silent-Face-Anti-Spoofing/master"
    pad_source = fetch("pad/MiniFASNet.py", pad_base + "/src/model_lib/MiniFASNet.py")
    fetch("pad/LICENSE", pad_base + "/LICENSE")
    # The published check averages two context ratios; both are exported, one crop each.
    pad_specs = (
        ("2.7_80x80_MiniFASNetV2.pth", "MiniFASNetV2", "minifasnet_v2.onnx"),
        ("4_0_0_80x80_MiniFASNetV1SE.pth", "MiniFASNetV1SE", "minifasnet_v1se.onnx"),
    )
    spec = importlib.util.spec_from_file_location("minifas", pad_source)
    module = importlib.util.module_from_spec(spec)
    sys.modules["minifas"] = module
    spec.loader.exec_module(module)
    pad_models = []
    for weights_name, class_name, onnx_name in pad_specs:
        pad_weights = fetch("pad/" + weights_name, pad_base + "/resources/anti_spoof_models/" + weights_name)
        pad = getattr(module, class_name)(conv6_kernel=(5, 5))
        state = torch.load(pad_weights, map_location="cpu", weights_only=True)
        pad.load_state_dict({key.removeprefix("module."): value for key, value in state.items()})
        pad.eval()
        pad_input = torch.rand(1, 3, 80, 80) * 255
        pad_path = ASSETS / onnx_name
        torch.onnx.export(pad, pad_input, str(pad_path), input_names=["input"], output_names=["logits"], opset_version=17, dynamo=False)
        pad_models.append((onnx_name.removesuffix(".onnx"), pad, pad_input, pad_path))
    for source_name in ("anti_spoof_predict.py", "generate_patches.py", "utility.py"):
        fetch("pad/" + source_name, pad_base + "/src/" + source_name)
    fetch("pad/test.py", pad_base + "/test.py")
    # ONNX 1.17 shape-inference C++ file API does not handle every Unicode Windows path.
    with tempfile.TemporaryDirectory(prefix="facelab-quant-") as temporary:
        source, target = Path(temporary) / "edge.onnx", Path(temporary) / "edge_int8.onnx"
        shutil.copyfile(edge_path, source)
        quantize_dynamic(str(source), str(target), weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gemm"], per_channel=True)
        shutil.copyfile(target, ASSETS / "edgeface_xxs_int8.onnx")

    tests = []
    for label, model, sample, path in (
        ("edgeface_xxs", edge, edge_input, edge_path),
        ("minifasnet_v2", pad_models[0][1], pad_models[0][2], pad_models[0][3]),
        ("minifasnet_v1se", pad_models[1][1], pad_models[1][2], pad_models[1][3]),
    ):
        onnx.checker.check_model(str(path))
        session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        actual = session.run(None, {session.get_inputs()[0].name: sample.numpy()})[0]
        with torch.inference_mode():
            expected = model(sample).numpy()
        np.testing.assert_allclose(actual, expected, rtol=0.002, atol=0.002)
        tests.append({"model": label, "max_absolute_error": float(np.max(np.abs(expected - actual))), "shape": list(actual.shape), "passed": True})
    models = []
    for path in sorted(ASSETS.glob("*.onnx")):
        session = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"])
        shape = [1, 3, 320, 320] if path.name.startswith("scrfd") else list(session.get_inputs()[0].shape)
        sample = np.zeros(shape, np.float32)
        outputs = session.run(None, {session.get_inputs()[0].name: sample})
        assert all(np.isfinite(value).all() for value in outputs)
        models.append({"file": path.name, "bytes": path.stat().st_size, "sha256": hashlib.sha256(path.read_bytes()).hexdigest(), "input": [{"name": x.name, "shape": x.shape, "type": x.type} for x in session.get_inputs()], "outputs": [{"name": x.name, "shape": x.shape} for x in session.get_outputs()], "smoke_output_shapes": [list(x.shape) for x in outputs]})
    result = {"schema": 1, "scope": "Windows CPU export and inference checks; not Android measurements", "torch": torch.__version__, "onnxruntime": ort.__version__, "edge_revision": EDGE_REV, "upstream": SOURCES, "models": models, "conversion_checks": tests, "contracts": {"scrfd": "RGB NCHW (pixel-127.5)/128, top-left letterbox 320 or 640; strides 8/16/32, 2 anchors", "edgeface": "aligned 112x112 RGB NCHW (pixel-127.5)/127.5; L2 normalize 512D output", "minifasnet": (
            "Two-model ensemble, one crop each: 2.7x context crop -> MiniFASNetV2, 4.0x context "
            "crop -> MiniFASNetV1SE; both 80x80 BGR NCHW raw float 0..255, softmax class 1 = live, "
            "ensemble score = mean of the two live probabilities; crop boxes follow upstream "
            "CropImage._get_new_box with clamping into the frame"
        )}}
    MANIFEST.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
    shutil.copyfile(MANIFEST, ASSETS / "manifest.json")
    print(json.dumps(result, ensure_ascii=False, indent=2), flush=True)


if __name__ == "__main__":
    main()
