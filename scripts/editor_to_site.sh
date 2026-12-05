#!/bin/sh
# Copies the dash pack editor (app/src/main/assets/editor, the same page the app opens) to site/editor so
# Pages publishes it at ridescreen.app/editor/, with the app's fonts next to it (the app serves them itself).
# Run from the repository root on the branch that publishes the site, then commit site/editor.
set -e
SRC=app/src/main/assets/editor
DST=site/editor
[ -d "$SRC" ] || { echo "no $SRC here" >&2; exit 1; }
rm -rf "$DST"
mkdir -p "$DST/fonts"
cp "$SRC"/*.html "$SRC"/*.css "$SRC"/*.js "$DST"/
for f in archivo_black archivo_extrabold archivo_semibold archivo_medium archivo_regular \
         barlow_condensed_bold barlow_condensed_bold_italic barlow_condensed_semibold_italic barlow_condensed_medium; do
  cp "app/src/main/res/font/$f.ttf" "$DST/fonts/"
done
echo "site/editor ready: $(ls "$DST" | tr '\n' ' ')"
