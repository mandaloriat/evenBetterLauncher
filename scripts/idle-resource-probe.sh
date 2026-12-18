#!/usr/bin/env bash
# Measures what the launcher costs at rest on the emulator: CPU time while Home sits idle with
# the screen on and off, and on the widget pages; memory; alarms, jobs and wake locks it holds.
# Report only: it never fails the build. Usage: idle-resource-probe.sh [report file]
set -uo pipefail
pkg=com.mandaloriat.betterlauncher.debug
out=${1:-/dev/null}
: > "$out"
log() { printf '%s\n' "$*" | tee -a "$out"; }
dev() { adb shell "$@" 2>/dev/null | tr -d '\r'; }

# CPU time of the launcher process in clock ticks (10 ms each), or -1 if it is not running.
ticks() {
    local pid
    pid=$(dev pidof "$pkg")
    if [[ -z "$pid" ]]; then echo -1; return; fi
    dev cat "/proc/$pid/stat" | awk '{ print $14 + $15 }'
}

measure() {
    local label=$1 seconds=$2 before after
    before=$(ticks)
    sleep "$seconds"
    after=$(ticks)
    if [[ $before -lt 0 || $after -lt 0 ]]; then
        log "$label: process not running"
    else
        log "$label: $(( (after - before) * 10 )) ms of CPU in ${seconds} s"
    fi
}

screen_has() { dev uiautomator dump /sdcard/probe.xml >/dev/null; dev cat /sdcard/probe.xml | grep -c "$1"; }

dev cmd role add-role-holder android.app.role.HOME "$pkg" >/dev/null
dev svc power stayon true
dev input keyevent KEYCODE_WAKEUP
dev am start -W -n "$pkg/app.olauncher.MainActivity" >/dev/null
sleep 15
log "== Idle cost of the launcher (emulator, API 29)"
measure "Home, screen on, idle" 45

read -r width height < <(dev wm size | awk -F'[ x]+' '/Physical/ { print $3, $4 }')
width=${width:-1080}
height=${height:-1920}
dev input swipe $(( width / 5 )) $(( height / 2 )) $(( width * 4 / 5 )) $(( height / 2 )) 150
sleep 3
log "Widget pages open after a right swipe: $( [[ $(screen_has 'Choose widget') -gt 0 ]] && echo yes || echo no )"
measure "Widget pages, screen on, idle" 20
dev input keyevent KEYCODE_BACK
sleep 2

dev input swipe $(( width / 2 )) $(( height * 3 / 4 )) $(( width / 2 )) $(( height / 4 )) 150
sleep 3
log "Memory with the drawer open: $(dev dumpsys meminfo "$pkg" | grep -m1 -E 'TOTAL( PSS)?:' | awk '{ print $2 }') kB"
dev input keyevent KEYCODE_HOME
sleep 2
log "Memory on Home: $(dev dumpsys meminfo "$pkg" | grep -m1 -E 'TOTAL( PSS)?:' | awk '{ print $2 }') kB"

dev svc power stayon false
dev input keyevent KEYCODE_SLEEP
sleep 5
measure "Home, screen off" 60
dev input keyevent KEYCODE_WAKEUP

uid=$(dev dumpsys package "$pkg" | grep -m1 -o 'userId=[0-9]*' | cut -d= -f2)
log "Scheduled jobs: $(dev dumpsys jobscheduler | grep -E '^ *JOB #' | grep -c "$pkg")"
log "Wake locks held: $(dev dumpsys power | sed -n '/Wake Locks:/,/^$/p' | grep -c "uid=${uid:-none}")"
log "Pending alarms:"
dev dumpsys alarm | sed -n '/Pending alarm batches/,/Next wake/p' | grep -A2 "$pkg" | head -12 | tee -a "$out"
exit 0
