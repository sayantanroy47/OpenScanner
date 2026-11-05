import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Host timing of the shipped path's extra work per page: lightingInput, the model (1 and 4 threads), relight; and today's pass.
import time, numpy as np, common, fx, light
lib = fx.Lib(light.DLL_SH1); nat = light.NativeLight(lib)
m1 = light.OnnxModel(_s.argv[1], 1); m4 = light.OnnxModel(_s.argv[1], 4)
rng = np.random.default_rng(0)
for (h, w) in [(1600, 1200), (3508, 2480), (4000, 3000)]:
    rgba = np.ascontiguousarray(np.dstack([rng.integers(150, 256, (h, w, 3), dtype=np.uint8), np.full((h, w), 255, np.uint8)]))
    def t(f, n=3):
        ts = []
        for _ in range(n):
            a = time.perf_counter(); f(); ts.append(time.perf_counter() - a)
        return 1000 * min(ts)
    x = nat.input(rgba, 384)
    T = m1(x)
    print(f'{w}x{h}: input {t(lambda: nat.input(rgba, 384)):.0f} ms, model 1 thread {t(lambda: m1(x)):.0f} ms, 4 threads {t(lambda: m4(x)):.0f} ms, '
          f'relight {t(lambda: nat.relight(rgba.copy(), T, 1.0)):.0f} ms (incl. copy), classic pass {t(lambda: lib.op(rgba.copy(), 2, 1.0)):.0f} ms (incl. copy)', flush=True)
