import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Python mirror of the native lighting ops (filters.cpp lightingInput / relight) and the model runners.
import ctypes, numpy as np, cv2, common, fx

DLL_SH1 = _o.environ.get('SH1_DLL') or _o.path.join(_o.path.dirname(_o.path.abspath(__file__)), 'filters_sh1.dll')


class HostArray(ctypes.Structure):
    _fields_ = [('data', ctypes.c_void_p), ('len', ctypes.c_int32)]


class NativeLight:
    """filters.cpp nativeLighting through the host DLL: op 0 lightingInput, op 1 relight."""
    def __init__(self, lib):
        self.fn = lib.dll.Java_app_openscanner_engine_imaging_filters_NativeFilters_nativeLighting
        self.fn.restype = ctypes.c_int32
        self.fn.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p, ctypes.c_int32, ctypes.c_void_p, ctypes.c_int32, ctypes.c_float]
        self.env = ctypes.create_string_buffer(8)

    def _call(self, rgba, op, arr, size, strength):
        h, w = rgba.shape[:2]
        bm = fx.HostBitmap(rgba.ctypes.data, w, h, w * 4)
        ha = HostArray(arr.ctypes.data, arr.size)
        st = self.fn(self.env, None, ctypes.byref(bm), op, ctypes.byref(ha), size, strength)
        if st != 0:
            raise RuntimeError(f'nativeLighting {op} status {st}')

    def input(self, rgba, size):
        arr = np.zeros(3 * size * size, np.float32)
        self._call(rgba, 0, arr, size, 0.0)
        return arr.reshape(3, size, size)

    def relight(self, rgba, T, strength):
        arr = np.ascontiguousarray(T, np.float32).ravel()
        self._call(rgba, 1, arr, T.shape[1], strength)

SIZE = 384
FLOOR = 0.25  # the deepest lighting the lift follows: at most 4x (round 2; round 1 was 0.1)


