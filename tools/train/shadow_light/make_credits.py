import sys as _s, os as _o; _s.path.insert(0, _o.path.dirname(_o.path.abspath(__file__)))
# Writes shadow_light_v1.credits.tsv: the page photographs the generator drew content from (per set, with the set's licence
# from page_mask_v1.credits.tsv) and each Open Images photograph used as a picture inside a page (CC BY 2.0, one line each).
# Usage: make_credits.py <page_mask_v1.credits.tsv> <out.tsv>
import json, re, collections, common

src, out = _s.argv[1], _s.argv[2]
sets = {}
for line in open(src, encoding='utf-8'):
    if line.startswith('#') or not line.strip():
        continue
    c = line.rstrip('\n').split('\t')
    sets[c[0]] = c
idx = json.load(open(common.SSD + '/content/index.json'))
dark = set(json.load(open(common.SSD + '/content/dark.json')))
used = [r for r in idx if int(r['name'][1:6]) % 20 != 0 and
        (r['flat'] >= 0.85 or (0.6 <= r['flat'] < 0.85 and r['paper'] < 0.75) or r['name'] in dark)]
count = collections.Counter(r['set'] for r in used)
oi = json.load(open(common.SSD + '/oi/index.json'))
labels = {}
for line in open('D:/OpenScannerData/detector/sets/openimages_surfaces/labels.jsonl', encoding='utf-8'):
    j = json.loads(line)
    labels[_o.path.basename(j['file'])] = j['attribution']
with open(out, 'w', encoding='utf-8', newline='\n') as f:
    f.write('# Pictures used to train shadow_light_v1 (SH1, 2026-11-05; tools/train/shadow_light/). Columns: set, licence, count,\n')
    f.write('# attribution, link. Page photographs (warped by their labelled corners, the light evened out) were the clean pages that\n')
    f.write('# synthetic shadows were drawn over; one line per set. The Open Images photographs were pasted into pages as pictures;\n')
    f.write('# one line each. No photograph of the evaluation set (audit3 S6 labels) was used.\n')
    for name in sorted(count):
        c = sets[name]
        f.write('\t'.join([name, c[1], str(count[name])] + c[3:]) + '\n')
    for n in oi:
        a = labels[n]
        m = re.search(r'\((https?://[^)]+)\)', a)
        f.write('\t'.join(['openimages_surfaces', 'CC-BY-2.0', '1', a if a.endswith('resized') else a + ', resized', m.group(1) if m else '']) + '\n')
print(sum(count.values()), 'pages from', len(count), 'sets;', len(oi), 'Open Images photographs')
