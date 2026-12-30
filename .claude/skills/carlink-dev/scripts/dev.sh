#!/usr/bin/env bash
# CarLink dev loop: build, test, install and screenshot on the EMULATOR only.
#
#   dev.sh build            debug APK with CarPlay authentication (local files, never committed)
#   dev.sh test             all unit-test suites (app, carlink-core, both engines) + resource collision check
#   dev.sh install          install the debug APK on the emulator and launch CarLink
#   dev.sh shot <name>      screenshot the emulator to /tmp/carlink-shots/<name>.png
#   dev.sh size <WxH> [dpi] resize the emulator screen (e.g. 1080x2400 420 for a phone; "reset")
#   dev.sh logs             CarLink/engine log lines since the last install
#   dev.sh build-release    the shrunk (R8) release APK; signed with the debug key unless ANDROID_KEYSTORE_* is set
#   dev.sh install-release  install the release APK (package com.carlink.app) and launch it
#
# The emulator is the default target. The user's tablet (192.168.10.103:5555) may be used for live
# connection testing (permission given 2026-10-09): pass CARLINK_TARGET=tablet explicitly.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../../.." && pwd)"
SERIAL="${CARLINK_EMULATOR:-emulator-5560}"
TABLET="${CARLINK_TABLET:-192.168.10.103:5555}" # wireless debugging moves the port; set CARLINK_TABLET=ip:port
[ "${CARLINK_TARGET:-}" = tablet ] && SERIAL="$TABLET"

# One Gradle build on the machine at a time: parallel worktrees ran it out of RAM (2026-11-18).
# Skipped when a parent already holds the lock (flock ... dev.sh test), which would deadlock.
GRADLE_LOCK=(flock /tmp/carlink-gradle.lock)
p=$PPID
while [ "${p:-1}" -gt 1 ]; do
    if tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | grep -q carlink-gradle.lock; then GRADLE_LOCK=(); break; fi
    p=$(awk '{print $4}' "/proc/$p/stat" 2>/dev/null || echo 1)
done
ADB="$HOME/android-sdk/platform-tools/adb"
APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
PKG="com.carlink.app.hudtest"
RELEASE_APK="$ROOT/app/build/outputs/apk/release/app-universal-release.apk" # next to app-<abi>-release.apk
RELEASE_PKG="com.carlink.app"
SHOTS="/tmp/carlink-shots"
export ANDROID_HOME="$HOME/android-sdk"
export ANDROID_SDK_ROOT="$HOME/android-sdk"  # Gradle refuses to configure when the two disagree (the shell sets /opt/android-sdk).
# The debug key lives in ~/.android. AGP looks in $XDG_CONFIG_HOME/.android first when that is set, and makes a new
# key there, so test builds would be signed differently and not install over earlier ones.
export ANDROID_USER_HOME="${ANDROID_USER_HOME:-$HOME/.android}"

case "$SERIAL" in emulator-*|"$TABLET") ;; *) echo "refusing unknown target $SERIAL" >&2; exit 2 ;; esac
adb_e() { "$ADB" -s "$SERIAL" "$@"; }

ensure_emulator() {
  if ! adb_e get-state >/dev/null 2>&1; then
    echo "emulator $SERIAL is not running; start it with:" >&2
    echo "  ~/android-sdk/emulator/emulator -avd carlink_headunit -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -port ${SERIAL#emulator-} &" >&2
    exit 3
  fi
}

cmd="${1:-}"; shift || true
case "$cmd" in
  build)
    cd "$ROOT"
    auth=()
    [ -f "$HOME/.carlink-private/offline-mfi/identity.pk8" ] && auth=(env DIPLAY_AUTH_ASSETS_DIR="$HOME/.carlink-private")
    "${auth[@]}" "${GRADLE_LOCK[@]}" ./gradlew --no-daemon -q :app:assembleDebug
    echo "built $APK"
    ;;
  test)
    cd "$ROOT"
    python3 -I scripts/resource_collisions.py --check
    "${GRADLE_LOCK[@]}" ./gradlew --no-daemon -q --continue :app:testDebugUnitTest :carlink-core:testDebugUnitTest :androidauto:testGithubDebugUnitTest \
      :carplay-shared:testDebugUnitTest :carplay-common:testDebugUnitTest
    echo "all tests passed"
    ;;
  build-release)
    # The release build as it ships (R8, no debuggable flag, arm ABIs only; add
    # -Pcarlink.emulatorAbi=true via CARLINK_GRADLE_ARGS for the emulator). Without a release
    # keystore in ANDROID_KEYSTORE_*, it is signed with the local debug key: for testing only.
    cd "$ROOT"
    auth=()
    [ -f "$HOME/.carlink-private/offline-mfi/identity.pk8" ] && auth=(DIPLAY_AUTH_ASSETS_DIR="$HOME/.carlink-private")
    sign=()
    if [ -z "${ANDROID_KEYSTORE_PATH:-}" ]; then
      sign=(ANDROID_KEYSTORE_PATH="$HOME/.android/debug.keystore" ANDROID_KEYSTORE_PASSWORD=android
            ANDROID_KEY_ALIAS=androiddebugkey ANDROID_KEY_PASSWORD=android)
    fi
    # Lint vital is skipped: this is a test build, and it doubles the build time.
    # The universal APK and one per ABI, as released (scripts/release.sh).
    rm -f "$ROOT"/app/build/outputs/apk/release/*.apk
    env "${auth[@]}" "${sign[@]}" "${GRADLE_LOCK[@]}" ./gradlew --no-daemon -q :app:assembleRelease -x lintVitalAnalyzeRelease \
      -Pcarlink.abiSplits=true ${CARLINK_GRADLE_ARGS:-}
    ls -l "$ROOT"/app/build/outputs/apk/release/*.apk | awk '{print $5, $9}'
    echo "built release $RELEASE_APK"
    ;;
  install-release)
    ensure_emulator
    if adb_e shell pm path "$PKG" 2>/dev/null | grep -q package:; then
      echo "note: the debug build ($PKG) is also installed; both react to USB plugs and Bluetooth." >&2
      echo "      For a clean release test, uninstall it first: adb -s $SERIAL uninstall $PKG" >&2
    fi
    adb_e install -r "$RELEASE_APK" | tail -1
    adb_e logcat -c
    adb_e shell am start -n "$RELEASE_PKG/com.carlink.app.ui.HomeActivity" >/dev/null
    echo "launched release on $SERIAL"
    ;;
  install)
    ensure_emulator
    adb_e install -r "$APK" | tail -1
    adb_e logcat -c
    adb_e shell am start -n "$PKG/com.carlink.app.ui.HomeActivity" >/dev/null
    echo "launched on $SERIAL"
    ;;
  shot)
    ensure_emulator
    mkdir -p "$SHOTS"
    sleep "${CARLINK_SHOT_DELAY:-1}"
    adb_e exec-out screencap -p > "$SHOTS/${1:-shot}.png"
    echo "$SHOTS/${1:-shot}.png"
    ;;
  size)
    ensure_emulator
    if [ "${1:-}" = reset ]; then adb_e shell wm size reset; adb_e shell wm density reset
    else adb_e shell wm size "$1"; [ -n "${2:-}" ] && adb_e shell wm density "$2"; fi
    ;;
  logs)
    ensure_emulator
    adb_e logcat -d -v time | grep -iE "CarLink|xcertplay|DiPlay|openheadunit|AndroidRuntime|FATAL" | tail -"${1:-80}"
    ;;
  *) sed -n '2,14p' "$0"; exit 1 ;;
esac
