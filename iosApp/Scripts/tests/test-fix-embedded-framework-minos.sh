#!/bin/bash
# Regression tests for ../fix-embedded-framework-minos.sh. Run: iosApp/Scripts/tests/test-fix-embedded-framework-minos.sh
#
# 1. Xcode's own test frameworks (XCTest, Testing, ...), which Xcode copies into the app only for a test run, must not
#    fail the build. Their slices legitimately disagree on minos (13.0 / 14.0), and they never reach the App Store.
#    Before the fix, every iPhone unit-test run stopped here ("XCTest.framework slices disagree on minos").
# 2. Our own frameworks are still checked: a plist/binary mismatch is fixed, and disagreeing slices still fail.
set -uo pipefail

script="$(cd "$(dirname "$0")/.." && pwd)/fix-embedded-framework-minos.sh"
platform_fw="$(xcrun --sdk iphonesimulator --show-sdk-platform-path)/Developer/Library/Frameworks"
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
failures=0

run_script() { # <Frameworks dir>
  TARGET_BUILD_DIR="$(dirname "$1")" FRAMEWORKS_FOLDER_PATH="$(basename "$1")" PLATFORM_NAME=iphonesimulator \
    CODE_SIGNING_ALLOWED=NO "$script" >"$work/out.txt" 2>&1
}

# A framework whose binary's minos is $2 (one slice) or "$2 $3" (two slices, arm64 + x86_64).
make_framework() { # <dir> <name> <minos> [<second-slice minos>] <plist MinimumOSVersion>
  local dir=$1 name=$2 min1=$3 min2=$4 plist_min=$5 fw="$1/$2.framework"
  mkdir -p "$fw"; echo 'int tuvora_test_symbol(void) { return 1; }' >"$work/x.c"
  xcrun -sdk iphonesimulator clang -dynamiclib -target "arm64-apple-ios$min1-simulator" -o "$work/a" "$work/x.c"
  if [ -n "$min2" ]; then
    xcrun -sdk iphonesimulator clang -dynamiclib -target "x86_64-apple-ios$min2-simulator" -o "$work/b" "$work/x.c"
    lipo -create "$work/a" "$work/b" -output "$fw/$name"
  else
    cp "$work/a" "$fw/$name"
  fi
  /usr/libexec/PlistBuddy -c "Add :CFBundleExecutable string $name" -c "Add :MinimumOSVersion string $plist_min" "$fw/Info.plist" >/dev/null
}

check() { # <description> <expected exit> <actual exit>
  if [ "$2" = "$3" ]; then echo "PASS  $1"; else echo "FAIL  $1 (exit $3, expected $2)"; sed 's/^/      /' "$work/out.txt"; failures=$((failures + 1)); fi
}

# 1. Xcode's injected test frameworks pass.
fw="$work/t1/Frameworks"; mkdir -p "$fw"
for n in XCTest Testing XCUIAutomation _Testing_Foundation; do
  [ -d "$platform_fw/$n.framework" ] && cp -R "$platform_fw/$n.framework" "$fw/"
done
run_script "$fw"; check "Xcode test frameworks with mixed-minos slices are left alone" 0 $?

# 2a. Our framework with a stale plist is corrected to the binary's minos.
fw="$work/t2/Frameworks"; mkdir -p "$fw"
make_framework "$fw" Stale 16.1 "" 13.0
run_script "$fw"; rc=$?
now=$(/usr/libexec/PlistBuddy -c "Print :MinimumOSVersion" "$fw/Stale.framework/Info.plist")
check "own framework: exit 0 after fixing the plist" 0 $rc
[ "$now" = "16.1" ] && echo "PASS  own framework: plist now 16.1" || { echo "FAIL  own framework: plist is $now, expected 16.1"; failures=$((failures + 1)); }

# 2b. Our framework whose slices disagree still fails the build.
fw="$work/t3/Frameworks"; mkdir -p "$fw"
make_framework "$fw" Mixed 16.1 17.0 16.1
run_script "$fw"; check "own framework with disagreeing slices still fails" 1 $?

[ "$failures" = 0 ] && echo "All tests passed." || echo "$failures test(s) failed."
exit $failures
