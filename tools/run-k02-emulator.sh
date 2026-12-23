#!/usr/bin/env bash
set -eu

if [[ $# != 4 || $1 != emulator-* ]]; then
    echo "Usage: $0 emulator-PORT APP_APK TEST_APK NEW_EVIDENCE_DIR" >&2
    exit 2
fi

serial=$1
app=com.kladde.app.compat
app_apk=$2
test_apk=$3
evidence=$4
adb=( "${ADB:-adb}" -s "$serial" )
runner="$app.test/com.kladde.app.compat.CompatRunner"

[[ "$("${adb[@]}" shell getprop ro.kernel.qemu)" == 1 ]]
[[ "$("${adb[@]}" shell getprop ro.build.version.sdk)" == 37 ]]
[[ "$("${adb[@]}" shell settings get global airplane_mode_on)" == 1 ]]
[[ "$("${adb[@]}" shell settings get global wifi_on)" == 0 ]]

mkdir "$evidence"
{
    "${adb[@]}" shell getprop ro.build.fingerprint
    "${adb[@]}" shell getprop ro.product.cpu.abi
    "${adb[@]}" shell getconf PAGE_SIZE
    shasum -a 256 "$app_apk" "$test_apk"
} > "$evidence/environment.txt"
"${adb[@]}" install -r "$app_apk" > "$evidence/install-app.txt"
"${adb[@]}" install -r "$test_apk" > "$evidence/install-test.txt"

instrument() {
    "${adb[@]}" shell am instrument -w -r \
        -e kladdeCompatPhase "$1" "$runner"
}

phase() {
    instrument "$1" > "$evidence/$2.txt" 2>&1
    grep -q 'kladdeCompatStatus=complete' "$evidence/$2.txt"
    grep -q '^INSTRUMENTATION_CODE: -1' "$evidence/$2.txt"
}

pid_for() {
    awk -F= '/kladdeCompatPid=/{pid=$2} END{print pid}' "$evidence/$1.txt"
}

phase cleanup cleanup-before
phase seed seed
"${adb[@]}" shell am force-stop "$app"
phase read cold-read
[[ -n "$(pid_for seed)" && -n "$(pid_for cold-read)" && "$(pid_for seed)" != "$(pid_for cold-read)" ]]
phase wrongInputs wrong-inputs
phase read populated-read
phase missingMedia missing-media

instrument interrupt > "$evidence/interrupted-transaction.txt" 2>&1 &
pending=$!
trap '"${adb[@]}" shell am force-stop "$app" >/dev/null 2>&1 || true' EXIT
for ((attempt = 0; attempt < 200; attempt++)); do
    grep -q 'kladdeCompatStatus=transaction-pending' "$evidence/interrupted-transaction.txt" && break
    kill -0 "$pending"
    sleep 0.1
done
grep -q 'kladdeCompatStatus=transaction-pending' "$evidence/interrupted-transaction.txt"
"${adb[@]}" shell am force-stop "$app"
wait "$pending" || true
if grep -q 'kladdeCompatStatus=complete' "$evidence/interrupted-transaction.txt"; then
    echo "Interruption test finished before the force-stop" >&2
    exit 1
fi
phase read recovered-read
phase cleanup cleanup-after

for ((run = 1; run <= 10; run++)); do
    phase roundTrip "sample-$run"
done
