#!/usr/bin/env bash
# Fetches the 3GPP EVS reference decoder (TS 26.443, floating-point ANSI C) into
# app/src/main/cpp/evs/3gpp/, where app/src/main/cpp/CMakeLists.txt picks it up and builds
# libevs_jni.so. Without it the app builds as before, with no EVS: FaceTime Audio calls from an
# iPhone (which it sends as EVS) then have no sound on this side.
#
# The sources are not committed: they are 3GPP's copyright, and EVS is covered by patents that
# need licensing before it ships. Builds made after running this include EVS; CI builds do not.
#
#     scripts/fetch-evs.sh
set -euo pipefail

VERSION="${EVS_VERSION:-26443-j00}"
URL="https://www.3gpp.org/ftp/Specs/archive/26_series/26.443/${VERSION}.zip"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/app/src/main/cpp/evs/3gpp"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

echo "Fetching $URL"
# --ssl-no-revoke: Windows' schannel fails the certificate revocation check behind some proxies.
# Written to a relative path: a native Windows curl under Git Bash cannot open an MSYS-style one.
(cd "$work" && { curl -fsSL -o outer.zip "$URL" 2>/dev/null || curl -fsSL --ssl-no-revoke -o outer.zip "$URL"; })
unzip -q -o "$work/outer.zip" -d "$work/outer"
inner="$(find "$work/outer" -name '*ANSI-C_source_code.zip' | head -n1)"
[ -n "$inner" ] || { echo "No ANSI-C source archive inside $VERSION.zip" >&2; exit 1; }
unzip -q -o "$inner" -d "$work/src"

rm -rf "$DEST"
mkdir -p "$DEST"
# Only what the decoder needs: the shared library and the decoder library, plus the encoder's
# headers, which the shared prot.h includes (none of the encoder is compiled).
cp -r "$work/src/c-code/lib_com" "$work/src/c-code/lib_dec" "$DEST/"
mkdir -p "$DEST/lib_enc"
cp "$work/src/c-code/lib_enc/"*.h "$DEST/lib_enc/"
cp "$work/src/c-code/readme.txt" "$DEST/" 2>/dev/null || true
echo "EVS sources in $DEST ($(find "$DEST" -name '*.c' | wc -l) C files)"
