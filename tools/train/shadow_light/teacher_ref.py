import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Reference only: DocShadow (SD7K weights, MIT, 118 MB ONNX) on a few real shadowed pages at about 1 MP, CPU, timed.
import time, numpy as np, cv2, onnxruntime as ort, common, labels
o = ort.SessionOptions(); o.intra_op_num_threads = 4
s = ort.InferenceSession(common.TEACHER, o, providers=['CPUExecutionProvider'])
want = _s.argv[1].split(',')
data = {k: r for k, l, r in labels.load_set() if k in want}
for k in want:
    rgb = data[k]; sc = (1.0e6 / (rgb.shape[0] * rgb.shape[1])) ** 0.5
    im = cv2.resize(rgb, (int(rgb.shape[1] * sc) // 16 * 16, int(rgb.shape[0] * sc) // 16 * 16), interpolation=cv2.INTER_AREA)
    t = time.time(); y = s.run(None, {'image': (im.astype(np.float32) / 255).transpose(2, 0, 1)[None]})[0][0]
    dt = time.time() - t
    out = np.clip(y.transpose(1, 2, 0) * 255, 0, 255).astype(np.uint8)
    cv2.imwrite(f'teacher_{k}.jpg', np.hstack([im, out])[..., ::-1], [cv2.IMWRITE_JPEG_QUALITY, 85])
    print(k, im.shape, f'{dt:.1f}s', flush=True)
