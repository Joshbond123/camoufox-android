#!/usr/bin/env bash
# Runs each instrumentation test class in its OWN connectedDebugAndroidTest
# invocation so a crashing class cannot kill the remaining ones, and captures
# diagnostics when a class fails.
#
# Every class is attempted even after a failure (rc aggregates), so one
# broken class cannot hide results from the others.
#
# Live forensics (kept after the fix): the silent ~7.5s SIGKILL was
# caused by the helper processes booting a second main-type Gecko — the
# profile-lock loser (ProfileUnlockerAndroid) SIGKILLed the real main.
# CamoufoxApp now boots Gecko only in the main process; the watcher below
# remains as proof/coverage: strace (adb root, filter=kill/tgkill/tkill/
# exit_group) attaches to the main pid, every :service child, system_server
# and lmkd, so any future external kill shows up in crash-logs/.
#
# NOTE: invoked as a single command by android-emulator-runner (it executes
# `script:` line-by-line, so the whole flow must live in this file).
set -u

# Best effort: root adbd so strace + dmesg work (google_apis/default images
# allow adb root; ignore failure on user images).
adb root >/dev/null 2>&1 || true
adb wait-for-device >/dev/null 2>&1 || true

mkdir -p crash-logs

# Pre-grant VPN consent through the system AppOp (environment grant — the
# tests still assert a real VpnService.prepare()==null and a live tunnel).
# The system ConfirmDialog resolves its caller with getCallingPackage(),
# which is null when the consent intent is fired from a non-activity
# context, so the dialog self-finishes immediately (Vpn.prepare(null, null)
# returns true "for backward compatibility") and no grant ever happens.
# OP_ACTIVATE_VPN is exactly the pre-consent path Vpn.prepare() consults
# (isVpnPreConsented / isVpnUserPreConsented on API 35 / API 26), so
# allowing it makes prepare() return null up front — no dialog needed.
grant_vpn_appop() {
  echo "--- grant_vpn_appop ---"
  adb shell appops set com.camoufox.browser android:activate_vpn allow 2>&1 \
    || adb shell appops set com.camoufox.browser activate_vpn allow 2>&1 \
    || echo "appops set FAILED"
  # Verification (visible in the job log): must read "mode=allow".
  adb shell appops get com.camoufox.browser android:activate_vpn 2>&1 \
    || adb shell appops get com.camoufox.browser 2>&1 | grep -i activate || true
  echo "--- end grant_vpn_appop ---"
}

TRACE_FILTER="kill,tgkill,tkill,exit_group"

rc=0
for cls in \
  com.camoufox.browser.LauncherSmokeTest \
  com.camoufox.browser.privacy.TorTunnelTest \
  com.camoufox.browser.privacy.WarpTunnelTest \
  com.camoufox.browser.privacy.CombinedTunnelTest
