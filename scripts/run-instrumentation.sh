#!/usr/bin/env bash
# Runs each instrumentation test class in its OWN connectedDebugAndroidTest
# invocation so a crashing class cannot kill the remaining ones, and captures
# adb logcat (while the emulator is still alive) when a class fails.
#
# Every class is attempted even after a failure (rc aggregates), so one
# broken class cannot hide results from the others.
#
# NOTE: invoked as a single command by android-emulator-runner (it executes
# `script:` line-by-line, so the whole flow must live in this file).
set -u

rc=0
for cls in \
  com.camoufox.browser.LauncherSmokeTest \
  com.camoufox.browser.privacy.TorTunnelTest \
  com.camoufox.browser.privacy.WarpTunnelTest \
  com.camoufox.browser.privacy.CombinedTunnelTest
do
  echo "=== connectedDebugAndroidTest: $cls ==="
  if ! ./gradlew --no-daemon connectedDebugAndroidTest \
      -Pandroid.testInstrumentationRunnerArguments.class="$cls"; then
    short="${cls##*.}"
    # -b all: default buffers hide the events buffer, which is where
    # am_kill/lmkd decisions land when the app process is SIGKILLed.
    adb logcat -d -b all -v threadtime > "logcat-$short.txt" 2>&1 || true
    # Post-mortem for silent SIGKILLs:
    #  - unfiltered exit-info: ApplicationExitInfo (API 30+) records the
    #    death reason/signal AMS saw; the package filter has come back
    #    empty, so dump everything and filter later.
    #  - dropbox: system keeps data_app_crash / native_crash entries.
    #  - dmesg: kernel OOM lines (permission-willing).
    adb shell dumpsys activity exit-info > "exit-info-$short.txt" 2>&1 || true
    adb shell dumpsys dropbox --print > "dropbox-$short.txt" 2>&1 || true
    adb shell dmesg > "dmesg-$short.txt" 2>&1 || true
    echo "::error::instrumentation failed for $cls (logcat-$short.txt captured)"
    rc=1
  fi
done
exit $rc
