"""Shared Android release-note selection. Input order is oldest first."""
import re

import ota


def impact(paths):
    if not paths:
        raise ValueError("缺少路径差异")
    client = other = False
    for path in paths:
        if path.endswith((".md", ".rst")) or path.startswith((
                "services/", "deploy/", "docs/", "specs/", "packages/", ".agents/", ".github/",
                "apps/web/", "apps/admin/", "apps/desktop/", "apps/ios/", "apps/windows/", "apps/macos/"
        )) or path in ("LICENSE", "Makefile", ".gitignore", "package.json", "package-lock.json"):
            other = True
        elif path.startswith("apps/android/"):
            name = path[len("apps/android/"):]
            source = re.fullmatch(r"[^/]+/src/([^/]+)/.+", name)
            if name.startswith(("shared-ios/", "desktop-macos/", "desktop-windows/", "desktop-shared/")):
                other = True
            elif source and (source[1].lower().endswith("test") or
                             source[1].startswith(("test", "androidTest", "debug", "ios", "js", "desktop",
                                                   "macos", "apple", "wasmJs", "native"))):
                other = True
            elif (source and (source[1] in ("main", "release", "commonMain", "androidMain", "jvmCommonMain"))
                  or name.startswith(("gradle/", "buildSrc/"))
                  or name.endswith((".gradle.kts", ".gradle", ".pro", "gradle.properties"))):
                client = True
            elif "/schemas/" in name:
                other = True
            else:
                raise ValueError("未知 Android 路径，请人工核对")
        else:
            raise ValueError("未知路径，请人工核对")
    return "mixed" if client and other else "client" if client else "other"


def chinese(text):
    return bool(re.search(r"[一-鿿]", text)) and not any(c in text for c in "@<>")


def aggregate(history, kind, current):
    # Mixed changes require explicit attribution. A correction binds a full
    # historical merge SHA, never a mutable PR number or commit subject.
    corrections = {}
    selected = []
    for item in current:
        ota.validate(item)
        match = re.fullmatch(r"\[Android(?: ([0-9a-f]{40}))?\] (.+)", item)
        if match and match[1]:
            corrections.setdefault(match[1], []).append(match[2])
        elif kind == "client" or (kind == "mixed" and match):
            selected.append(match[2] if match else item)
    if kind == "other" or not selected:
        raise ValueError("缺少本次 Android 中文说明，混合改动需标记 [Android]")
    rows = []
    for sha, prior_kind, items in history:
        if prior_kind == "other":
            continue
        prior = [s.removeprefix("[Android] ") for s in items]
        if prior_kind == "mixed" or not prior:
            # Only a reviewer can attribute legacy mixed entries. Never
            # publish legacy server text by inferring meaning from language.
            prior = corrections.pop(sha, [])
            if not prior:
                raise ValueError(f"请逐项补录 [Android {sha}] 中文说明")
        elif not all(map(chinese, prior)):
            replacements = corrections.pop(sha, [])
            if len(replacements) != sum(not chinese(line) for line in prior):
                raise ValueError(f"请按原顺序逐项补录 [Android {sha}] 中文说明")
            translated = iter(replacements)
            prior = [line if chinese(line) else next(translated) for line in prior]
        rows.extend(prior)
    rows = list(dict.fromkeys(rows + selected))
    if corrections or not all(map(chinese, rows)):
        raise ValueError("存在无对应历史的补录或非中文说明")
    ota.validate("；".join(rows))
    return rows
