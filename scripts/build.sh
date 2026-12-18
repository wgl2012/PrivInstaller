#!/usr/bin/env bash
#
# Build the PrivInstaller APK and package the Magisk module zip.
#
# Requirements: JDK 11+ (javac/keytool/jar), curl, unzip, zip
# Optional env:
#   SDK_DIR        Android SDK directory (default: ~/.privinstaller-sdk, auto-downloaded)
#   KEYSTORE       path to a PKCS12/JKS keystore (default: keystore/privinstaller.p12, auto-generated)
#   KS_PASS        keystore & key password (default: android)
#   KEY_ALIAS      key alias (default: privinstaller)
#   DIST           output directory (default: dist)
#
# The version is read from module/module.prop, which is the single source of truth.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_DIR="$REPO_ROOT/app"
MODULE_DIR="$REPO_ROOT/module"
DIST="${DIST:-$REPO_ROOT/dist}"
BUILD="$REPO_ROOT/.build"
SDK_DIR="${SDK_DIR:-$HOME/.privinstaller-sdk}"
KEYSTORE="${KEYSTORE:-$REPO_ROOT/keystore/privinstaller.p12}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-privinstaller}"

log() { printf '>>> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

# ---------------------------------------------------------------- toolchain --
if ! command -v javac >/dev/null 2>&1; then
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
  else
    die "javac not found; install JDK 11+ or point JAVA_HOME at a JDK"
  fi
fi
for t in curl unzip zip; do
  command -v "$t" >/dev/null 2>&1 || die "missing required tool: $t"
done

find_sdk() {
  if [ -f "$SDK_DIR/platforms/android-27/android.jar" ]; then
    ANDROID_JAR="$SDK_DIR/platforms/android-27/android.jar"
  elif [ -f "$SDK_DIR/android-8.1.0/android.jar" ]; then
    ANDROID_JAR="$SDK_DIR/android-8.1.0/android.jar"
  else
    return 1
  fi

  BT_DIR=""
  local d
  for d in "$SDK_DIR"/build-tools/*/; do
    if [ -x "$d/aapt2" ] && [ -x "$d/zipalign" ]; then BT_DIR="${d%/}"; break; fi
  done
  if [ -z "$BT_DIR" ] && [ -x "$SDK_DIR/android-11/aapt2" ]; then
    BT_DIR="$SDK_DIR/android-11"
  fi
  [ -n "$BT_DIR" ]
}

download_sdk() {
  log "downloading Android 8.1 platform + build-tools into $SDK_DIR"
  mkdir -p "$SDK_DIR/.dl"
  curl -fL --retry 3 -o "$SDK_DIR/.dl/platform-27.zip" \
    https://dl.google.com/android/repository/platform-27_r03.zip
  curl -fL --retry 3 -o "$SDK_DIR/.dl/build-tools.zip" \
    https://dl.google.com/android/repository/build-tools_r30.0.3-linux.zip
  unzip -q -o "$SDK_DIR/.dl/platform-27.zip" -d "$SDK_DIR"
  unzip -q -o "$SDK_DIR/.dl/build-tools.zip" -d "$SDK_DIR"
  rm -rf "$SDK_DIR/.dl"
}

if ! find_sdk; then
  download_sdk
  find_sdk || die "Android SDK layout not recognised in $SDK_DIR"
fi

# ------------------------------------------------------------------ version --
VERSION="$(sed -n 's/^version=//p' "$MODULE_DIR/module.prop" | head -1)"
VCODE="$(sed -n 's/^versionCode=//p' "$MODULE_DIR/module.prop" | head -1)"
[ -n "$VERSION" ] && [ -n "$VCODE" ] || die "version/versionCode missing in module/module.prop"
log "building PrivInstaller $VERSION ($VCODE)"

log "android.jar = $ANDROID_JAR"
log "build-tools = $BT_DIR"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$DIST"

# --------------------------------------------------------------------- apk --
log "[1/6] aapt2 compile"
"$BT_DIR/aapt2" compile --dir "$APP_DIR/res" -o "$BUILD/res.zip"

log "[2/6] aapt2 link"
"$BT_DIR/aapt2" link \
  -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 27 \
  --target-sdk-version 27 \
  --version-code "$VCODE" \
  --version-name "$VERSION" \
  "$BUILD/res.zip"

log "[3/6] javac"
find "$BUILD/gen" "$APP_DIR/src" -name '*.java' > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options \
  -bootclasspath "$ANDROID_JAR" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

log "[4/6] d8"
( cd "$BUILD/classes" && jar cf "$BUILD/classes.jar" . )
"$BT_DIR/d8" --release --lib "$ANDROID_JAR" --min-api 27 \
  --output "$BUILD/dex" "$BUILD/classes.jar"
( cd "$BUILD/dex" && zip -q -u "$BUILD/unsigned.apk" classes.dex )

log "[5/6] zipalign + apksigner"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  keytool -genkeypair \
    -keystore "$KEYSTORE" -storetype PKCS12 \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=PrivInstaller, O=EnderStudio, C=CN" >/dev/null 2>&1
  log "generated a self-signed key at $KEYSTORE (password: $KS_PASS)"
fi

"$BT_DIR/zipalign" -f 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
APK_OUT="$DIST/PrivInstaller-$VERSION.apk"
"$BT_DIR/apksigner" sign \
  --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --min-sdk-version 27 \
  --v1-signing-enabled true --v2-signing-enabled true --v4-signing-enabled false \
  --out "$APK_OUT" "$BUILD/aligned.apk"
rm -f "$APK_OUT.idsig"
"$BT_DIR/apksigner" verify --verbose "$APK_OUT"

# ------------------------------------------------------------------ module --
log "[6/6] package Magisk module"
MOD="$BUILD/module"
cp -R "$MODULE_DIR" "$MOD"
mkdir -p "$MOD/system/priv-app/PrivInstaller"
cp "$APK_OUT" "$MOD/system/priv-app/PrivInstaller/PrivInstaller.apk"
chmod 0755 "$MOD/META-INF/com/google/android/update-binary"

ZIP_OUT="$DIST/PrivInstaller-magisk-$VERSION.zip"
rm -f "$ZIP_OUT"
( cd "$MOD" && zip -q -r "$ZIP_OUT" . )
unzip -l "$ZIP_OUT"

printf '\nartifacts:\n  %s\n  %s\n' "$APK_OUT" "$ZIP_OUT"
