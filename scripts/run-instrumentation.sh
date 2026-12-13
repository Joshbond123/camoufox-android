#!/usr/bin/env bash
# Runs each instrumentation test class in its OWN connectedDebugAndroidTest
# invocation so a crashing class cannot kill the remaining ones, and captures
# adb logcat (while the emulator is still alive) when a class fails.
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
    # Post-mortem for silent SIGKILLs: ApplicationExitInfo (API 30+) records
    # the death reason/signal from AMS's point of view, and dmesg catches
    # kernel OOM-killer lines that the logcat kernel ring has already
    # overwritten by the time a test fails.
    adb shell dumpsys activity exit-info com.camoufox.browser \
      > "exit-info-$short.txt" 2>&1 || true
    adb shell dmesg > "dmesg-$short.txt" 2>&1 || true
    echo "::error::instrumentation failed for $cls (logcat-$short.txt captured)"
    rc=1
    break
  fi
done
exit $rc
