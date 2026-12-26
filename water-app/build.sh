#!/usr/bin/env bash
# Builds the standalone Water Reminder. Run from the repository root with ANDROID_JAR (platform 34) and
# BUILD_TOOLS (34.0.0) set. Leaves build/water/WaterReminder-unsigned.apk, aligned and ready for apksigner.
# On Windows, run it in Git Bash.
set -euo pipefail
out=build/water
exe=""; sep=":"
case "$(uname -s)" in MINGW*|MSYS*) exe=".exe"; sep=";";; esac
aapt2="$BUILD_TOOLS/aapt2$exe"
rm -rf "$out"
mkdir -p "$out/gen" "$out/classes" "$out/dex"

# Its own resources, plus the few of Spotlight's that the shared screens use.
"$aapt2" compile --dir water-app/res -o "$out/app.zip"
# Copied first, because aapt2 on Windows takes a folder but not single files with forward slashes.
for f in values/colors.xml values-night/colors.xml drawable/ic_water.xml drawable/ic_log_water.xml; do
    mkdir -p "$out/shared/${f%/*}"
    cp "res/$f" "$out/shared/$f"
done
"$aapt2" compile --dir "$out/shared" -o "$out/shared.zip"
# The shared code reads com.ab.pocospotlight.R, so R is generated under that name.
"$aapt2" link -I "$ANDROID_JAR" --manifest water-app/AndroidManifest.xml --custom-package com.ab.pocospotlight \
    --java "$out/gen" -o "$out/base.apk" "$out/app.zip" "$out/shared.zip"

# -sourcepath pulls in only the shared classes the app really uses. LogWaterActivity is named only in the manifest.
# -parameters: without it, d8 34.0.0 crashes on enums compiled by JDK 21.
javac -nowarn -parameters -encoding UTF-8 --release 17 -cp "$ANDROID_JAR" -sourcepath "src${sep}water-app/src${sep}$out/gen" \
    -d "$out/classes" water-app/src/com/ab/waterreminder/*.java src/com/ab/pocospotlight/water/LogWaterActivity.java
java -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$ANDROID_JAR" \
    --output "$out/dex" $(find "$out/classes" -name '*.class')
cp "$out/base.apk" "$out/full.apk"
jar --update --file "$out/full.apk" --no-manifest -C "$out/dex" classes.dex
"$BUILD_TOOLS/zipalign$exe" -f 4 "$out/full.apk" "$out/WaterReminder-unsigned.apk"
echo "$out/WaterReminder-unsigned.apk"
