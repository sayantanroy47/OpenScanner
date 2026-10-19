# SPDX-License-Identifier: AGPL-3.0-or-later
"""
Builds the language-pack catalogue's data from PaddlePaddle's own ONNX repositories (M1 1.9-04).

For every recognition model the app offers as a pack this resolves the repository's current commit, downloads the model
and its `inference.yml` *at that commit*, and writes their sizes and SHA-256 hashes. The app pins the commit in the URL,
so a later change to the repository's `main` cannot change what a pack contains, and the hash is checked on the phone
before a file is used.

The output is printed as Kotlin for `PackCatalogue.kt`; reviewing the diff of that file is how a pack is approved.

    python tools/ocr/fetch_pack_catalogue.py
"""
import hashlib
import json
import urllib.request

REPOS = [
    # pack id, repository, languages the model reads
    ("cyrillic", "cyrillic_PP-OCRv5_mobile_rec_onnx"),
    ("greek", "el_PP-OCRv5_mobile_rec_onnx"),
    ("arabic", "arabic_PP-OCRv5_mobile_rec_onnx"),
    ("devanagari", "devanagari_PP-OCRv5_mobile_rec_onnx"),
    ("tamil", "ta_PP-OCRv5_mobile_rec_onnx"),
    ("telugu", "te_PP-OCRv5_mobile_rec_onnx"),
    ("thai", "th_PP-OCRv5_mobile_rec_onnx"),
    ("korean", "korean_PP-OCRv5_mobile_rec_onnx"),
    ("chinese", "PP-OCRv5_mobile_rec_onnx"),
]


def get(url):
    with urllib.request.urlopen(url) as response:
        return response.read()


def main():
    for pack, repo in REPOS:
        info = json.loads(get(f"https://huggingface.co/api/models/PaddlePaddle/{repo}"))
        commit = info["sha"]
        print(f"// {pack}: PaddlePaddle/{repo} @ {commit}")
        for name in ("inference.onnx", "inference.yml"):
            data = get(f"https://huggingface.co/PaddlePaddle/{repo}/resolve/{commit}/{name}")
            print(f'//   {name}: {len(data)} bytes, sha256 {hashlib.sha256(data).hexdigest()}')


if __name__ == "__main__":
    main()
