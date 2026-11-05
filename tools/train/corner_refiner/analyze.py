"""Where the remaining tilt comes from: buckets by the detector's corner error, and a sheet of the worst pages.
python analyze.py results/base.json VARIANT [--sheet out.jpg]"""
import os, sys, json
import numpy as np
import cv2
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import s1lib


def main():
    res = json.load(open(sys.argv[1]))["rows"]
    v = sys.argv[2]
    by = {s["id"]: s for s in s1lib.samples()}
    for st in "ms":
        rows = [r for r in res if r["set"] == st and v in r]
        det = np.array([r["det"]["corner"] for r in rows]) if "det" in rows[0] else None
        c = np.array([r[v]["corner"] for r in rows])
        t = np.array([r[v]["tilt"] for r in rows])
        print(f"== {st} {v}: n={len(rows)}")
        for lo, hi in [(0, 1), (1, 2), (2, 4), (4, 8), (8, 1000)]:
            m = (c >= lo) & (c < hi)
            print(f"  final corner err {lo}-{hi}% of diag: {m.mean()*100:5.1f}% of pages | their tilt>2: {np.mean(t[m]>2)*100 if m.any() else 0:5.1f}% | share of all >2deg pages: {np.sum(t[m]>2)/max(1,np.sum(t>2))*100:5.1f}%")
    if "--sheet" in sys.argv:
        out = sys.argv[sys.argv.index("--sheet") + 1]
        rows = [r for r in res if v in r]
        rows.sort(key=lambda r: -r[v]["tilt"])
        pick = rows[:40:2] + rows[200:240:2]
        tiles = []
        for r in pick:
            s = by[r["id"]]
            img, fw, fh = s1lib.still(s)
            img = cv2.cvtColor(img, cv2.COLOR_GRAY2BGR)
            h, w = img.shape[:2]
            for q, col in [(s["gt"], (0, 200, 0)), (np.array(r["det"]["q"]) if "det" in r else None, (0, 0, 255)), (np.array(r[v]["q"]), (255, 0, 0))]:
                if q is None:
                    continue
                cv2.polylines(img, [np.int32(q * [w, h])], True, col, 2)
            sc = 480 / max(w, h)
            img = cv2.resize(img, (int(w * sc), int(h * sc)))
            img = np.ascontiguousarray(img)
            cv2.putText(img, f"{r['id'][:22]} t={r[v]['tilt']:.1f} c={r[v]['corner']:.1f}", (5, 20), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 255, 255), 1)
            tile = np.zeros((480, 480, 3), np.uint8)
            tile[:img.shape[0], :img.shape[1]] = img
            tiles.append(tile)
        while len(tiles) % 8:
            tiles.append(np.zeros_like(tiles[0]))
        grid = np.vstack([np.hstack(tiles[i:i + 8]) for i in range(0, len(tiles), 8)])
        cv2.imwrite(out, grid, [cv2.IMWRITE_JPEG_QUALITY, 80])


if __name__ == "__main__":
    main()
