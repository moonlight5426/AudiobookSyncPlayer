#!/bin/sh
set -eu

version=2.0.3
name="sherpa-onnx-$version.aar"
expected=4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
destination="$script_dir/../app/libs/$name"
url=${SHERPA_ONNX_AAR_URL:-"https://github.com/k2-fsa/sherpa-onnx/releases/download/v$version/$name"}

fail() {
    printf '%s\nPlace a verified copy at app/libs/%s (SHA-256: %s), or set SHERPA_ONNX_AAR_URL to a reachable mirror.\n' \
        "$1" "$name" "$expected" >&2
    exit 1
}

if command -v shasum >/dev/null 2>&1; then
    checksum() { shasum -a 256 < "$1"; }
elif command -v sha256sum >/dev/null 2>&1; then
    checksum() { sha256sum < "$1"; }
else
    fail 'Install shasum or sha256sum to verify the AAR.'
fi

if [ -f "$destination" ] && digest=$(checksum "$destination") && [ "${digest%% *}" = "$expected" ]; then
    printf 'Verified existing app/libs/%s\n' "$name"
    exit 0
fi

[ ! -d "$destination" ] || fail 'The AAR destination is a directory.'
command -v curl >/dev/null 2>&1 || fail 'Install curl to download the AAR.'
mkdir -p "$(dirname -- "$destination")" || fail 'Could not create app/libs.'
temporary=$(mktemp "$(dirname -- "$destination")/.sherpa-onnx-XXXXXXXX.tmp") || fail 'Could not create a temporary file in app/libs.'
trap 'rm -f -- "$temporary"' 0
trap 'exit 1' HUP INT TERM

printf 'Downloading and verifying %s\n' "$name"
curl --fail --location --silent --show-error --connect-timeout 30 --max-time 300 \
    --output "$temporary" -- "$url" || fail 'AAR download failed.'
digest=$(checksum "$temporary") || fail 'Could not verify the downloaded AAR.'
actual=${digest%% *}
[ "$actual" = "$expected" ] || fail "SHA-256 mismatch: got $actual."
mv -f -- "$temporary" "$destination" || fail 'Could not install the verified AAR.'
printf 'Installed app/libs/%s\n' "$name"
