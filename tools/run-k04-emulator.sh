#!/usr/bin/env bash
set -euo pipefail

mode=${6:-}
if [[ $# -lt 5 || $# -gt 6 || $1 != --disposable || ! $2 =~ ^emulator-[0-9]+$ ||
      ( -n $mode && $mode != --persistent && $mode != --timing ) ]]; then
    echo "Usage: $0 --disposable emulator-PORT APP_APK TEST_APK NEW_EVIDENCE_DIR [--persistent|--timing]" >&2
    exit 2
fi

serial=$2
app_apk=$3
test_apk=$4
out=$5
app=com.kladde.app.debug
test_app="$app.test"
runner="$test_app/androidx.test.runner.AndroidJUnitRunner"
class=com.kladde.app.database.KladdeDatabaseIntegrationTest
adb=( "${ADB:-adb}" -s "$serial" )
prop() { "${adb[@]}" shell getprop "$1" | tr -d '\r'; }
setting() { "${adb[@]}" shell settings get global "$1" | tr -d '\r'; }

[[ -f "$app_apk" && -f "$test_apk" && ! -e "$out" ]]
[[ "$(prop ro.kernel.qemu)" == 1 && "$(prop ro.build.version.sdk)" == 37 ]]

check_installed_apk() {
    local package=$1 file=$2 path actual expected
    path=$("${adb[@]}" shell pm path "$package" | tr -d '\r')
    [[ $path == package:/data/app/*/base.apk && "$path" != *$'\n'* ]]
    path=${path#package:}
    actual=$("${adb[@]}" shell sha256sum "$path" | awk 'NR == 1 {print $1}')
    expected=$(shasum -a 256 "$file" | awk 'NR == 1 {print $1}')
    if [[ $actual != "$expected" ]]; then
        echo "Installed APK differs from the supplied APK for $package" >&2
        exit 1
    fi
    printf '%s %s\n' "$package" "$expected"
}

mkdir "$out"
{
    printf 'Android: %s\n' "$(prop ro.build.fingerprint)"
    printf 'ABI: %s\n' "$(prop ro.product.cpu.abi)"
    printf 'Page size: %s\n' "$("${adb[@]}" shell getconf PAGE_SIZE | tr -d '\r')"
    printf 'Airplane mode: %s; Wi-Fi: %s\n' "$(setting airplane_mode_on)" "$(setting wifi_on)"
    check_installed_apk "$app" "$app_apk"
    check_installed_apk "$test_app" "$test_apk"
} > "$out/environment.txt"

require_one_pass() {
    local report=$1
    grep -Eq 'OK \(1 test\)' "$report"
    grep -q '^INSTRUMENTATION_CODE: -1' "$report"
    if grep -Eq 'FAILURES|shortMsg=|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[1234]' "$report"; then
        return 1
    fi
}

run_method() {
    local method=$1 report=$2
    "${adb[@]}" shell am instrument -w -r -e class "$class#$method" "$runner" > "$out/$report.txt" 2>&1
    require_one_pass "$out/$report.txt"
    printf 'PASS %s\n' "$method"
}

run_method reopensUnicodeLinksAndSavedDayInStableOrderAndClosesReadersOnLock reopen-lock
run_method lockClosesRoomBeforeOtherResourcesAndConcurrentLockWaits concurrent-room-lock
run_method failedWriteRollsBackEntryRelationshipAndSearchAndTheNextWriteSucceeds rollback
run_method newerSchemaDoesNotOpenOrChangeOriginalFilesAndReportsUpdateRequired unsupported-schema
run_method missingExistingDatabaseIsNotCreated missing-existing
run_method checkedInV1SchemaCreatesAReadableEncryptedRoomFixture exported-v1
run_method lookupKeysFoldUnicodeWithoutChangingStoredSpelling unicode-case-fold

if [[ "$(setting airplane_mode_on)" == 1 && "$(setting wifi_on)" == 0 ]]; then
    run_method reopensUnicodeLinksAndSavedDayInStableOrderAndClosesReadersOnLock offline-reopen
fi

if [[ -z $mode ]]; then
    echo "Focused K04 runtime checks passed. Persistent phases were not requested."
    exit 0
fi

run_id=$(uuidgen | tr '[:upper:]' '[:lower:]')
printf 'Fixture: %s\n' "$run_id" >> "$out/environment.txt"
process_class=com.kladde.app.database.KladdeDatabaseProcessTest
pid_on_device() { "${adb[@]}" shell pidof "$app" | tr -d '\r'; }
pid_from_report() { sed -nE 's/.*K04_PID=([0-9]+).*/\1/p' "$1" | tail -1; }

stop_fixture() {
    "${adb[@]}" shell am force-stop "$app"
    for ((attempt = 0; attempt < 30; attempt++)); do
        [[ -z "$(pid_on_device || true)" ]] && return 0
        sleep 1
    done
    echo "Fixture process did not stop" >&2
    return 1
}

instrument_process() {
    local method=$1
    "${adb[@]}" shell am instrument -w -r \
        -e kladdeK04Fixture disposable -e kladdeK04RunId "$run_id" \
        -e class "$process_class#$method" "$runner"
}

process_phase() {
    local method=$1 report=$2 label=$3
    echo "Authenticate in the disposable emulator for $method."
    instrument_process "$method" > "$out/$report.txt" 2>&1
    require_one_pass "$out/$report.txt"
    grep -q "$label" "$out/$report.txt"
    [[ "$(pid_from_report "$out/$report.txt")" =~ ^[0-9]+$ ]]
}

cold_sample() {
    local before=$1 after=$2
    stop_fixture
    process_phase coldRead "$after" 'K04_PROGRESS_NS=[0-9].*K04_DURABLE_NS=[0-9]'
    [[ "$(pid_from_report "$out/$after.txt")" != "$(pid_from_report "$out/$before.txt")" ]]
}

process_phase seed persistent-seed K04_SEEDED
cold_sample persistent-seed cold-one
cold_sample cold-one cold-two
stop_fixture
echo "Authenticate in the disposable emulator for the interrupted write."
instrument_process interruptWrite > "$out/interrupted-write.txt" 2>&1 &
pending=$!
trap 'stop_fixture >/dev/null 2>&1 || true' EXIT
for ((attempt = 0; attempt < 120; attempt++)); do
    grep -q K04_TRANSACTION_PENDING "$out/interrupted-write.txt" && break
    kill -0 "$pending"
    sleep 1
done
grep -q K04_TRANSACTION_PENDING "$out/interrupted-write.txt"
staged_pid=$(pid_from_report "$out/interrupted-write.txt")
[[ "$staged_pid" =~ ^[0-9]+$ && "$staged_pid" == "$(pid_on_device)" ]]
stop_fixture
wait "$pending" || true
trap - EXIT
if grep -Eq 'OK \(1 test\)|K04_DURABLE_NS=' "$out/interrupted-write.txt"; then
    echo "The interruption did not stop a pending write." >&2
    exit 1
fi
cold_sample interrupted-write recovered

stop_fixture
process_phase denyMissingFile preserved-missing-file K04_MISSING_FILE_PRESERVED
stop_fixture
process_phase rejectInvalidBatch rejected-batch K04_BATCH_ROLLED_BACK

if [[ $mode == --timing ]]; then
    printf 'sample\tprogress_ns\tdurable_ns\n' > "$out/timing.tsv"
    previous=rejected-batch
    for ((sample = 1; sample <= 10; sample++)); do
        report="timing-$sample"
        cold_sample "$previous" "$report"
        awk -v sample="$sample" '
            /K04_PROGRESS_NS=/ {
                for (i=1; i<=NF; i++) {
                    if ($i ~ /^K04_PROGRESS_NS=[0-9]+$/) { split($i, field, "="); progress=field[2] }
                    if ($i ~ /^K04_DURABLE_NS=[0-9]+$/) { split($i, field, "="); durable=field[2] }
                }
            }
            END {
                if (progress == "" || durable == "" || progress > durable) exit 1
                printf "%d\t%s\t%s\n", sample, progress, durable
            }
        ' "$out/$report.txt" >> "$out/timing.tsv"
        previous=$report
    done
    [[ $(wc -l < "$out/timing.tsv") -eq 11 ]]
fi

echo "Persistent K04 runtime checks passed. Review raw evidence and complete the remaining captures and controls."
