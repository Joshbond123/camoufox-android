#!/usr/bin/env bash
# Runs each instrumentation test class in its OWN connectedDebugAndroidTest
# invocation so a crashing class cannot kill the remaining ones, and captures
# diagnostics when a class fails.
#
# Every class is attempted even after a failure (rc aggregates), so one
# broken class cannot hide results from the others.
#
# Live forensics: every app process is SIGKILLed ~7.5s after start with no
# trace in logcat (no lmkd, no am_kill for main, no kernel OOM). A background
# watcher therefore attaches strace (adb root) to the main pid the moment it
# appears and traces only kill/tgkill/tkill/pidfd_send_signal/exit_group —
# enough to distinguish a self-kill from an external killer.
#
# NOTE: invoked as a single command by android-emulator-runner (it executes
# `script:` line-by-line, so the whole flow must live in this file).
set -u

# Best effort: root adbd so strace + dmesg work (google_apis/default images
# allow adb root; ignore failure on user images).
adb root >/dev/null 2>&1 || true
adb wait-for-device >/dev/null 2>&1 || true

mkdir -p crash-logs

rc=0
for cls in \
  com.camoufox.browser.LauncherSmokeTest \
  com.camoufox.browser.privacy.TorTunnelTest \
  com.camoufox.browser.privacy.WarpTunnelTest \
  com.camoufox.browser.privacy.CombinedTunnelTest
do
  short="${cls##*.}"
  echo "=== connectedDebugAndroidTest: $cls ==="
  # Per-class clean buffers so the failure dump only contains this window.
  adb logcat -c || true
  adb shell dmesg -c >/dev/null 2>&1 || true

  # Watcher: attach strace to the app's main process as soon as it exists.
  # (The main process is the lowest-pid process whose NAME equals the package
  # exactly; :service children have a colon suffix and are excluded.)
  WATCH_LOG="crash-logs/watch-$short.txt"
  (
    attached=""
    STRACE_JOB=""
    # Log whether strace even exists — last run produced no strace file and
    # the failure was silent (stderr went to /dev/null).
    if adb shell "command -v strace" >/dev/null 2>&1; then
      echo "$(date +%s.%N) strace present" >> "$WATCH_LOG"
    else
      echo "$(date +%s.%N) strace MISSING" >> "$WATCH_LOG"
    fi
    for _ in $(seq 1 1200); do   # up to ~300s (first gradle run builds APKs)
      # pidof matches /proc cmdline exactly: the main process is
      # "com.camoufox.browser", :service children have a colon suffix and
      # are not matched; -s returns the first (lowest-pid = main) hit.
      pid=$(adb shell pidof -s com.camoufox.browser 2>/dev/null | tr -d '\r' | awk '{print $1}')
      if [ -n "$pid" ] && [ -z "$attached" ]; then
        echo "$(date +%s.%N) attached pid=$pid" >> "$WATCH_LOG"
        adb shell "strace -f -tt -e trace=kill,tgkill,tkill,pidfd_send_signal,exit_group -o /data/local/tmp/strace-$short.log -p $pid" \
          >> "crash-logs/strace-$short.err" 2>&1 &
        STRACE_JOB=$!
        attached=$pid
      fi
      if [ -n "$attached" ] && [ -z "$pid" ]; then
        echo "$(date +%s.%N) gone pid=$attached" >> "$WATCH_LOG"
        break
      fi
      sleep 0.25
    done
    [ -n "$STRACE_JOB" ] && kill "$STRACE_JOB" >/dev/null 2>&1 || true
    if adb pull "/data/local/tmp/strace-$short.log" "crash-logs/strace-$short.log" >> "$WATCH_LOG" 2>&1; then
      echo "$(date +%s.%N) strace pulled" >> "$WATCH_LOG"
    else
      echo "$(date +%s.%N) strace pull FAILED" >> "$WATCH_LOG"
    fi
  ) &
  WATCH_PID=$!

  if ! ./gradlew --no-daemon connectedDebugAndroidTest \
      -Pandroid.testInstrumentationRunnerArguments.class="$cls"; then
    # Give the watcher a moment to observe the death + pull strace output.
    sleep 3
    kill "$WATCH_PID" >/dev/null 2>&1 || true
    wait "$WATCH_PID" 2>/dev/null || true
    # -b all: default buffers hide the events buffer, which is where
    # am_kill/lmkd decisions land when the app process is SIGKILLed.
    adb logcat -d -b all -v threadtime > "crash-logs/logcat-$short.txt" 2>&1 || true
    # Post-mortem for silent SIGKILLs:
    #  - unfiltered exit-info: ApplicationExitInfo (API 30+) records the
    #    death reason/signal AMS saw; the package filter has come back
    #    empty, so dump everything and filter later.
    #  - dropbox: system keeps data_app_crash / native_crash entries.
    #  - dmesg: kernel OOM lines (root-capable after `adb root` above).
    adb shell dumpsys activity exit-info > "crash-logs/exit-info-$short.txt" 2>&1 || true
    adb shell dumpsys dropbox --print > "crash-logs/dropbox-$short.txt" 2>&1 || true
    adb shell dmesg > "crash-logs/dmesg-$short.txt" 2>&1 || true
    echo "::error::instrumentation failed for $cls (crash-logs/logcat-$short.txt captured)"
    rc=1
  else
    # Success: still stop the watcher cleanly.
    sleep 3
    kill "$WATCH_PID" >/dev/null 2>&1 || true
    wait "$WATCH_PID" 2>/dev/null || true
    adb pull "/data/local/tmp/strace-$short.log" "crash-logs/strace-$short.log" >/dev/null 2>&1 || true
  fi
done
exit $rc
