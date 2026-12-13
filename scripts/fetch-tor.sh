#!/usr/bin/env bash
# Fetch the pinned guardianproject/tor-android AAR and extract exactly what
# this app needs:
#   app/libs/tor-android-api.jar   — TorService + control classes (BSD-3)
#   app/src/main/jniLibs/<abi>/libtor.so  — the Tor daemon (3 ABIs)
# The AAR's geoip/geoip6 files (27 MB) are deliberately NOT shipped: client
# mode does not need GeoIPFile and every MB counts against the <100MB gate.
#
# Pinned + sha256-verified: bump both values together.
#
# Download robustness: Maven Central rate-limits datacenter IPs (HTTP 429,
# observed on GitHub-hosted runners), so we try the canonical host first,
# then Google's read-only mirror of Central (separate infrastructure, same
# bytes — the sha256 check proves it), then repo.maven.apache.org, with
# retries on every host.
set -euo pipefail

TOR_AAR_VERSION="${TOR_AAR_VERSION:-0.4.9.18.1}"
TOR_AAR_SHA256="${TOR_AAR_SHA256:-85083f2e4dcffdda46849b10cda81cbfaf7e484fb0fad3c23b91ee5f7c9ab061}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PATH_PART="info/guardianproject/tor-android/${TOR_AAR_VERSION}/tor-android-${TOR_AAR_VERSION}.aar"
UA="camoufox-android-build/1.0 (+https://github.com/Joshbond123/camoufox-android)"

BASES=(
  "https://repo1.maven.org/maven2"
  "https://maven-central.storage-download.googleapis.com/maven2"
  "https://repo.maven.apache.org/maven2"
)

download() {
  local url="$1" out="$2"
  curl -fsSL --retry 3 --retry-delay 4 --retry-all-errors \
    -A "$UA" -o "$out" "$url"
}

ok=0
for base in "${BASES[@]}"; do
  url="$base/$PATH_PART"
  echo "Fetching $url"
  if download "$url" /tmp/tor.aar; then
    ok=1
    break
  fi
  echo "  ^ failed, trying next mirror" >&2
done
if [ "$ok" -ne 1 ]; then
  echo "::error::could not download tor-android AAR from any mirror" >&2
  exit 1
fi

echo "${TOR_AAR_SHA256}  /tmp/tor.aar" | sha256sum -c -

rm -rf /tmp/tor-aar
mkdir -p /tmp/tor-aar "$ROOT/app/libs"
unzip -o -q /tmp/tor.aar classes.jar -d /tmp/tor-aar
cp /tmp/tor-aar/classes.jar "$ROOT/app/libs/tor-android-api.jar"

# We ship our own org.torproject.jni.TorService source (same package, one
# API-26 compatibility fix — see the file header), so the upstream class and
# its inner classes must be removed from the jar or dex packaging fails with
# duplicate classes. Fails loudly if the expected entries disappear.
zip -d "$ROOT/app/libs/tor-android-api.jar" 'org/torproject/jni/TorService*.class'

# The AAR's classes are compiled at class-file version 68 (JDK 24), which
# javac rejects once our own TorService.java forces it to read jtorctl's
# classes from the classpath ("wrong version 68.0, should be 61.0").
# kotlinc and d8 accept them either way; nothing in these20 simple classes
# uses post-Java-17 features, so rewrite the version bytes to 61.
python3 - "$ROOT/app/libs/tor-android-api.jar" <<'PYEOF'
import struct, sys, zipfile

path = sys.argv[1]
fixed = 0
with zipfile.ZipFile(path, "r") as zin:
    items = [(info, zin.read(info.filename)) for info in zin.infolist()]
with zipfile.ZipFile(path, "w") as zout:
    for info, data in items:
        if info.filename.endswith(".class") and data[:4] == b"\xca\xfe\xba\xbe":
            major = struct.unpack(">H", data[6:8])[0]
            if major > 61:
                data = data[:6] + struct.pack(">H", 61) + data[8:]
                fixed += 1
        zout.writestr(info, data)
