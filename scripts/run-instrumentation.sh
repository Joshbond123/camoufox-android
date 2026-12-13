#!/usr/bin/env bash
# Run androidTest classes one-by-one so a crash in one class does not abort the
# whole emulator run (adb shell am instrument stops at the first crashing class).
# We aggregate the result and fail at the end if ANY class failed.
set -u

APK=${APK:-app/build/outputs/apk/debug/app-debug.apk}
TEST_APK=${TEST_APK:-app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk}
PKG=com.camoufox.browser

adb install -r "$APK" >/dev/null
adb install -r "$TEST_APK" >/dev/null

adb shell settings put global window_animation_scale 0 || true
adb shell settings put global transition_animation_scale 0 || true
adb shell settings put global animator_duration_scale 0 || true
adb shell input keyevent 82 >/dev/null || true

# Best effort: root adbd so we can dmesg + strace after a death (google_apis
# images support adb root; ignore failure on user images).
adb root >/dev/null 2>&1 || true
adb wait-for-device >/dev/null 2>&1 || true

CLASSES=(
  com.camoufox.browser.LauncherSmokeTest
  com.camoufox.browser.privacy.TorTunnelTest
  com.camoufox.browser.privacy.WarpTunnelTest
  com.camoufox.browser.privacy.CombinedTunnelTest
)

FAILED=0

for cls in "${CLASSES[@]}"; do
  short=${cls##*.}
  echo "=== Running $cls ==="
  # Clear buffers so each class's failure dump only contains its own window.
  adb logcat -c || true
  adb shell dmesg -c >/dev/null 2>&1 || true

  # Live process watcher: catch the app's main pid the moment it appears and
  # strace it (root) to capture kill/tgkill/exit_group syscalls — the silent
  # ~7.5s SIGKILL leaves no trace in logcat, so this is the only way to see
  # whether the signal comes from inside the process or from outside.
  WATCH_LOG=crash-logs/watch-$short.txt
  mkdir -p crash-logs
  (
    attached=""
    STRACE_JOB=""
    for _ in $(seq 1 600); do   # ~60s at 100ms + strace window
      pid=$(adb shell pidof -s "$PKG" 2>/dev/null | tr -d '\r' | awk '{print $1}')
      if [ -n "$pid" ] && [ -z "$attached" ]; then
        echo "$(date +%s.%N) attached pid=$pid" >> "$WATCH_LOG"
        # Trace only signal-sending + exit syscalls (cheap, bpf-filtered).
        adb shell "strace -f -tt -e trace=kill,tgkill,tkill,pidfd_send_signal,exit_group -o /data/local/tmp/strace-$short.log -p $pid" >/dev/null 2>&1 &
        STRACE_JOB=$!
        attached=$pid
      fi
      if [ -n "$attached" ] && [ -z "$pid" ]; then
        echo "$(date +%s.%N) gone pid=$attached" >> "$WATCH_LOG"
        break
      fi
      sleep 0.1
    done
    [ -n "$STRACE_JOB" ] && kill "$STRACE_JOB" >/dev/null 2>&1 || true
    adb pull "/data/local/tmp/strace-$short.log" "crash-logs/strace-$short.log" >/dev/null 2>&1 || true
  ) &
  WATCH_PID=$!

  adb shell am instrument -w -r \
    -e class "$cls" \
    $PKG.test/androidx.test.runner.AndroidJUnitRunner \
    > "instrumentation-$short.txt" 2>&1
  RC=$?

  # Give the watcher a moment to observe the death + pull strace output.
  sleep 3
  kill "$WATCH_PID" >/dev/null 2>&1 || true
  wait "$WATCH_PID" 2>/dev/null || true

  if [ "$RC" -ne 0 ]; then
    FAILED=1
    echo "!!! $cls FAILED (exit=$RC)"
    # Keep raw instrumentation output for the artifact.
    mkdir -p crash-logs
    cp "instrumentation-$short.txt" "crash-logs/instrumentation-$short.txt" 2>/dev/null || true
    # Capture full-buffer logcat per class so a wrap of the post-mortem dump
    # can't erase the death window; kernel ring via dmesg needs root (best effort).
    adb shell "logcat -b all -d" > "crash-logs/logcat-$short.txt" 2>/dev/null || true
    adb shell "dumpsys activity exit-info" > "crash-logs/exit-info-$short.txt" 2>/dev/null || true
    adb shell "dumpsys dropbox --print" > "crash-logs/dropbox-$short.txt" 2>/dev/null || true
    adb shell dmesg > "crash-logs/dmesg-$short.txt" 2>/dev/null || true
  else
    echo "OK: $cls"
  fi
done

exit $FAILED
