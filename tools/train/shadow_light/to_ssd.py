import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Copies the generator's sources to the SSD (the D: drive is a hard disk; random reads starved the generator).
import json, os, numpy as np, cv2, common
SSD = common.SSD
os.makedirs(SSD + '/content', exist_ok=True); os.makedirs(SSD + '/oi', exist_ok=True)
idx = json.load(open(common.DATA + '/content/index.json'))
for r in idx:
    im = cv2.imread(common.DATA + '/content/' + r['name'])
    s = 512 / max(im.shape[:2])
    if s < 1: im = cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    r['name'] = r['name'].replace('.png', '.jpg')
    cv2.imwrite(SSD + '/content/' + r['name'], im, [cv2.IMWRITE_JPEG_QUALITY, 94])
json.dump(idx, open(SSD + '/content/index.json', 'w'))
OI = 'D:/OpenScannerData/detector/sets/openimages_surfaces/'
rows = [json.loads(l) for l in open(OI + 'labels.jsonl', encoding='utf-8')]
rng = np.random.default_rng(5); pick = rng.choice(len(rows), 2500, replace=False)
keep = []
for i in pick:
    im = cv2.imread(OI + rows[i]['file'])
    if im is None: continue
    s = 640 / max(im.shape[:2])
    if s < 1: im = cv2.resize(im, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    n = os.path.basename(rows[i]['file'])
    cv2.imwrite(SSD + '/oi/' + n, im, [cv2.IMWRITE_JPEG_QUALITY, 92]); keep.append(n)
json.dump(keep, open(SSD + '/oi/index.json', 'w'))
print(len(idx), len(keep))
