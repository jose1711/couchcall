#!/bin/sh
# Renders the icon and banner into the Android resources (needs ImageMagick).
set -e
cd "$(dirname "$0")/.."
python3 art/logo.py
R=android/app/src/main/res/drawable-nodpi
magick -background none art/icon.svg -resize 192x192 -depth 8 $R/icon.png
magick -background none art/banner.svg -resize 640x360 -depth 8 $R/banner.png
