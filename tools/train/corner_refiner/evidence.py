"""Evidence in the picture that an outline is a page's outline. Everything is read at 640 on the long edge.

Features of a quad (pixels of the 640 still), all higher = more page-like unless noted:
  sup, supmin       share of stations with a step across the side (all, weakest side)
  de, demin         median colour step inside/outside (all sides' mean, weakest side)
  chi, chimin       chi-square distance between inner and outer ribbons' histograms (Tropin et al.)
  pol               how much all the outline's steps agree in polarity
  inmar             how alike the four inner ribbons are (a page's margin is one paper)
  axis              share of the gradient energy inside the rectified outline that lies along its axes
  foc               how plausible the focal length the corners imply is
  logarea, border   the outline's share of the frame; how many corners sit on the picture's border
"""
import numpy as np
import cv2

N = 32
NAMES = ["sup", "supmin", "de", "demin", "chi", "chimin", "pol", "inmar", "axis", "foc", "logarea", "border"]


class Pic:
    def __init__(self, img, gray_only=False):
        """img: BGR at 640, or a grey one (then the colour reads are luma alone)."""
        self.H, self.W = img.shape[:2]
        if img.ndim == 2:
            f = img.astype(np.float32) * 100 / 255
            lab = np.stack([f, np.zeros_like(f), np.zeros_like(f)], -1)
        else:
            lab = cv2.cvtColor(img.astype(np.float32) / 255, cv2.COLOR_BGR2Lab)
        self.lab = cv2.GaussianBlur(lab, (0, 0), 1.2)
        g = self.lab[..., 0]
        self.gx = cv2.Sobel(g, cv2.CV_32F, 1, 0, ksize=3)
        self.gy = cv2.Sobel(g, cv2.CV_32F, 0, 1, ksize=3)

    def read(self, x, y):
        return cv2.remap(self.lab, x.astype(np.float32), y.astype(np.float32), cv2.INTER_LINEAR, borderMode=cv2.BORDER_REPLICATE)


def hist(v, bins=12):
    """Joint-less histograms of L, a, b strung together; v is ...x3 Lab."""
    v = v.reshape(-1, 3)
    out = []
    for c, (lo, hi) in enumerate(((0, 100), (-60, 60), (-60, 60))):
        h, _ = np.histogram(v[:, c], bins=bins, range=(lo, hi))
        out.append(h)
    h = np.concatenate(out).astype(np.float64)
    return h / max(1.0, h.sum())


def focal_plausible(P, W, H):
    """Zhang-He focal from the corners, relative to the picture's long edge. 1 for a phone's 0.7-1.5; falls away outside."""
    cx, cy = W / 2, H / 2
    m = [np.array([p[0] - cx, p[1] - cy, 1.0]) for p in (P[0], P[1], P[3], P[2])]
    m1, m2, m3, m4 = m
    k2d = np.dot(np.cross(m2, m4), m3); k3d = np.dot(np.cross(m3, m4), m2)
    if abs(k2d) < 1e-9 or abs(k3d) < 1e-9:
        return 0.5
    k2 = np.dot(np.cross(m1, m4), m3) / k2d
    k3 = np.dot(np.cross(m1, m4), m2) / k3d
    if abs(k2 - 1) < 0.02 and abs(k3 - 1) < 0.02:
        return 0.5     # near fronto-parallel: the corners do not say
    n2 = k2 * m2 - m1; n3 = k3 * m3 - m1
    den = n2[2] * n3[2]
    if abs(den) < 1e-9:
        return 0.5
    f2 = -(n2[0] * n3[0] + n2[1] * n3[1]) / den
    if f2 <= 0:
        return 0.0
    r = np.sqrt(f2) / max(W, H)
    return float(np.exp(-max(0.0, abs(np.log(r / 1.0)) - 0.4)))


def axis_energy(pic, P):
    """Rectify to 160 on the long side; the share of gradient energy within 4 degrees of the outline's axes."""
    L = np.linalg.norm(np.roll(P, -1, axis=0) - P, axis=1)
    w, h = (L[0] + L[2]) / 2, (L[1] + L[3]) / 2
    sc = 160 / max(w, h, 1)
    ow, oh = max(16, int(w * sc)), max(16, int(h * sc))
    M = cv2.getPerspectiveTransform(P.astype(np.float32), np.float32([[0, 0], [ow, 0], [ow, oh], [0, oh]]))
    r = cv2.warpPerspective(pic.lab[..., 0], M, (ow, oh), flags=cv2.INTER_LINEAR)
    m = 4
    gx = cv2.Sobel(r, cv2.CV_32F, 1, 0, ksize=3)[m:-m, m:-m]
    gy = cv2.Sobel(r, cv2.CV_32F, 0, 1, ksize=3)[m:-m, m:-m]
    e = gx ** 2 + gy ** 2
    tot = e.sum() + 1e-6
    a = np.abs(np.degrees(np.arctan2(gy, gx))) % 90
    a = np.minimum(a, 90 - a)
    return float(e[a < 4].sum() / tot)


def features(pic, P):
    W, H = pic.W, pic.H
    P = np.asarray(P, np.float64)
    c = P.mean(0)
    sup, de, chi, signs, inner = [], [], [], [], []
    t = 0.08 + 0.84 * (np.arange(N) + 0.5) / N
    dep = np.array([3.0, 6.0, 9.0, 12.0])
    for i in range(4):
        a, b = P[i], P[(i + 1) % 4]
        d = b - a
        L = np.linalg.norm(d)
        if L < 10:
            return None
        n = np.array([-d[1], d[0]]) / L
        if np.dot(c - (a + b) / 2, n) < 0:
            n = -n
        base = a[None] + t[:, None] * d
        ix = base[:, 0, None] + n[0] * dep[None]; iy = base[:, 1, None] + n[1] * dep[None]
        ox = base[:, 0, None] - n[0] * dep[None]; oy = base[:, 1, None] - n[1] * dep[None]
        vi = pic.read(ix, iy); vo = pic.read(ox, oy)
        within = (base[:, 0] > 2) & (base[:, 0] < W - 3) & (base[:, 1] > 2) & (base[:, 1] < H - 3)
        near_i = vi[:, :2].mean(1); near_o = vo[:, :2].mean(1)
        dv = near_i - near_o
        dE = np.linalg.norm(dv, axis=1)
        sup.append(float(((dE >= 6) & within).mean()))
        de.append(float(np.median(dE[within])) if within.any() else 0.0)
        signs.append(np.sign(dv[within, 0]))
        hi, ho = hist(vi), hist(vo)
        chi.append(float(0.5 * np.sum((hi - ho) ** 2 / (hi + ho + 1e-9))))
        inner.append(vi.reshape(-1, 3).mean(0))
    s = np.concatenate(signs) if signs else np.zeros(1)
    pol = float(abs(s.mean())) if len(s) else 0.0
    inner = np.array(inner)
    inmar = float(np.exp(-np.linalg.norm(inner - inner.mean(0), axis=1).max() / 12))
    area = abs(np.dot(P[:, 0], np.roll(P[:, 1], -1)) - np.dot(P[:, 1], np.roll(P[:, 0], -1))) / 2 / (W * H)
    border = float(np.sum((P[:, 0] < 0.01 * W) | (P[:, 0] > 0.99 * W) | (P[:, 1] < 0.01 * H) | (P[:, 1] > 0.99 * H)))
    return [float(np.mean(sup)), min(sup), float(np.mean(de)), min(de), float(np.mean(chi)), min(chi), pol, inmar,
            axis_energy(pic, P), focal_plausible(P, W, H), float(np.log(max(area, 1e-3))), border]
