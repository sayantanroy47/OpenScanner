import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# SH1 round 2 (colour casts): prototypes of a relight that lifts luminance by the model's lighting but does not amplify the
# shadow's own tint or its chroma noise, and does not lift paper above the page's paper level (the rim round dark objects).
#   v1: luminance gain, chroma kept at its absolute value (C = RGB - Y unchanged)
#   v2: v1 + chroma restored only where the page is clearly coloured, from a 4-px-block smoothed chroma
#   v3: v2 + luminance never lifted above the paper level P
import numpy as np, cv2, light

W = np.float32([0.299, 0.587, 0.114])


def smoothstep(x, lo, hi):
    t = np.clip((x - lo) / (hi - lo), 0, 1)
    return t * t * (3 - 2 * t)


def block_smooth(a, b=4):
    """Mean over b x b blocks, drawn back up bilinearly (what filters.cpp does with its block grid)."""
    h, w = a.shape[:2]
    hb, wb = max(1, h // b), max(1, w // b)
    small = cv2.resize(a, (wb, hb), interpolation=cv2.INTER_AREA)
    return cv2.resize(small, (w, h), interpolation=cv2.INTER_LINEAR)


def paper_level(Y):
    return float(np.percentile(Y[::4, ::4], 99))


def relight_v(rgb, T, strength=1.0, mode='v3', lo=0.10, hi=0.30, cap=True):
    x = rgb.astype(np.float32)
    Ty = (W[0] * T[0] + W[1] * T[1] + W[2] * T[2])[None].repeat(3, 0)
    Tu = light.upsample(Ty, *rgb.shape[:2])[..., 0]
    Tu = np.clip(np.nan_to_num(Tu, nan=1.0), light.FLOOR, 1)
    g = 1 + (1 / Tu - 1) * np.float32(strength)
    Y = x @ W
    C = x - Y[..., None]
    if mode in ('v3',) and cap:
        P = paper_level(Y)
        g = np.minimum(g, np.maximum(1.0, P / np.maximum(Y, 1.0)))
    out = Y[..., None] * g[..., None] + C
    if mode in ('v2', 'v3'):
        Ys = block_smooth(Y)
        Cs = block_smooth(C)
        sat = np.sqrt((Cs ** 2).sum(-1)) / np.maximum(Ys, 16.0)
        sal = smoothstep(sat, lo, hi)
        out += ((g - 1) * sal)[..., None] * Cs
    return np.clip(out + 0.5, 0, 255).astype(np.uint8)


def look(lib, rgb, fid, mode, model, guard=0.75):
    """The shipped look order with the prototype relight in place of the native one (then today's pass)."""
    import fx
    plan = fx.plan_of(fid, {})
    work = np.ascontiguousarray(np.dstack([rgb, np.full(rgb.shape[:2], 255, np.uint8)]))
    h, w = rgb.shape[:2]
    for s in plan:
        n = s[0]
        if n == 'shadows':
            nc = mode.endswith('nc')
            capped = mode.endswith('cap')
            mode_ = mode[:-2] if nc else mode[:-3] if capped else mode
            if mode != 'cur':
                T = model(light.lighting_input(work[..., :3]))
                if light.has_shadow(T, guard):
                    if mode_ == 'n':
                        light.NativeLight(lib).relight(work, T, s[1])
                    elif mode_ == 'v0':
                        work[..., :3] = light.relight_r1(work[..., :3], T, s[1])
                    elif mode_ in RELIGHTS:
                        work[..., :3] = RELIGHTS[mode_](work[..., :3], T, s[1])
                    else:
                        work[..., :3] = relight_v(work[..., :3], T, s[1], mode_)
            if not nc:
                ran = mode != 'cur' and light.has_shadow(T, guard)
                lib.op(work, 7 if (capped and ran) else fx.OPS['shadows'], s[1])
        elif n == 'unsharp':
            lib.op(work, fx.OPS[n], s[1], s[2])
        elif n == 'gray':
            lib.op(work, fx.OPS[n])
        elif n == 'binarize':
            lib.op(work, fx.OPS[n], fx.window_for(w, h))
        else:
            lib.op(work, fx.OPS[n], s[1])
    return work[..., :3].copy()


def relight_v4(rgb, T, strength=1.0, gcol=1.8, lo=0.10, hi=0.30, cap=True):
    """v4: luminance gain from the model, capped at the paper level (no rim); clearly coloured areas lifted no more than
    gcol (today's floor: 1 / 0.55) with their chroma lifted alike; near-neutral relit areas take the lit paper's chroma
    (the shadow's tint and its chroma noise go)."""
    x = rgb.astype(np.float32)
    Ty = (W[0] * T[0] + W[1] * T[1] + W[2] * T[2])[None].repeat(3, 0)
    Tu = light.upsample(Ty, *rgb.shape[:2])[..., 0]
    Tu = np.clip(np.nan_to_num(Tu, nan=1.0), light.FLOOR, 1)
    g = 1 + (1 / Tu - 1) * np.float32(strength)
    Y = x @ W
    C = x - Y[..., None]
    P = paper_level(Y)
    if cap:
        g = np.minimum(g, np.maximum(1.0, P / np.maximum(Y, 1.0)))
    Ys = block_smooth(Y)
    Cs = block_smooth(C)
    sat = np.sqrt((Cs ** 2).sum(-1)) / np.maximum(Ys, 16.0)
    sal = smoothstep(sat, lo, hi)
    ge = g * (1 - sal) + np.minimum(g, gcol) * sal
    lit = (g < 1.05) & (Y > 0.85 * P)
    Cp = np.median(C[lit][::7], axis=0) if lit.sum() > 1000 else np.zeros(3, np.float32)
    k = smoothstep(ge, 1.1, 1.5) * (1 - sal)
    out = Y[..., None] * ge[..., None] + C * (1 - k[..., None]) + Cp * k[..., None] + ((ge - 1) * sal)[..., None] * Cs
    return np.clip(out + 0.5, 0, 255).astype(np.uint8)


RELIGHTS = {'v4': relight_v4}


def relight_v5(rgb, T, strength=1.0, gchroma=1.8, lo=0.08, hi=0.25):
    """v5: luminance lifted by the model's full gain; chroma lifted no more than today's pass could (gchroma = 1 / 0.55),
    and only from a 4-px-block smoothed chroma, so chroma noise is not amplified; near-neutral relit pixels take the lit
    paper's chroma, so a shadow's tint goes."""
    x = rgb.astype(np.float32)
    Ty = (W[0] * T[0] + W[1] * T[1] + W[2] * T[2])[None].repeat(3, 0)
    Tu = light.upsample(Ty, *rgb.shape[:2])[..., 0]
    Tu = np.clip(np.nan_to_num(Tu, nan=1.0), light.FLOOR, 1)
    g = 1 + (1 / Tu - 1) * np.float32(strength)
    Y = x @ W
    C = x - Y[..., None]
    P = paper_level(Y)
    Ys = block_smooth(Y)
    Cs = block_smooth(C)
    sat = np.sqrt((Cs ** 2).sum(-1)) / np.maximum(Ys, 16.0)
    sal = smoothstep(sat, lo, hi)
    gc = np.minimum(g, gchroma)
    lit = (g < 1.05) & (Ys > 0.85 * P)
    Cp = Cs[lit][::7].mean(0) if lit.sum() > 1000 else np.zeros(3, np.float32)
    k = smoothstep(g, 1.1, 1.5) * (1 - sal)
    chroma = C + (gc - 1)[..., None] * Cs
    out = Y[..., None] * g[..., None] + chroma * (1 - k[..., None]) + Cp * k[..., None]
    return np.clip(out + 0.5, 0, 255).astype(np.uint8)


RELIGHTS['v5'] = relight_v5


def relight_v6(rgb, T, strength=1.0, floor=0.25, core=(1.5, 5.0), gchroma=1.8, lo=0.08, hi=0.25):
    """v6 = v5 + a lift of at most 1 / floor, and the lifted luminance's fine detail cored: wiggles smaller than core[0]
    levels of the original (sensor and JPEG noise) are dropped, edges larger than core[1] (print) are kept, in proportion
    to how much the pixel is lifted."""
    x = rgb.astype(np.float32)
    Ty = (W[0] * T[0] + W[1] * T[1] + W[2] * T[2])[None].repeat(3, 0)
    Tu = light.upsample(Ty, *rgb.shape[:2])[..., 0]
    Tu = np.clip(np.nan_to_num(Tu, nan=1.0), floor, 1)
    g = 1 + (1 / Tu - 1) * np.float32(strength)
    Y = x @ W
    C = x - Y[..., None]
    P = paper_level(Y)
    Ys = block_smooth(Y)
    Cs = block_smooth(C)
    sat = np.sqrt((Cs ** 2).sum(-1)) / np.maximum(Ys, 16.0)
    sal = smoothstep(sat, lo, hi)
    gc = np.minimum(g, gchroma)
    lit = (g < 1.05) & (Ys > 0.85 * P)
    Cp = Cs[lit][::7].mean(0) if lit.sum() > 1000 else np.zeros(3, np.float32)
    k = smoothstep(g, 1.1, 1.5) * (1 - sal)
    hf = Y - Ys
    keep = smoothstep(np.abs(hf), core[0], core[1])
    lift = smoothstep(g, 1.1, 1.6)
    Yc = Ys + hf * (1 - lift + lift * keep)
    chroma = C + (gc - 1)[..., None] * Cs
    out = Yc[..., None] * g[..., None] + chroma * (1 - k[..., None]) + Cp * k[..., None]
    return np.clip(out + 0.5, 0, 255).astype(np.uint8)


RELIGHTS['v6'] = relight_v6
