#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../../.." && pwd)"
cd "$ROOT_DIR"

echo "🔍 [KiraStream Compliance Scan] Scanning production paths..."

FAIL=0

check_pattern() {
  local pattern="$1"
  local label="$2"
  local paths=("${@:3}")

  local existing_paths=()
  for p in "${paths[@]}"; do
    if [ -e "$p" ]; then
      existing_paths+=("$p")
    fi
  done

  if [ "${#existing_paths[@]}" -eq 0 ]; then
    return 0
  fi

  local matches
  matches="$(grep -RInE --exclude-dir=node_modules --exclude-dir=dist --exclude="*_test.go" --exclude="*.test.ts" --exclude="*.spec.ts" "$pattern" "${existing_paths[@]}" || true)"
  if [ -n "$matches" ]; then
    echo "❌ Violation ($label):"
    echo "$matches"
    FAIL=1
  fi
}

check_pattern '//[[:space:]]*nolint' 'Forbidden //nolint suppression in Go production code' services/api
check_pattern '@ts-ignore|@ts-nocheck' 'Forbidden @ts-ignore/@ts-nocheck in TypeScript production code' packages apps
check_pattern 'nodeIntegration:[[:space:]]*true' 'Insecure Electron nodeIntegration: true' apps/desktop
check_pattern 'contextIsolation:[[:space:]]*false' 'Insecure Electron contextIsolation: false' apps/desktop
check_pattern 'DO_NOT_SUBMIT|TEMP_TEST_FIXTURE' 'Temporary test fixture left in production code' services packages apps

if [ "$FAIL" -ne 0 ]; then
  echo "❌ Compliance scan failed."
  exit 1
fi

echo "✅ Compliance scan passed with zero violations."
