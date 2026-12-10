#!/bin/sh
# Release builds: upload the app's dSYMs (app + embedded frameworks, incl. the Kotlin framework) to Sentry, so
# crash and app-hang stacks symbolicate. Shared by the iPhone and Apple TV apps; the project follows the SDK. Auth: SENTRY_AUTH_TOKEN if set, else the logged-in `sentry` CLI
# (~/.local/bin/sentry, `sentry auth login`). Only ever warns: PostHog's upload stays the build's gate.
set -u

[ "${CONFIGURATION:-}" = "Release" ] || exit 0

warn() { echo "warning: Sentry dSYM upload skipped: $1" >&2; exit 0; }

sentry_cli="$HOME/.local/bin/sentry"
[ -x "$sentry_cli" ] || sentry_cli="$(command -v sentry 2>/dev/null || true)"
[ -n "$sentry_cli" ] || warn "Sentry CLI not found (curl -fsSL https://cli.sentry.dev/install | bash)"

dsym_dir="${DWARF_DSYM_FOLDER_PATH:-}"
[ -d "$dsym_dir" ] || warn "no dSYM folder at $dsym_dir"

case "${PLATFORM_NAME:-}" in
  appletv*) default_project=tuvora-tvos ;;
  *) default_project=tuvora-ios ;;
esac
export SENTRY_ORG="${SENTRY_ORG:-hastkari}" SENTRY_PROJECT="${SENTRY_PROJECT:-$default_project}"
"$sentry_cli" debug-files upload --type dsym --no-wait "$dsym_dir" || warn "upload failed for $dsym_dir"
echo "Sentry dSYM upload completed from $dsym_dir"