if fixed == 0:
    sys.exit("patch-jar-version: no classes above version 61 found — layout changed?")
print(f"tor-android-api.jar: lowered class-file version of {fixed} classes to 61")
PYEOF

for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "$ROOT/app/src/main/jniLibs/$abi"
  unzip -o -q /tmp/tor.aar "jni/$abi/libtor.so" -d /tmp/tor-aar
  cp "/tmp/tor-aar/jni/$abi/libtor.so" "$ROOT/app/src/main/jniLibs/$abi/libtor.so"
done

# TorService runs tor_run_main() twice per start (verify + real) and
# pt_free_all() leaks unconfigured_proxies_n across that boundary, which
# aborts the process on the second run as soon as a ClientTransportPlugin
# exists (our obfs4 torrc). Make pt_free_all() a no-op — see the header of
# patch-libtor.py for the full analysis. Guarded byte-for-byte; runs on the
# already sha256-verified AAR contents.
python3 "$ROOT/scripts/patch-libtor.py" \
  "$ROOT/app/src/main/jniLibs/arm64-v8a/libtor.so" \
  "$ROOT/app/src/main/jniLibs/armeabi-v7a/libtor.so" \
  "$ROOT/app/src/main/jniLibs/x86_64/libtor.so"

# --- Refresh obfs4 bridge lines (best-effort) --------------------------------
# The committed bridges.txt is only a fallback: stale bridge lines are the
# usual reason bootstrap never completes. We prepend freshly collected,
# TCP-tested obfs4 bridges (community hourly collector — bridge addresses
# are public Tor Project data) plus whatever BridgeDB serves this IP, keep
# the committed list behind them, and do NOT fail the build if every source
# is unreachable.
BRIDGES="$ROOT/app/src/main/assets/tor/bridges.txt"
tmp="$(mktemp)"
grab_valid() { # stdin -> append lines matching the strict obfs4 format
  python3 -c '
import re, sys
pat = re.compile(r"obfs4 \d{1,3}(?:\.\d{1,3}){3}:\d{1,5} [0-9A-F]{40} cert=[A-Za-z0-9+/=]+ iat-mode=[01]")
for line in sys.stdin:
    line = line.strip()
    if pat.match(line):
        print(line)
'
}
curl -fsSL --max-time 25 -A "$UA" \
  "https://raw.githubusercontent.com/center2055/OnionHop-Bridges-Collector/main/bridge/obfs4_tested.txt" \
  2>/dev/null | grab_valid >> "$tmp" || true
curl -fsSL --max-time 25 -A "$UA" \
  "https://bridges.torproject.org/bridges?transport=obfs4" \
  2>/dev/null | python3 -c '
import html, re, sys
pat = re.compile(r"obfs4 \d{1,3}(?:\.\d{1,3}){3}:\d{1,5} [0-9A-F]{40} cert=[A-Za-z0-9+/=]+ iat-mode=[01]")
for m in pat.finditer(html.unescape(sys.stdin.read())):
    print(m.group(0))
' >> "$tmp" || true
sort -u "$tmp" -o "$tmp"
n_fresh="$(wc -l < "$tmp" | tr -d " ")"
if [ "$n_fresh" -ge 5 ]; then
  { head -n 12 "$tmp"; cat "$BRIDGES"; } | awk "NF && !seen[\$0]++" > "$BRIDGES.new"
  mv "$BRIDGES.new" "$BRIDGES"
  echo "bridges.txt: prepended up to 12 fresh obfs4 lines ($n_fresh collected)"
else
  echo "bridges.txt: only $n_fresh fresh lines from mirrors; keeping committed list" >&2
fi
rm -f "$tmp"

echo "Tor artifacts:"
ls -la "$ROOT/app/libs/tor-android-api.jar" "$ROOT"/app/src/main/jniLibs/*/*.so
