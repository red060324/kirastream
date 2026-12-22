#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd)"
cd "$ROOT_DIR"

echo "🔍 [KiraStream KMP Architecture Check] Verifying module boundaries..."

FAIL=0

# 1. Verify zero platform/framework leakage in any :core-*/src/commonMain
FORBIDDEN_COMMON_IMPORTS='^import[[:space:]]+(android\.|androidx\.|java\.|javax\.|retrofit2\.|okhttp3\.|org\.jsoup\.)'
for mod_dir in apps/android/core-*; do
  [ -d "$mod_dir/src/commonMain" ] || continue
  matches="$(grep -RInE "$FORBIDDEN_COMMON_IMPORTS" "$mod_dir/src/commonMain" || true)"
  if [ -n "$matches" ]; then
    echo "❌ Forbidden platform import in $mod_dir/src/commonMain:"
    echo "$matches"
    FAIL=1
  fi
done

# 2. Verify :core-common microkernel stays business-agnostic (when present)
if [ -d "apps/android/core-common/src" ]; then
  DOMAIN_LEAK='Kazumi|Bangumi|Danmaku|LxScript|PipePipe|AnimeSummary|AudioTrack|PlaylistKind'
  matches="$(grep -RInE "$DOMAIN_LEAK" "apps/android/core-common/src/commonMain" 2>/dev/null || true)"
  if [ -n "$matches" ]; then
    echo "❌ Domain-specific symbol leaked into business-agnostic :core-common:"
    echo "$matches"
    FAIL=1
  fi
fi

# 3. Verify sibling domain modules never depend on each other
for mod_dir in apps/android/core-*; do
  [ -f "$mod_dir/build.gradle.kts" ] || continue
  mod_name="$(basename "$mod_dir")"
  [ "$mod_name" = "core-common" ] && continue
  other_deps="$(grep -nE 'project\(":core-[^"]+"\)' "$mod_dir/build.gradle.kts" | grep -v 'project(":core-common")' || true)"
  if [ -n "$other_deps" ]; then
    echo "❌ Sibling domain dependency forbidden in $mod_name/build.gradle.kts (only :core-common allowed):"
    echo "$other_deps"
    FAIL=1
  fi
done

# 4. Verify every :core-* module with @Serializable ships consumer-rules.pro
for mod_dir in apps/android/core-*; do
  [ -d "$mod_dir/src/commonMain" ] || continue
  if grep -RQ "@Serializable" "$mod_dir/src/commonMain" 2>/dev/null; then
    if [ ! -f "$mod_dir/consumer-rules.pro" ]; then
      echo "❌ Missing $mod_dir/consumer-rules.pro for @Serializable models (R8 Release safety)"
      FAIL=1
    fi
  fi
done

if [ "$FAIL" -ne 0 ]; then
  echo "❌ KMP architecture boundary check failed."
  exit 1
fi

echo "✅ KMP architecture boundary check passed."
