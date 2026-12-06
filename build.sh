#!/bin/bash
# KeyRoll build: javac -> d8 -> aapt2 (canonical resources) -> zipalign -> apksigner
# Falls back to the pure-python AXML/ARSC packer if aapt2 is unavailable.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")" && pwd)
SDK=${ANDROID_SDK_ROOT:-/workspace/android-sdk}
BT="$SDK/build-tools/34.0.0"
AJAR="$SDK/platforms/android-34/android.jar"
cd "$ROOT"

# aapt2/zipalign: prefer a native build (arm64 hosts need lzhiyong/android-sdk-tools)
AAPT2=${AAPT2:-}
ZIPALIGN=${ZIPALIGN:-}
if [ -z "$AAPT2" ]; then
  for cand in "$SDK/build-tools/34.0.0/aapt2" /workspace/android-tools-arm64/build-tools/aapt2; do
    if [ -x "$cand" ] && "$cand" version >/dev/null 2>&1; then AAPT2="$cand"; break; fi
  done
fi
if [ -z "$ZIPALIGN" ]; then
  for cand in "$SDK/build-tools/34.0.0/zipalign" /workspace/android-tools-arm64/build-tools/zipalign; do
    zout=$("$cand" 2>&1 || true)
    case "$zout" in *"Zip alignment"*) ZIPALIGN="$cand"; break;; esac
  done
fi

rm -rf build/classes build/dex build/res.zip build/base.apk build/unaligned.apk build/aligned.apk build/*.apk
mkdir -p build/classes build/dex

echo "[1/5] javac"
javac -nowarn -encoding UTF-8 --release 11 -cp "$AJAR" -d build/classes \
  $(find app/src/main/java -name '*.java')

echo "[2/5] d8"
"$BT/d8" --release --min-api 26 --lib "$AJAR" --output build/dex \
  $(find build/classes -name '*.class')

echo "[3/5] icon"
if python3 -c "import PIL" >/dev/null 2>&1; then
  python3 tools/mkicon.py res/mipmap/ic_launcher.png
else
  echo "  PIL unavailable - using the committed res/mipmap/ic_launcher.png"
fi

if [ -n "$AAPT2" ] && [ -n "$ZIPALIGN" ]; then
  echo "[4/5] aapt2 (canonical resources): $AAPT2"
  "$AAPT2" compile --dir res -o build/res.zip
  "$AAPT2" link -o build/base.apk -I "$AJAR" \
    --manifest app/src/main/AndroidManifest.xml \
    --min-sdk-version 26 --target-sdk-version 34 \
    --version-code 1 --version-name 1.0 build/res.zip
  cp build/base.apk build/unaligned.apk
  (cd build && zip -q -j unaligned.apk dex/classes.dex)
  "$ZIPALIGN" -f -p 4 build/unaligned.apk build/aligned.apk

  if [ ! -f build/keyroll.jks ]; then
    echo "  generating debug keystore"
    keytool -genkeypair -keystore build/keyroll.jks -alias keyroll -keyalg RSA \
      -keysize 2048 -validity 10950 -storepass keyroll2024 -keypass keyroll2024 \
      -dname "CN=KeyRoll, OU=Lab, O=KeyRoll, L=Earth, C=CN" >/dev/null 2>&1
  fi

  echo "[5/5] apksigner (v1+v2+v3)"
  java -jar "$BT/lib/apksigner.jar" sign \
    --ks build/keyroll.jks --ks-key-alias keyroll \
    --ks-pass pass:keyroll2024 --key-pass pass:keyroll2024 \
    --min-sdk-version 21 \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --out build/keyroll-signed.apk build/aligned.apk
else
  echo "[4/5] python packer (no aapt2 found)"
  python3 tools/mkapp.py --dex build/dex/classes.dex --out build/keyroll-unsigned.apk
  echo "[5/5] apksigner"
  python3 tools/mkapp.py --dex build/dex/classes.dex --out build/keyroll-unsigned.apk --sign >/dev/null
  cp build/keyroll-signed.apk build/keyroll-signed.apk 2>/dev/null || true
fi

echo
java -jar "$BT/lib/apksigner.jar" verify -v build/keyroll-signed.apk | head -5
python3 tools/validate_apk.py build/keyroll-signed.apk | tail -3
ls -la build/keyroll-signed.apk
