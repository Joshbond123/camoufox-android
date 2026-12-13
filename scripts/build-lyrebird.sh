#!/usr/bin/env bash
# Build the official Tor Project obfs4 transport (lyrebird) from a pinned
# module version for all three ABIs of this app:
#   arm64-v8a    GOARCH=arm64, CGO off (pure Go)
#   armeabi-v7a  GOARCH=arm,   CGO on  (NDK clang, minSdk-26 triple)
#   x86_64       GOARCH=amd64, CGO on  (NDK clang, minSdk-26 triple)
#
# Flags that matter (do not drop):
#   -checklinkname=0  required by github.com/wlynxg/anet (no upstream fix);
#   -s -w             strip symbol/table data (the toolchain `strip` step
#                     is a no-op on Go ELFs, so strip at link time).
set -euo pipefail

LYREBIRD_VERSION="${LYREBIRD_VERSION:-v0.0.0-20261201155143-0332f937b740}"
MODULE="gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"

export GOPATH="${GOPATH:-/tmp/gopath}"
export GOMODCACHE="${GOMODCACHE:-$GOPATH/pkg/mod}"

build_dir="$(mktemp -d)"
cd "$build_dir"
go mod init lyrebuild
go get "${MODULE}@${LYREBIRD_VERSION}"
SRC="$(go list -m -f '{{.Dir}}' "$MODULE")"
echo "lyrebird source: $SRC"
cd "$SRC"

LDFLAGS='-s -w -checklinkname=0'

GOOS=android GOARCH=arm64 CGO_ENABLED=0 \
  go build -ldflags="$LDFLAGS" -o /tmp/lyre-arm64.so ./cmd/lyrebird

NDK_ROOT="${ANDROID_HOME:-/usr/local/lib/android/sdk}"
NDK_DIR="$(ls -d "$NDK_ROOT"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
if [ -z "$NDK_DIR" ]; then
  SDKMANAGER="$(find "$NDK_ROOT/cmdline-tools" -name sdkmanager -type f | tail -1)"
  "$SDKMANAGER" --sdk_root="$NDK_ROOT" --install "ndk;27.2.12479018" >/dev/null
  NDK_DIR="$(ls -d "$NDK_ROOT"/ndk/* | sort -V | tail -1)"
fi
echo "Using NDK: $NDK_DIR"
LLVM="$NDK_DIR/toolchains/llvm/prebuilt/linux-x86_64/bin"

GOOS=android GOARCH=arm CGO_ENABLED=1 CC="$LLVM/armv7a-linux-androideabi26-clang" \
  go build -ldflags="$LDFLAGS" -o /tmp/lyre-armeabi-v7a.so ./cmd/lyrebird

GOOS=android GOARCH=amd64 CGO_ENABLED=1 CC="$LLVM/x86_64-linux-android26-clang" \
  go build -ldflags="$LDFLAGS" -o /tmp/lyre-x86_64.so ./cmd/lyrebird

mkdir -p "$ROOT/app/src/main/jniLibs/arm64-v8a" \
         "$ROOT/app/src/main/jniLibs/armeabi-v7a" \
         "$ROOT/app/src/main/jniLibs/x86_64"
cp /tmp/lyre-arm64.so "$ROOT/app/src/main/jniLibs/arm64-v8a/liblyrebird.so"
cp /tmp/lyre-armeabi-v7a.so "$ROOT/app/src/main/jniLibs/armeabi-v7a/liblyrebird.so"
cp /tmp/lyre-x86_64.so "$ROOT/app/src/main/jniLibs/x86_64/liblyrebird.so"

echo "lyrebird artifacts:"
ls -la "$ROOT"/app/src/main/jniLibs/*/*.so
