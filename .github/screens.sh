#!/usr/bin/env bash
# Side-by-side of the emulator screenshots (smoke-out/screens, taken by smoke.sh) with the
# mockups. 0.2.8: main = before (previous host 0.2.1) | after (this build) | mockup
# design/mockups/hamzad-home-v2.png; detail = after | mockup ui-detail-dark.png; plus one sheet
# with every screen reachable from the new home. Output: screens-out/. Informational only.
set -u
API=${1:-?}
IN=smoke-out/screens
OUT=screens-out
mkdir -p $OUT
cp $IN/*.png $OUT/ 2>/dev/null || true
command -v convert >/dev/null 2>&1 || { sudo apt-get update -qq >/dev/null 2>&1; sudo apt-get install -y -qq imagemagick >/dev/null 2>&1; }
command -v convert >/dev/null 2>&1 || { echo "ImageMagick not available: no composite"; exit 0; }
H=1200
# the v2 mockup is the phone screen itself (852x1846, status bar included)
convert design/mockups/hamzad-home-v2.png +repage -resize x$H $OUT/_mock-main.png
convert design/mockups/ui-detail-dark.png -crop 488x1110+140+140 +repage -resize x$H $OUT/_mock-detail.png
tile() { # tile <in> <label> <out>
  if [ -s "$1" ]; then convert "$1" -resize x$H -background '#202020' -gravity north -splice 0x44 \
      -fill white -pointsize 26 -annotate +0+8 "$2" "$3"
  else convert -size 600x$H xc:'#202020' -fill white -pointsize 26 -gravity center -annotate +0+0 "$2: not captured" \
      -gravity north -splice 0x44 "$3"; fi
}
tile $IN/before-main.png "before: 0.2.1 (API $API)" $OUT/_t1.png
tile $IN/after-main.png "after: this build (API $API)" $OUT/_t2.png
tile $OUT/_mock-main.png "mockup hamzad-home-v2.png" $OUT/_t3.png
convert $OUT/_t1.png $OUT/_t2.png $OUT/_t3.png -background '#202020' -splice 16x0 +append $OUT/compare-main-api$API.png
tile $IN/after-main.png "after (API $API)" $OUT/_u1.png
tile $IN/after-main-bottom.png "after, scrolled (API $API)" $OUT/_u2.png
convert $OUT/_u1.png $OUT/_u2.png $OUT/_t3.png -background '#202020' -splice 16x0 +append $OUT/compare-home-v2-api$API.png
tile $IN/after-detail.png "after: copy detail (API $API)" $OUT/_t4.png
tile $OUT/_mock-detail.png "mockup ui-detail-dark.png" $OUT/_t5.png
convert $OUT/_t4.png $OUT/_t5.png -background '#202020' -splice 16x0 +append $OUT/compare-detail-api$API.png
i=0; ROW=""
for S in drawer copies stats cleanup settings security notifications about pick; do
  tile $IN/after-$S.png "$S (API $API)" $OUT/_s$i.png; i=$((i+1))
done
convert $OUT/_s0.png $OUT/_s1.png $OUT/_s2.png $OUT/_s3.png $OUT/_s4.png -background '#202020' -splice 16x0 +append $OUT/_r1.png
convert $OUT/_s5.png $OUT/_s6.png $OUT/_s7.png $OUT/_s8.png -background '#202020' -splice 16x0 +append $OUT/_r2.png
convert $OUT/_r1.png $OUT/_r2.png -background '#202020' -gravity west -splice 0x16 -append $OUT/screens-api$API.png
rm -f $OUT/_*.png
ls -l $OUT
