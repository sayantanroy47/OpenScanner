# SPDX-License-Identifier: AGPL-3.0-or-later
"""
Writes a PaddleOCR recognition model's character dictionary as a plain text file, one character per line.

The official ONNX repositories keep the dictionary inside `inference.yml` (`PostProcess.character_dict`). The app reads
a text file instead of parsing YAML on a phone: a line is a character, and the blank of the CTC decoder (index 0) and the
trailing space are added by the decoder, as PaddleOCR's own `CTCLabelDecode` does.

    python tools/ocr/extract_dict.py <inference.yml> <out.txt>
"""
import sys

import yaml

source, target = sys.argv[1], sys.argv[2]
with open(source, encoding="utf-8") as f:
    config = yaml.safe_load(f)
characters = config["PostProcess"]["character_dict"]
with open(target, "w", encoding="utf-8", newline="\n") as f:
    for character in characters:
        if "\n" in character or character == "":
            raise SystemExit(f"Unwritable character in the dictionary: {character!r}")
        f.write(character + "\n")
print(f"{len(characters)} characters")
