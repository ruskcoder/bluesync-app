#!/bin/sh
# Copies the private build inputs from a bluesync-private checkout into the places the build reads
# them from. All three destinations are gitignored:
#
#   private/open-absinthe/IMDAppleServices.x86_64 -> rust/rustpush/open-absinthe/   (turns on native-nac)
#   private/rustpush-certs/fairplay/              -> rust/rustpush/certs/fairplay/  (needed for sign-in)
#   private/prebuilt/<abi>/libunicorn.so          -> app/src/main/jniLibs/<abi>/
#
# Usage: scripts/install-private.sh [path to the bluesync-private checkout, default ./private]

set -e
cd "$(git rev-parse --show-toplevel)"
src=${1:-private}

[ -f "$src/open-absinthe/IMDAppleServices.x86_64" ] || {
    echo "install-private: no bluesync-private checkout at $src" >&2
    exit 1
}

cp "$src/open-absinthe/IMDAppleServices.x86_64" rust/rustpush/open-absinthe/
mkdir -p rust/rustpush/certs/fairplay app/src/main/jniLibs
cp "$src"/rustpush-certs/fairplay/* rust/rustpush/certs/fairplay/
cp -r "$src"/prebuilt/* app/src/main/jniLibs/
echo "install-private: installed the binary, FairPlay certs and libunicorn from $src"
