"""Assembles the redesign board: board.src.html + kit.css + kit.js + sections/*.html, with today/*.jpg inlined.

    python build.py            -> ../2026-10-redesign-board.html (the published page)
    python build.py --kit      -> preview.html, the kit reference only (for checking the kit)
    python build.py --preview  -> preview.html, every section plus the kit reference
    python build.py --only 03  -> preview-03.html, only sections/03-*.html (each agent checks its own area)
"""
import base64
import glob
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))


def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()


def inline_images(html):
    def sub(m):
        path = os.path.join(HERE, m.group(1))
        if not os.path.exists(path):
            print("missing image:", m.group(1))
            return m.group(0)
        data = base64.b64encode(open(path, "rb").read()).decode()
        return 'src="data:image/jpeg;base64,' + data + '"'
    return re.sub(r'src="(today/[^"]+\.jpg)"', sub, html)


def main():
    mode = sys.argv[1] if len(sys.argv) > 1 else ""
    files = sorted(glob.glob(os.path.join(HERE, "sections", "*.html")))
    only = sys.argv[2] if mode == "--only" and len(sys.argv) > 2 else None
    if only:
        files = [f for f in files if os.path.basename(f).startswith(only + "-")]
    elif mode == "--kit":
        files = [f for f in files if os.path.basename(f).startswith("00-")]
    elif mode != "--preview":
        files = [f for f in files if not os.path.basename(f).startswith("00-")]
    sections = [read(f) for f in files]
    toc = []
    for s in sections:
        m = re.search(r'<section[^>]*id="([^"]+)"[^>]*data-area="([^"]+)"', s)
        if m:
            toc.append('<a href="#%s">%s</a>' % (m.group(1), m.group(2)))
    page = read(os.path.join(HERE, "board.src.html"))
    page = page.replace("/*KIT_CSS*/", read(os.path.join(HERE, "kit.css")))
    page = page.replace("/*KIT_JS*/", read(os.path.join(HERE, "kit.js")))
    page = page.replace("<!--TOC-->", "\n      ".join(toc))
    page = page.replace("<!--SECTIONS-->", "\n".join(sections))
    page = inline_images(page)
    out = os.path.join(HERE, "preview-%s.html" % only) if only else os.path.join(HERE, "preview.html") if mode else os.path.join(HERE, "..", "2026-10-redesign-board.html")
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        f.write(page)
    print(os.path.normpath(out), len(page) // 1024, "KB,", len(sections), "sections")


main()
