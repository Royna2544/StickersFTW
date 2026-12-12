#!/usr/bin/env bash
# Run on a booted, disposable AVD. Never select an attached physical phone.
set -euo pipefail
cd "$(dirname "$0")/../.."
serial="${ANDROID_SERIAL:-$(adb -e get-serialno)}"
[[ "$serial" == emulator-* && "$(adb -s "$serial" shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]] ||
  { echo "Select an Android emulator with ANDROID_SERIAL." >&2; exit 1; }
[[ "$(adb -s "$serial" shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] ||
  { echo "Wait for the emulator to finish booting." >&2; exit 1; }

python3 -B tools/mock_botserver/test_server.py
bash gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb -s "$serial" install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s "$serial" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk

# Own the server for this run. Never send controls to an existing listener.
python3 -B tools/mock_botserver/server.py &
server_pid=$!
trap 'kill "$server_pid" 2>/dev/null || true' EXIT
ready=false
for attempt in {1..50}; do
  kill -0 "$server_pid"
  if curl --noproxy "*" -fsS http://127.0.0.1:8080/v1/bot 2>/dev/null | grep -q mock_ftw_bot; then ready=true; break; fi
  sleep 0.1
done
"$ready" || { echo "Mock failed to start." >&2; exit 1; }
kill -0 "$server_pid"

# Keep the test reachable even while the AVD's virtual network is offline.
adb -s "$serial" reverse --no-rebind tcp:18080 tcp:8080
trap 'adb -s "$serial" reverse --remove tcp:18080 || true; kill "$server_pid" 2>/dev/null || true' EXIT
pkg=com.royna.stickersftw
classes="$pkg.MockBotServerFlowTest,$pkg.data.PartialImportInstrumentedTest,$pkg.PackOperationNotificationTest,$pkg.ui.screens.PackFreshnessUiTest"
log=app/build/mock-avd-results.txt
adb -s "$serial" shell am instrument -w --no-window-animation \
  -e mockBotServer true -e class "$classes" \
  com.royna.ftw.test/androidx.test.runner.AndroidJUnitRunner | tee "$log"
grep -Eq '^OK \([1-9][0-9]* tests?\)' "$log"