def lighting_input(rgb, size=SIZE):
    """Mean of each cell of the page squashed to size x size; float32 CHW in 0..1 (filters.cpp lightingInput)."""
    h, w = rgb.shape[:2]
    ys = [(ly * h // size, max(ly * h // size + 1, (ly + 1) * h // size)) for ly in range(size)]
    xs = [(lx * w // size, max(lx * w // size + 1, (lx + 1) * w // size)) for lx in range(size)]
    a = rgb.astype(np.float64)
    if h >= size and w >= size:
        # integral image: the exact cell sums
        ii = np.zeros((h + 1, w + 1, 3)); ii[1:, 1:] = a.cumsum(0).cumsum(1)
        y0 = np.array([y[0] for y in ys]); y1 = np.array([y[1] for y in ys])
        x0 = np.array([x[0] for x in xs]); x1 = np.array([x[1] for x in xs])
        s = ii[y1][:, x1] - ii[y0][:, x1] - ii[y1][:, x0] + ii[y0][:, x0]
        n = ((y1 - y0)[:, None] * (x1 - x0)[None, :])[..., None]
        out = (s.astype(np.float32) / (n.astype(np.float32) * np.float32(255)))
        return out.transpose(2, 0, 1).copy()
    else:
        out = np.zeros((size, size, 3))
        for i, (a0, a1) in enumerate(ys):
            for j, (b0, b1) in enumerate(xs):
                out[i, j] = a[a0:a1, b0:b1].reshape(-1, 3).mean(0)
    return (out / 255).astype(np.float32).transpose(2, 0, 1).copy()


def upsample(T, h, w):
    """T (3, S, S) -> (h, w, 3), bilinear with pixel centres aligned and edges clamped (filters.cpp relight)."""
    S = T.shape[1]
    fy = (np.arange(h, dtype=np.float32) + 0.5) * S / h - 0.5
    fx_ = (np.arange(w, dtype=np.float32) + 0.5) * S / w - 0.5
    y0 = np.clip(np.floor(fy).astype(int), 0, S - 1); y1 = np.minimum(y0 + 1, S - 1); wy = np.clip(fy - y0, 0, 1)
    x0 = np.clip(np.floor(fx_).astype(int), 0, S - 1); x1 = np.minimum(x0 + 1, S - 1); wx = np.clip(fx_ - x0, 0, 1)
    t = T.transpose(1, 2, 0).astype(np.float32)
    rows = t[y0] * (1 - wy)[:, None, None] + t[y1] * wy[:, None, None]  # vertical first, as filters.cpp
    return rows[:, x0] * (1 - wx)[None, :, None] + rows[:, x1] * wx[None, :, None]


def relight(rgb, T, strength=1.0, floor=None):
    """filters.cpp relight (round 2), operation for operation: relight_mirror.py. (Round 1's per-channel division is
    relight_r1 below, kept for the measurements in SH1.md.)"""
    import relight_mirror
    return relight_mirror.relight(rgb, T, strength)


def relight_r1(rgb, T, strength=1.0, floor=0.1):
    Tu = upsample(T, *rgb.shape[:2])
    Tu = np.where(np.isnan(Tu), 1, np.clip(Tu, floor, 1)).astype(np.float32)
    gain = 1 + (1 / Tu - 1) * np.float32(strength)
    return np.clip(rgb.astype(np.float32) * gain + 0.5, 0, 255).astype(np.uint8)


class TorchModel:
    def __init__(self, path):
        import torch
        from net import LightNet
        self.torch = torch
        self.m = LightNet().cuda().eval()
        self.m.load_state_dict(torch.load(path, map_location='cuda', weights_only=True))

    def __call__(self, x):
        with self.torch.no_grad():
            return self.m(self.torch.from_numpy(x)[None].cuda())[0].float().cpu().numpy()


class OnnxModel:
    def __init__(self, path, threads=1):
        import onnxruntime as ort
        o = ort.SessionOptions(); o.intra_op_num_threads = threads
        self.s = ort.InferenceSession(path, o, providers=['CPUExecutionProvider'])
        self.inp = self.s.get_inputs()[0].name

    def __call__(self, x):
        return self.s.run(None, {self.inp: x[None]})[0][0]


class Chroma:
    """Damps the lighting map's colour: T'_c = Ty * (T_c / Ty) ** alpha (alpha 0: one gain for all channels, 1: as answered)."""
    def __init__(self, model, alpha):
        self.model, self.alpha = model, alpha

    def __call__(self, x):
        T = self.model(x)
        ty = 0.299 * T[0] + 0.587 * T[1] + 0.114 * T[2]
        return (ty[None] * (T / np.maximum(ty[None], 1e-4)) ** self.alpha).astype(np.float32)


def load_model(spec):
    """'<path>' or '<path>@<alpha>'."""
    path, _, a = spec.partition('@')
    m = OnnxModel(path) if path.endswith('.onnx') else TorchModel(path)
    return Chroma(m, float(a)) if a else m


# ---------------------------------------------------------------- looks with a pluggable shadow step
LOOK_STEPS = {k: v for k, v in fx.PLANS_CUR.items()}


CAPPED = True  # round 2: the classic pass after a relight is capped at the paper (op 7)
GUARD = None  # when set: a map whose 2nd-percentile luminance is at least this has no shadow, and relight is skipped


def low_light(T):
    """The 2nd-percentile luminance of a lighting map, as MlShadowLight computes it (sorted, index floor(0.02 * (n - 1)))."""
    ty = (np.float32(0.299) * T[0] + np.float32(0.587) * T[1] + np.float32(0.114) * T[2]).astype(np.float32).ravel()
    return float(np.sort(ty)[int(0.02 * (ty.size - 1))])


def has_shadow(T, guard):
    return guard is None or low_light(T) < guard


def look(lib, rgb, fid, shadow='cur', model=None, strength_override=None, out_T=None, native=None):
    """The look's native steps; its Shadows step is 'cur' (today's pass), 'none', 'learn' (relight by the model's lighting of the
    picture as it is at that step, as the app does) or 'learn+cur'."""
    plan = fx.plan_of(fid, {})
    work = np.ascontiguousarray(np.dstack([rgb, np.full(rgb.shape[:2], 255, np.uint8)]))
    h, w = rgb.shape[:2]
    for s in plan:
        n = s[0]
        if n == 'shadows':
            st = s[1] if strength_override is None else strength_override
            relit = False
            if shadow in ('learn', 'learn+cur'):
                if native is not None:
                    T = model(native.input(work, SIZE))
                    if has_shadow(T, GUARD):
                        native.relight(work, T, st)
                        relit = True
                else:
                    T = model(lighting_input(work[..., :3]))
                    if has_shadow(T, GUARD):
                        work[..., :3] = relight(work[..., :3], T, st)
                        relit = True
                if out_T is not None:
                    out_T.append(T)
            if shadow in ('cur', 'learn+cur'):
                # after a relight the classic pass lifts nothing above the paper (filters.cpp op 7, SH1 round 2)
                lib.op(work, 7 if (relit and CAPPED) else fx.OPS['shadows'], st)
        elif n == 'binarize':
            lib.op(work, fx.OPS[n], fx.window_for(w, h))
        elif n == 'unsharp':
            lib.op(work, fx.OPS[n], s[1], s[2])
        elif n == 'gray':
            lib.op(work, fx.OPS[n])
        else:
            lib.op(work, fx.OPS[n], s[1])
    return work[..., :3].copy()
