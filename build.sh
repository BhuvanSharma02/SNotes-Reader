#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
gradle="${GRADLE_BIN:-}"
if [[ -z "$gradle" ]]; then
    gradle="$(command -v gradle || true)"
fi
if [[ -z "$gradle" && -d "$HOME/.gradle/wrapper/dists" ]]; then
    gradle="$(find "$HOME/.gradle/wrapper/dists" -path '*/gradle-9.5.0/bin/gradle' -print -quit)"
fi
if [[ -z "$gradle" ]]; then
    echo "Install Gradle 9.5 or set GRADLE_BIN to its executable." >&2
    exit 1
fi
if [[ "${1:-}" == "--check" ]]; then
    "$gradle" --no-daemon compileDebugJavaWithJavac
    exit
fi
mkdir -p build
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
mkdir -p "$temp/assets/reader"
cp reader/* "$temp/assets/reader/"
if [[ -n "${SDOCX_WASM_DIR:-}" ]]; then
    wasm="$(realpath "$SDOCX_WASM_DIR")"
elif [[ -f build/NotesReaderCloud.apk ]] &&
     unzip -jq build/NotesReaderCloud.apk assets/reader/sdocx.js assets/reader/sdocx_bg.wasm -d "$temp" ; then
    wasm="$temp"
else
    npm pack @twango/sdocx@1.2.0 --pack-destination "$temp" --cache "$temp/npm" --fetch-retries=0
    tar -xzf "$temp/twango-sdocx-1.2.0.tgz" -C "$temp" package/sdocx.js package/sdocx_bg.wasm
    wasm="$temp/package"
fi
cp "$wasm/sdocx.js" "$wasm/sdocx_bg.wasm" "$temp/assets/reader/"
if [[ ! -f build/debug.keystore ]]; then
    (umask 077; keytool -genkeypair -keystore build/debug.keystore -storepass android -keypass android \
        -alias androiddebugkey -dname 'CN=Notes Reader local build' -keyalg RSA -keysize 2048 -validity 10000)
fi
"$gradle" --no-daemon -PnotesAssets="$temp/assets" assembleDebug
tools="$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)"
apk="$(find build/outputs/apk/debug -maxdepth 1 -type f -name '*-debug.apk' -print -quit)"
"$tools/apksigner" verify "$apk"
cp "$apk" build/NotesReaderCloud.apk
