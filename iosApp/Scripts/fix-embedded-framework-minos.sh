#!/bin/bash
# Makes every embedded framework's Info.plist MinimumOSVersion agree with its binary's minos, then
# fails the build if any framework still disagrees or is packaged for the wrong platform.
#
# App Store Connect rejects a mismatch during processing with ITMS-90208 ("does not support the
# minimum OS Version specified in the Info.plist"). iOS 1.25.0 build 250 (2026-12-02) was rejected
# for onnxruntime.framework: the onnxruntime Swift package (pulled in by sherpa-onnx for the audio
# subtitle sync) ships a code-less framework whose Info.plist says 13.0, while the stub binary Xcode
# links into it gets the app's deployment target (minos 16.1). Build 251 shipped only because the
# archive was patched by hand. The binary is what the loader enforces, so the plist follows it.
#
# A patched framework was already signed when Xcode embedded it, so it is re-signed here with the
# same identity; the app's own signature, applied last, then seals the corrected framework.
# Same check as tvosApp/Scripts/check-embedded-frameworks.sh (Libplacebo, 2026-09-29), plus the fix.
#
# Usage:
#   fix-embedded-framework-minos.sh            # build phase: $TARGET_BUILD_DIR/$FRAMEWORKS_FOLDER_PATH
#   fix-embedded-framework-minos.sh --check <dir-or-.xcarchive-or-.app>   # report only, no changes
set -euo pipefail

check_only=0
if [ "${1:-}" = "--check" ]; then
  check_only=1
  target="${2:?usage: $0 --check <Frameworks dir | .app | .xcarchive>}"
  case "$target" in
    *.xcarchive) FW=$(echo "$target"/Products/Applications/*.app/Frameworks) ;;
    *.app) FW="$target/Frameworks" ;;
    *) FW="$target" ;;
  esac
  want=""
else
  FW="$TARGET_BUILD_DIR/$FRAMEWORKS_FOLDER_PATH"
  case "$PLATFORM_NAME" in
    iphoneos) want=iPhoneOS ;;
    # Simulator builds never reach App Store Connect (ITMS-90208 is an upload check), and MPVKit's
    # simulator Libplacebo.framework ships a plist that says iPhoneOS: enforcing the platform here
    # failed every iPhone simulator build from 019051ae3 on. The minos fix below still runs.
    iphonesimulator) want="" ;;
    *) want="" ;;
  esac
fi
[ -d "$FW" ] || exit 0

# Unique minos values across every slice of a Mach-O (one line each).
binary_minos() {
  (vtool -show-build "$1" 2>/dev/null || true) | awk '$1 == "minos" {print $2}' | sort -u
}

can_sign=0
if [ "$check_only" = 0 ] && [ "${CODE_SIGNING_ALLOWED:-NO}" = YES ] && [ -n "${EXPANDED_CODE_SIGN_IDENTITY:-}" ]; then
  can_sign=1
fi

bad=0
for f in "$FW"/*.framework; do
  plist="$f/Info.plist"; [ -f "$plist" ] || continue
  name=$(basename "$f" .framework)
  # Xcode's own test frameworks, copied into the app only for a unit-test run: they never reach the App Store,
  # and their slices legitimately disagree on minos (13.0 / 14.0), which failed every iPhone test run.
  case "$name" in
    XCTest|XCTestCore|XCTestSupport|XCTAutomationSupport|XCUIAutomation|XCUnit|Testing|_Testing_*) continue ;;
  esac
  exe=$(/usr/libexec/PlistBuddy -c "Print :CFBundleExecutable" "$plist" 2>/dev/null || echo "$name")
  [ -f "$f/$exe" ] || continue
  plist_min=$(/usr/libexec/PlistBuddy -c "Print :MinimumOSVersion" "$plist" 2>/dev/null || echo "")
  bin_min=$(binary_minos "$f/$exe")

  if [ -n "$want" ]; then
    platforms=$( (/usr/libexec/PlistBuddy -c "Print :CFBundleSupportedPlatforms" "$plist" 2>/dev/null || true) | tr -d ' ')
    if [ -n "$platforms" ] && ! grep -qx "$want" <<<"$platforms"; then
      echo "error: $name.framework Info.plist lists platforms [$(echo $platforms | tr '\n' ' ')], expected $want (ITMS-90208)" >&2
      bad=1
    fi
  fi

  [ -n "$bin_min" ] || continue
  if [ "$(wc -l <<<"$bin_min" | tr -d ' ')" != 1 ]; then
    echo "error: $name.framework slices disagree on minos ($(echo $bin_min | tr '\n' ' ')); cannot pick one MinimumOSVersion" >&2
    bad=1; continue
  fi
  [ "$plist_min" = "$bin_min" ] && continue

  if [ "$check_only" = 1 ]; then
    echo "error: $name.framework MinimumOSVersion ${plist_min:-<missing>} != binary minos $bin_min (ITMS-90208)" >&2
    bad=1; continue
  fi

  echo "note: $name.framework MinimumOSVersion ${plist_min:-<missing>} -> $bin_min (binary minos)"
  if [ -n "$plist_min" ]; then
    /usr/libexec/PlistBuddy -c "Set :MinimumOSVersion $bin_min" "$plist"
  else
    /usr/libexec/PlistBuddy -c "Add :MinimumOSVersion string $bin_min" "$plist"
  fi
  if [ "$can_sign" = 1 ]; then
    /usr/bin/codesign --force --sign "$EXPANDED_CODE_SIGN_IDENTITY" \
      --preserve-metadata=identifier,entitlements,flags "$f"
  fi

  # Re-read: the fix must have landed, or the build stops here instead of at App Store processing.
  now=$(/usr/libexec/PlistBuddy -c "Print :MinimumOSVersion" "$plist" 2>/dev/null || echo "")
  if [ "$now" != "$bin_min" ]; then
    echo "error: $name.framework MinimumOSVersion is still ${now:-<missing>}, binary minos $bin_min (ITMS-90208)" >&2
    bad=1
  fi
done
exit $bad
