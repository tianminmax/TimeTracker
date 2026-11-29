#!/bin/bash
# Run the minified APK on a disposable Android test device.

set -eu

ADB_BIN=$(command -v adb)

# Every adb call is bounded: a wedged emulator must fail the job fast with a
# visible step trace, not sit silent until the 30 min step timeout (#313).
adb() { timeout "${ADB_TIMEOUT:-90}" "$ADB_BIN" "$@"; }
step() { echo "[smoke $(date -u +%H:%M:%S)] $*"; }

PKG=app.timetracker.android
APK=${1:-}
SMOKE_SECONDS=${SMOKE_SECONDS:-60}
LOGCAT_OUT=${LOGCAT_OUT:-mobile/build/release-smoke-logcat.log}

if [ -z "${ANDROID_HOME:-}" ]; then
    echo "\$ANDROID_HOME needs to be set" >&2
    exit 1
fi

# The release variant must really be minified, otherwise this proves nothing.
# Tie the mapping to the APK under test: derive it from the APK's `build/` root
# (the default Gradle outputs tree), or accept it explicitly via MAPPING.
if [ -z "$APK" ]; then
    ./gradlew :mobile:assembleStandardRelease -x lintVitalStandardRelease
    APK=mobile/build/outputs/apk/standard/release/mobile-standard-release-unsigned.apk
    MAPPING=${MAPPING:-mobile/build/outputs/mapping/standardRelease/mapping.txt}
else
    MAPPING=${MAPPING:-}
    case "$APK" in
        */build/outputs/apk/*)
            MAPPING=${MAPPING:-${APK%%/outputs/apk/*}/outputs/mapping/standardRelease/mapping.txt}
            ;;
    esac
fi
[ -f "$APK" ] || { echo "No APK at $APK" >&2; exit 1; }
if [ -z "$MAPPING" ] || [ ! -s "$MAPPING" ]; then
    echo "No R8 mapping.txt (looked at '${MAPPING:-<unset>}'): the APK under test was not minified, or pass MAPPING=/path/to/mapping.txt" >&2
    exit 1
fi

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
keytool -genkeypair -keystore "$tmp/smoke.jks" -alias smoke -keyalg RSA -keysize 2048 \
    -validity 2 -storepass android -keypass android -dname "CN=aw-android release smoke" >/dev/null

zipalign=$(find "$ANDROID_HOME/build-tools" -name zipalign -print | sort -V | tail -n 1)
apksigner=$(find "$ANDROID_HOME/build-tools" -name apksigner -print | sort -V | tail -n 1)
[ -n "$zipalign" ] || { echo "zipalign not found under $ANDROID_HOME/build-tools" >&2; exit 1; }
[ -n "$apksigner" ] || { echo "apksigner not found under $ANDROID_HOME/build-tools" >&2; exit 1; }
"$zipalign" -p 4 "$APK" "$tmp/aligned.apk"
"$apksigner" sign --ks "$tmp/smoke.jks" --ks-key-alias smoke \
    --ks-pass pass:android --key-pass pass:android "$tmp/aligned.apk"

step "install"
ADB_TIMEOUT=300 adb install "$tmp/aligned.apk"
adb shell appops set "$PKG" android:get_usage_stats allow
step "launch"
adb shell am start -W -n "$PKG/net.activitywatch.android.MainActivity"

mkdir -p "$(dirname "$LOGCAT_OUT")"
deadline=$(( $(date +%s) + SMOKE_SECONDS ))
while [ "$(date +%s)" -lt "$deadline" ]; do
    app_pid=$(adb shell pidof "$PKG" | tr -d '\r')
    if [ -n "$app_pid" ]; then
        adb logcat -d --pid="$app_pid" -v threadtime > "$LOGCAT_OUT"
        if grep -q "Finished processing events" "$LOGCAT_OUT"; then
            adb shell uiautomator dump /data/local/tmp/timetracker-smoke.xml >/dev/null
            adb shell cat /data/local/tmp/timetracker-smoke.xml > "${LOGCAT_OUT%.log}-ui.xml"
            if grep -Eq 'Apps recorded:|No app sessions have been recorded for today yet\.' "${LOGCAT_OUT%.log}-ui.xml"; then
                echo "OK: minified release collected usage and rendered the native screen"
                exit 0
            fi
        fi
    fi
    sleep 2
done
echo "TimeTracker did not complete collection and render the native screen" >&2
exit 1