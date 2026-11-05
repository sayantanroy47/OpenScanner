import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Builds the content cache for the synthetic shadow generator: real document pages from the detector sets (all CC BY 4.0,
# PD or MIT, the page_mask_v1 credits), warped by their labelled corners, 640 px on the long side, with a flatness score.
# The S6 test pages (labels.py) and the D2 Mendeley photos are left out.
import json, os, numpy as np, cv2, multiprocessing as mp, common, labels
ROOT = 'D:/OpenScannerData/detector/sets/'
OUT = common.DATA + '/content'
SETS = ['mendeley_corners', 'smartdoc15_ch1', 'roboflow__brilliantflux__document-corners',
        'roboflow__cloudstar08-yandex-ru__document-segmentation-33gd3', 'roboflow__freddiews__filtered-document-segmentation',
        'roboflow__freddiews__document-segmentation-tzzh7', 'roboflow__test-hdicn__document-segmentation-h7g6p',
        'roboflow__tirs-workspace__document-segmentation-ys3ma', 'roboflow__yihengs-workspace-ettog__a4-paper-eji08',
        'roboflow__myworkspace-cvgyw__segrec', 'roboflow__askes__documents-p1pbb', 'roboflow__text-detection-i5yiz__full-page-segmentation',
        'roboflow__jasonlin-2wq8t__document-y3nmn', 'roboflow__indra-dt1vq__is-test1-w504r-2kpgu', 'cord']


def excluded():
    idx = json.load(open(os.path.join(common.S6, 'pool', 'index.json')))
    ex = set()
    for i in labels.DOC + labels.COLOUR + labels.RECEIPT + labels.CARD:
        ex.add((idx[i]['set'], idx[i]['file']))
    for n in labels.EXTRA:
        ex.add(('mendeley_corners', 'images/' + n))
    return ex


def score(rgb):
    y = rgb.astype(np.float32) @ np.float32([.299, .587, .114])
    k = max(9, min(y.shape) // 25) | 1
    bg = cv2.GaussianBlur(cv2.erode(cv2.dilate(y, np.ones((k, k))), np.ones((k, k))), (0, 0), k / 2)
    paper = (y > 0.85 * bg) & (bg > 60)
    f = paper.mean()
    if paper.sum() < 100:
        return f, 0.0, bg
    # remove a smooth quadratic trend (a lighting gradient is fine, it is divided out below)
    h, w = y.shape
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    xx /= w; yy /= h
    A = np.stack([np.ones_like(xx), xx, yy, xx * xx, yy * yy, xx * yy], -1)
    sel = paper[::4, ::4]
    coef, *_ = np.linalg.lstsq(A[::4, ::4][sel], np.log(bg[::4, ::4][sel] + 1), rcond=None)
    trend = np.exp(A @ coef) - 1
    rel = bg / np.maximum(trend, 1)
    s = np.percentile(rel[paper], 5) / max(1e-3, np.percentile(rel[paper], 95))
    return f, float(s), trend


def job(a):
    i, sset, e = a
    img = cv2.imread(ROOT + sset + '/' + e['file'])
    if img is None:
        return None
    h, w = img.shape[:2]
    c = np.array(e['corners'], np.float32).reshape(4, 2) * np.float32([w, h])
    page = labels.warp(img, c)
    if min(page.shape[:2]) < 200:
        return None
    s = 640 / max(page.shape[:2])
    page = cv2.resize(page, None, fx=s, fy=s, interpolation=cv2.INTER_AREA if s < 1 else cv2.INTER_CUBIC)
    rgb = page[..., ::-1]
    f, sc, trend = score(rgb)
    flat = rgb
    if f > 0.3 and np.ndim(trend) == 2:
        tn = trend / np.percentile(trend, 98)
        flat = np.clip(rgb.astype(np.float32) / np.clip(tn, 0.4, 1)[..., None], 0, 255).astype(np.uint8)
    name = f'c{i:05d}.png'
    cv2.imwrite(OUT + '/' + name, flat[..., ::-1])
    return dict(name=name, set=sset, file=e['file'], paper=round(float(f), 3), flat=round(sc, 3))


if __name__ == '__main__':
    os.makedirs(OUT, exist_ok=True)
    ex = excluded()
    jobs = []
    for sset in SETS:
        rows = [json.loads(l) for l in open(ROOT + sset + '/labels.jsonl')]
        rows = [r for r in rows if r.get('present') and r.get('corners') and (sset, r['file']) not in ex]
        if sset == 'smartdoc15_ch1':
            rows = rows[::12]
        for r in rows:
            jobs.append((len(jobs), sset, r))
    print(len(jobs), 'pages', flush=True)
    with mp.Pool(7) as p:
        res = [r for r in p.imap(job, jobs, chunksize=8) if r]
    json.dump(res, open(OUT + '/index.json', 'w'))
    fl = np.array([r['flat'] for r in res]); pa = np.array([r['paper'] for r in res])
    print(len(res), 'kept; flat>0.85:', (fl > 0.85).sum(), 'paper>0.5:', (pa > 0.5).sum())
