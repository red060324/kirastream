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

# 2. Verify :core-common microkernel stays business-agnostic across ALL sourceSets
if [ -d "apps/android/core-common/src" ]; then
  DOMAIN_LEAK='Kazumi|Bangumi|Danmaku|LxScript|PipePipe|AnimeSummary|AudioTrack|PlaylistKind|enum[[:space:]]+class[[:space:]]+[A-Za-z0-9_]*Domain\b|\bANIME\b|\bMUSIC\b|PlatformCapabilities|\bsupports[A-Z][A-Za-z0-9_]*\b'
  matches="$(grep -RInE "$DOMAIN_LEAK" "apps/android/core-common/src" 2>/dev/null || true)"
  if [ -n "$matches" ]; then
    echo "❌ Domain-specific symbol, closed domain enum, or boolean capability list leaked into :core-common:"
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

# 4. Verify every :core-* module with @Serializable ships substantive consumer-rules.pro
for mod_dir in apps/android/core-*; do
  [ -d "$mod_dir/src/commonMain" ] || continue
  if grep -RQ "@Serializable" "$mod_dir/src/commonMain" 2>/dev/null; then
    rules_file="$mod_dir/consumer-rules.pro"
    if [ ! -f "$rules_file" ]; then
      echo "❌ Missing $rules_file for @Serializable models (R8 Release safety)"
      FAIL=1
    else
      if [ "$(basename "$mod_dir")" = "core-common" ]; then
        if ! grep -Fq 'io.github.red060324.kirastream.core.**$$serializer' "$rules_file" || \
           ! grep -Fq 'serializer(...)' "$rules_file"; then
          echo "❌ $rules_file must explicitly keep io.github.red060324.kirastream.core.**\$\$serializer and serializer(...)"
          FAIL=1
        fi
      elif [ "$(basename "$mod_dir")" = "core-music" ]; then
        if ! grep -Fq 'io.github.red060324.kirastream.music.**$$serializer' "$rules_file" || \
           ! grep -Fq 'serializer(...)' "$rules_file"; then
          echo "❌ $rules_file must explicitly keep io.github.red060324.kirastream.music.**\$\$serializer and serializer(...)"
          FAIL=1
        fi
      fi
    fi
  fi
done

if [ -d "apps/android/desktop-shared" ]; then
  # 5. Verify :desktop-shared production sources stay strictly OS-agnostic and never depend on platform shells
  if [ -d "apps/android/desktop-shared/src/main" ]; then
    FORBIDDEN_DESKTOP_SHARED='^import[[:space:]]+(com\.sun\.jna\.platform\.win32\.|com\.apple\.|android\.|androidx\.(activity|appcompat|core|fragment|lifecycle|media3|navigation|palette|room|sqlite|webkit|work)\.)|libmpv-2\.dll|libmpv\.dylib|kira-webview2-sniffer\.exe'
    matches="$(grep -RInE "$FORBIDDEN_DESKTOP_SHARED" "apps/android/desktop-shared/src/main" 2>/dev/null || true)"
    if [ -n "$matches" ]; then
      echo "❌ Forbidden OS-specific import or hardcoded native binary name in desktop-shared/src/main:"
      echo "$matches"
      FAIL=1
    fi
  fi
  if [ -f "apps/android/desktop-shared/build.gradle.kts" ]; then
    shell_deps="$(grep -nE 'project\(":(desktop-macos|desktop-windows|app)"\)' "apps/android/desktop-shared/build.gradle.kts" || true)"
    if [ -n "$shell_deps" ]; then
      echo "❌ Forbidden platform shell dependency in desktop-shared/build.gradle.kts:"
      echo "$shell_deps"
      FAIL=1
    fi
  fi
fi

# 6. Verify :desktop-windows production sources never register global hijacking media hooks
if [ -d "apps/android/desktop-windows/src/main" ]; then
  FORBIDDEN_WIN_HOOKS='\b(RegisterHotKey|SetWindowsHookEx|SetWindowsHookExA|SetWindowsHookExW)\b'
  matches="$(grep -RInE "$FORBIDDEN_WIN_HOOKS" "apps/android/desktop-windows/src/main" 2>/dev/null || true)"
  if [ -n "$matches" ]; then
    echo "❌ Forbidden global hook API in desktop-windows/src/main (must use window-focused keys/tray only):"
    echo "$matches"
    FAIL=1
  fi
fi

# 7. Verify Android :app never applies org.jetbrains.compose desktop plugin
if [ -f "apps/android/app/build.gradle.kts" ]; then
  app_cmp="$(grep -nE 'compose\.multiplatform|org\.jetbrains\.compose' "apps/android/app/build.gradle.kts" || true)"
  if [ -n "$app_cmp" ]; then
    echo "❌ Forbidden Compose Multiplatform desktop plugin in Android :app/build.gradle.kts:"
    echo "$app_cmp"
    FAIL=1
  fi
fi

if [ "$FAIL" -ne 0 ]; then
  echo "❌ KMP architecture boundary check failed."
  exit 1
fi

echo "✅ KMP architecture boundary check passed."
