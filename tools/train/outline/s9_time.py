"""S9: single-thread ONNX Runtime time per run of two page-corner models, interleaved (args: a.onnx b.onnx)."""
import sys, time
import numpy as np, onnxruntime as ort
so = ort.SessionOptions(); so.intra_op_num_threads = 1; so.inter_op_num_threads = 1
s = [ort.InferenceSession(p, so) for p in sys.argv[1:3]]
x = np.random.default_rng(0).uniform(-1, 1, (1, 1, 192, 192)).astype(np.float32)
for m in s:
    for _ in range(20): m.run(None, {"luma": x})
t = [[], []]
for _ in range(300):
    for i, m in enumerate(s):
        t0 = time.perf_counter(); m.run(None, {"luma": x}); t[i].append((time.perf_counter() - t0) * 1000)
for p, v in zip(sys.argv[1:3], t):
    print(f"{p.rsplit('/', 1)[-1]}: median {np.median(v):.2f} ms, p90 {np.percentile(v, 90):.2f} ms")
