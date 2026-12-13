#!/usr/bin/env bash
# Build the official Tor Project obfs4 transport (lyrebird) from a pinned
# module version for all three ABIs of this app:
#   arm64-v8a    GOARCH=arm64, CGO off (pure Go)
#   armeabi-v7a  GOARCH=arm,   CGO on  (NDK clang, minSdk-26 triple)
#   x86_64       GOARCH=amd64, CGO on  (NDK clang, minSdk-26 triple)
#
# Size trim: snowflake (pion/webrtc + aws-sdk + utls ≈ half the binary) and
# webtunnel are compiled OUT — this app only ever configures obfs4 bridges
# (see assets/tor/bridges.txt / TorrcBuilder), so those transports are dead
# weight against the <100MB APK budget. The patch is applied to a writable
# copy of the pinned source and fails loudly if upstream restructures.
#
# Flags that matter (do not drop):
#   -checklinkname=0  required by github.com/wlynxg/anet (no upstream fix);
#   -s -w             strip symbol/table data at link time (the toolchain
#                     `strip` step is a no-op on Go ELFs).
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

# Module cache is read-only: copy, then patch out snowflake + webtunnel.
WORK=/tmp/lyrebird-src
rm -rf "$WORK"
cp -r "$SRC" "$WORK"
chmod -R u+w "$WORK"

python3 - <<'PYEOF'
import pathlib, sys

def must(path, old, new, count=1):
    p = pathlib.Path(path)
    text = p.read_text()
    if text.count(old) != count:
        print(f"FATAL: pattern not found ({text.count(old)}x, want {count}x) in {path}:\n{old!r}")
        sys.exit(1)
    p.write_text(text.replace(old, new))

base = "/tmp/lyrebird-src"

# --- transports/transports.go: drop snowflake + webtunnel registration ---
must(f"{base}/transports/transports.go",
     '\t"gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird/transports/snowflake"\n'
     '\t"gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/lyrebird/transports/webtunnel"\n\n',
     '')
must(f"{base}/transports/transports.go",
     '\t\tnew(snowflake.Transport),\n\t\twebtunnel.Transport,\n',
     '')

# --- cmd/lyrebird/lyrebird.go: remove direct snowflake client usage -----
must(f"{base}/cmd/lyrebird/lyrebird.go",
     '\tsf "gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/snowflake/v2/client/lib"\n',
     '')
# "slices" was only used for the snowflake Contains() check below.
must(f"{base}/cmd/lyrebird/lyrebird.go",
     '\t"slices"\n',
     '')
must(f"{base}/cmd/lyrebird/lyrebird.go",
     '\tptClientProxy, err := ptGetProxy(slices.Contains(ptClientInfo.MethodNames, "snowflake"))\n',
     '\tptClientProxy, err := ptGetProxy(false)\n')
must(f"{base}/cmd/lyrebird/lyrebird.go",
     '''\t\t// The snowflake library takes care of configuring the proxy, so rather than
\t\t// relying on dialfn, we need to add the proxy URL to the Snowflake args
\t\tif name == "snowflake" {
\t\t\tconfig, ok := args.(sf.ClientConfig)
\t\t\tif !ok {
\t\t\t\tlog.Errorf("Error adding snowflake proxy URL to args")
\t\t\t\treturn
\t\t\t}
\t\t\tconfig.CommunicationProxy = proxyURI
\t\t\targs = config
\t\t}
''',
     '')

# --- cmd/lyrebird/pt_extras.go: remove snowflake proxy validation --------
must(f"{base}/cmd/lyrebird/pt_extras.go",
     '\t"gitlab.torproject.org/tpo/anti-censorship/pluggable-transports/snowflake/v2/common/proxy"\n',
     '')
must(f"{base}/cmd/lyrebird/pt_extras.go",
     '''\t// Snowflake has extra restrictions on which proxy types are supported.
\t// Perform the necessary checks if snowflake is one of the configured
\t// transports.
\tif isSnowflake {
\t\tif err := proxy.CheckProxyProtocolSupport(spec); err != nil {
\t\t\treturn nil, pt.ProxyError("proxy is not supported:" + err.Error())
\t\t} else {
\t\t\tclient := proxy.NewSocks5UDPClient(spec)
\t\t\tconn, err := client.ListenPacket("udp", nil)
\t\t\tif err != nil {
\t\t\t\treturn nil, pt.ProxyError("proxy test failure:" + err.Error())
\t\t\t}
\t\t\tconn.Close()
\t\t}
\t}

''',
     '')
print("lyrebird patched: snowflake + webtunnel compiled out")
PYEOF

cd "$WORK"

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
