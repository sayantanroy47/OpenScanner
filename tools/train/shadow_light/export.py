import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Exports a LightNet checkpoint to ONNX (input "page" [1,3,384,384] 0-1 RGB, output "lighting" [1,3,384,384]), checks it
# against PyTorch, times it on the CPU and prints its SHA-256. Usage: export.py <ckpt.pt> <out.onnx> [alpha]
# alpha < 1 damps the lighting's colour inside the graph: T'_c = Ty * (T_c / Ty) ** alpha, Ty = 0.299 R + 0.587 G + 0.114 B.
import hashlib, time, numpy as np, torch, onnx, onnxruntime as ort
from net import LightNet

ck, out = _s.argv[1], _s.argv[2]
alpha = float(_s.argv[3]) if len(_s.argv) > 3 else 1.0
net = LightNet().eval()
net.load_state_dict(torch.load(ck, map_location='cpu', weights_only=True))


class Damped(torch.nn.Module):
    def __init__(self, net, alpha):
        super().__init__()
        self.net, self.alpha = net, alpha

    def forward(self, x):
        t = self.net(x)
        if self.alpha >= 1:
            return t
        ty = 0.299 * t[:, 0:1] + 0.587 * t[:, 1:2] + 0.114 * t[:, 2:3]
        if self.alpha <= 0:
            return ty.expand(-1, 3, -1, -1)
        return ty * (t / ty.clamp_min(1e-4)) ** self.alpha


m = Damped(net, alpha).eval()
x = torch.rand(1, 3, 384, 384)
torch.onnx.export(m, x, out, input_names=['page'], output_names=['lighting'], opset_version=17, do_constant_folding=True)
onnx.checker.check_model(onnx.load(out))
with torch.no_grad():
    ref = m(x).numpy()
for th in (1, 4):
    o = ort.SessionOptions(); o.intra_op_num_threads = th
    s = ort.InferenceSession(out, o, providers=['CPUExecutionProvider'])
    y = s.run(None, {'page': x.numpy()})[0]
    ts = []
    for _ in range(8):
        t = time.perf_counter(); s.run(None, {'page': x.numpy()}); ts.append(time.perf_counter() - t)
    print(f'threads {th}: median {1000 * np.median(ts[2:]):.0f} ms, max |onnx - torch| {np.abs(y - ref).max():.2e}')
print('size', _o.path.getsize(out), 'sha256', hashlib.sha256(open(out, 'rb').read()).hexdigest())
