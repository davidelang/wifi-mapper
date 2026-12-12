#!/bin/sh
# Static PIE for each ABI. The package extracts liblldp_listen.so and su executes it.
set -eu
if ! command -v zig >/dev/null 2>&1; then
  echo "zig is not on PATH" >&2
  exit 1
fi
here=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
src="$here/lldp-listen.c"
clock="$here/lldp_clock.c"
dest="$here/../jniLibs"

# TMPDIR unless that path is the ram disk (/tmp or /var/tmp); otherwise app/build.
pick_parent() {
  raw=${TMPDIR:-}
  resolved=
  if [ -n "$raw" ]; then
    resolved=$(CDPATH= cd -- "$raw" 2>/dev/null && pwd -P) || resolved=
  fi
  case "$resolved" in
    /tmp|/tmp/*|/var/tmp|/var/tmp/*|"")
      fallback=$here/../../../build
      mkdir -p "$fallback"
      (CDPATH= cd -- "$fallback" && pwd -P)
      ;;
    *)
      printf '%s\n' "$resolved"
      ;;
  esac
}
parent=$(pick_parent)
tmp=$(mktemp -d "$parent/lldp-listen.XXXXXX")
trap 'rm -rf "$tmp"' EXIT

build_one() {
  abi=$1
  target=$2
  mkdir -p "$tmp/$abi"
  zig cc -target "$target" -static -fPIE -pie -O2 -s -o "$tmp/$abi/liblldp_listen.so" "$src" "$clock"
}

build_one arm64-v8a aarch64-linux-musl
build_one armeabi-v7a arm-linux-musleabihf
build_one x86 x86-linux-musl
build_one x86_64 x86_64-linux-musl

for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  install -m 0755 "$tmp/$abi/liblldp_listen.so" "$dest/$abi/liblldp_listen.so"
done
