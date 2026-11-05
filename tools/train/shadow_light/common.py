# SPDX-License-Identifier: AGPL-3.0-or-later
# Shared paths for shadow_light_v1 (audit3 SH1, 2026-11-05): the learned lighting the colour looks divide out first.
#
# How the shipped model was made, in order (Python: D:/OpenScannerData/detector/.venv, run with -I):
#   prep_content.py   real page photographs from the detector sets, warped by their corners, light evened out (content cache)
#   to_ssd.py         the content and 2,500 Open Images surface photographs copied to an SSD
#   pregen.py         20,000 synthetic shadowed pages (ids 0..19999), then 8,000 hard negatives (ids 20000.., 'hard')
#   train.py          r3: 16 epochs from scratch; r5: 12 epochs from r3 on all 28,000, asymmetric loss (ASYM = 1)
#   export.py         r5 -> ONNX with alpha 0 (one luminance gain for all channels), the shipped file
#   evalset.py, eval_synth.py, eval_real.py, sheet.py   the measurements in audit3/SH1.md and the owner's contact sheet
#   make_fixtures.py, make_credits.py                   the host-test fixtures and shadow_light_v1.credits.tsv
# The paths below are this workstation's; the evaluation reuses audit3/S6-work (the host build of filters.cpp and its
# Python port, fx.py / synth.py / labels.py / autonew.py) and audit3/B13b-work's DLL.
import sys, os
HERE = os.path.dirname(os.path.abspath(__file__))
AUDIT = os.path.dirname(HERE)
S6 = os.path.join(AUDIT, 'S6-work')
sys.path.insert(0, S6)
DLL_CUR = os.path.join(AUDIT, 'B13b-work', 'new', 'filters_new.dll')   # = worktree filters.cpp today
DATA = 'D:/OpenScannerData/sh1'
TEACHER = DATA + '/dl/docshadow_sd7k.onnx'
SSD = 'C:/Users/Sayantan/AppData/Local/Temp/claude/897d52be0e7c8109/6ca13265-d071-4bcc-a1ff-ae5da11b6b49/scratchpad/sh1data'
