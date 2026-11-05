"""S4: multiply-adds of a model (conv + linear) and single-thread ORT time on this desktop, against page_corners_v3.
python -I cost.py <onnx> [size]"""
import os, sys, time
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, r"B:/Github Projects/OpenScanner/OpenScanner/tools/train/detector")
import numpy as np
import torch, torch.nn as nn
import onnxruntime as ort


def macs(net, shape):
    total = [0]

    def hook(m, i, o):
        if isinstance(m, nn.Conv2d):
            total[0] += o.numel() * (m.in_channels // m.groups) * m.kernel_size[0] * m.kernel_size[1]
        elif isinstance(m, nn.Linear):
            total[0] += m.in_features * m.out_features
    hs = [m.register_forward_hook(hook) for m in net.modules() if isinstance(m, (nn.Conv2d, nn.Linear))]
    net.eval()
    with torch.no_grad():
        net(torch.zeros(shape))
    for h in hs:
        h.remove()
    return total[0]


def timing(path, size, n=200):
    o = ort.SessionOptions()
    o.intra_op_num_threads = 1
    o.inter_op_num_threads = 1
    s = ort.InferenceSession(path, o, providers=["CPUExecutionProvider"])
    x = np.random.rand(1, 1, size, size).astype(np.float32)
    name = s.get_inputs()[0].name
    for _ in range(20):
        s.run(None, {name: x})
    t = []
    for _ in range(n):
        t0 = time.perf_counter(); s.run(None, {name: x}); t.append(time.perf_counter() - t0)
    return float(np.median(t) * 1000)


if __name__ == "__main__":
    from segmodel import SegNet
    from model import CornerNet
    width = float(sys.argv[3]) if len(sys.argv) > 3 else 1.0
    print("SegNet256 MACs %.1f M" % (macs(SegNet(256, width), (1, 1, 256, 256)) / 1e6))
    print("CornerNet192 MACs %.1f M" % (macs(CornerNet(48), (1, 1, 192, 192)) / 1e6))
    v3 = r"B:/Github Projects/OpenScanner/OpenScanner/engine/imaging/ml/src/main/assets/models/detector/page_corners_v3.onnx"
    print("v3 ms %.2f" % timing(v3, 192))
    print("cand ms %.2f size %d bytes" % (timing(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 256), os.path.getsize(sys.argv[1])))
