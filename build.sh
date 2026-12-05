#!/bin/bash
# KeyRoll offline build: javac -> d8 -> AXML/ARSC packer -> apksigner
set -euo pipefail
ROOT=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_SDK_ROOT:-/workspace/android-sdk}
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
cd "$ROOT"

rm -rf build/classes build/dex build/*.apk
mkdir -p build/classes build/dex

echo "[1/5] javac"
javac -nowarn -encoding UTF-8 --release 11 -cp "$AJAR" -d build/classes \
  $(find app/src/main/java -name '*.java')

echo "[2/5] d8"
"$BT/d8" --release --min-api 26 --lib "$AJAR" --output build/dex \
  $(find build/classes -name '*.class')

echo "[3/5] icon"
python3 tools/mkicon.py res/mipmap/ic_launcher.png

echo "[4/5] package"
python3 tools/mkapp.py --dex build/dex/classes.dex --out build/keyroll-unsigned.apk

echo "[5/5] sign"
python3 tools/mkapp.py --dex build/dex/classes.dex --out build/keyroll-unsigned.apk --sign

java -jar "$BT/lib/apksigner.jar" verify --print-certs build/keyroll-signed.apk | head -6
ls -la build/*.apk
