#!/bin/sh
# usage: sh shot.sh 03   -> builds preview-03.html and writes shots/03-dark.png and shots/03-light.png (full page, 1440 wide)
cd "$(dirname "$0")"
python build.py --only "$1" >/dev/null || exit 1
mkdir -p shots
CH="/c/Program Files/Google/Chrome/Application/chrome.exe"
URL="file:///$(pwd -W 2>/dev/null | sed 's# #%20#g')/preview-$1.html"
H=${2:-5200}
"$CH" --headless=new --disable-gpu --hide-scrollbars --window-size=1440,$H --virtual-time-budget=7000 --blink-settings=preferredColorScheme=0 --screenshot="$(pwd -W)/shots/$1-dark.png" "$URL" 2>/dev/null
"$CH" --headless=new --disable-gpu --hide-scrollbars --window-size=1440,$H --virtual-time-budget=7000 --blink-settings=preferredColorScheme=1 --screenshot="$(pwd -W)/shots/$1-light.png" "$URL" 2>/dev/null
python -c "
from PIL import Image
for t in ('dark','light'):
    im=Image.open('shots/$1-%s.png'%t); w=1000; im.resize((w,int(im.height*w/im.width))).save('shots/$1-%s-small.png'%t)
print('wrote shots/$1-dark-small.png and shots/$1-light-small.png')"