do
  short="${cls##*.}"
  echo "=== connectedDebugAndroidTest: $cls ==="
  # connectedDebugAndroidTest UNINSTALLS the app + test APKs when it
  # finishes, so a grant from a previous step is gone by the next class
  # ("No UID for com.camoufox.browser"). Install first, grant the AppOp,
  # then run tests: our install makes the task's own install up-to-date,
  # so nothing wipes the grant before the instrumentation starts.
  ./gradlew --no-daemon installDebug installDebugAndroidTest || true
  grant_vpn_appop
  # Per-class clean buffers so the failure dump only contains this window.
  adb logcat -c || true
  adb shell dmesg -c >/dev/null 2>&1 || true

  # Watcher: attach strace to main + system_server + lmkd + every camoufox
  # process as soon as it exists; detach + pull when main disappears.
  WATCH_LOG="crash-logs/watch-$short.txt"
  (
    attached=""
    first_child=""
    declare -a JOBS=()
    attach_one() {
      # $1 = pid, $2 = label
      local p="$1" label="$2"
      adb shell "strace -f -tt -e trace=$TRACE_FILTER -o /data/local/tmp/strace-$short-$label.log -p $p" \
        >> "crash-logs/strace-$short-$label.err" 2>&1 &
      JOBS+=($!)
      echo "$(date +%s.%N) attached pid=$p label=$label" >> "$WATCH_LOG"
    }
    if adb shell "command -v strace" >/dev/null 2>&1; then
      echo "$(date +%s.%N) strace present" >> "$WATCH_LOG"
    else
      echo "$(date +%s.%N) strace MISSING" >> "$WATCH_LOG"
    fi
    for _ in $(seq 1 1200); do   # up to ~300s (first gradle run builds APKs)
      # Main = lowest-pid process whose cmdline equals the package exactly.
      pid=$(adb shell pidof -s com.camoufox.browser 2>/dev/null | tr -d '\r' | awk '{print $1}')
      if [ -n "$pid" ] && [ -z "$attached" ]; then
        attached=$pid
        attach_one "$pid" "main"
        # System suspects — exist already; strace them for the same window.
        ss=$(adb shell pidof -s system_server 2>/dev/null | tr -d '\r' | awk '{print $1}')
        [ -n "$ss" ] && attach_one "$ss" "system_server"
        lm=$(adb shell pidof -s lmkd 2>/dev/null | tr -d '\r' | awk '{print $1}')
        [ -n "$lm" ] && attach_one "$lm" "lmkd"
        echo "$(date +%s.%N) camoufox pids: $(adb shell pidof com.camoufox.browser 2>/dev/null | tr -d '\r')" >> "$WATCH_LOG"
      fi
      if [ -n "$attached" ]; then
        # Attach to any NEW camoufox :service children (crashhelper, tabs…)
        # as they appear — each gets its own strace file. pidof only matches
        # the exact main cmdline, so scan /proc/*/cmdline directly.
        for cp in $(adb shell 'for d in /proc/[0-9]*; do
                      if tr "\0" " " < "$d/cmdline" 2>/dev/null | grep -q "^com.camoufox.browser"; then
                        echo "${d#/proc/}"
                      fi
                    done' 2>/dev/null | tr -d '\r'); do
          if [ "$cp" != "$attached" ] && ! grep -q "label=proc$cp$" "$WATCH_LOG" 2>/dev/null; then
            # The FIRST child (crashhelper, lowest pid) is the one that calls
            # kill(main, SIGKILL) at ~7.5s — debuggerd needs exclusive ptrace,
            # so do NOT strace it; dump its Java+native backtraces every
            # second instead (run32 proved the kill; run33 names the method).
            if [ -z "$first_child" ]; then
              first_child=$cp
              echo "$(date +%s.%N) first child pid=$cp (debuggerd, no strace)" >> "$WATCH_LOG"
              (
                n=0
                while [ -n "$first_child" ]; do
                  n=$((n+1))
                  adb shell "debuggerd -b $first_child" \
                    > "crash-logs/bt-$short-first-$n.txt" 2>&1 || true
                  sleep 1
                  m=$(adb shell pidof -s com.camoufox.browser 2>/dev/null | tr -d '\r' | awk '{print $1}')
                  [ -z "$m" ] && break
                done
                echo "$(date +%s.%N) backtrace loop done ($n dumps)" >> "$WATCH_LOG"
              ) &
              BT_PID=$!
            else
              attach_one "$cp" "proc$cp"
            fi
          fi
        done
        if [ -z "$pid" ]; then
          echo "$(date +%s.%N) gone pid=$attached" >> "$WATCH_LOG"
          break
        fi
      fi
      sleep 0.25
    done
    for j in "${JOBS[@]}"; do kill "$j" >/dev/null 2>&1 || true; done
    [ -n "${BT_PID:-}" ] && kill "$BT_PID" >/dev/null 2>&1 || true
    # Pull every strace output that made it to the device.
    adb shell "ls /data/local/tmp/strace-$short-*.log" 2>/dev/null | tr -d '\r' | while read -r remote; do
      [ -n "$remote" ] || continue
      base=$(basename "$remote")
      adb pull "$remote" "crash-logs/$base" >> "$WATCH_LOG" 2>&1 \
        && echo "$(date +%s.%N) pulled $base" >> "$WATCH_LOG" \
        || echo "$(date +%s.%N) pull FAILED $base" >> "$WATCH_LOG"
    done
  ) &
  WATCH_PID=$!

  # Belt-and-braces: re-apply after each gradle (re)install — a same-uid
  # replace keeps AppOps, but this is cheap and makes the grant order-
  # independent of which class runs first.
  grant_vpn_appop

  if ! ./gradlew --no-daemon connectedDebugAndroidTest \
      -Pandroid.testInstrumentationRunnerArguments.class="$cls"; then
    # Give the watcher a moment to observe the death + pull strace output.
    sleep 5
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
    sleep 5
    kill "$WATCH_PID" >/dev/null 2>&1 || true
    wait "$WATCH_PID" 2>/dev/null || true
  fi
done
exit $rc
