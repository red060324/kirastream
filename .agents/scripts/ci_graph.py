"""Reviewed Gradle inputs and reverse dependencies. Never evaluate Gradle in delivery-control."""
from collections import deque
import re
import subprocess

CORE = ("core-common", "core-anime", "core-music")
DEPENDENCIES = {
    "core-common": (),
    "core-anime": ("core-common",),
    "core-music": ("core-common",),
    "app": ("core-anime", "core-music"),
    "shared-ios": CORE,
    "desktop-shared": CORE,
    "desktop-windows": ("desktop-shared",),
    "desktop-macos": ("desktop-shared",),
}
SHELLS = {"app": "android", "shared-ios": "ios", "desktop-windows": "windows", "desktop-macos": "macos"}
DESKTOP = ("windows", "macos")
JVM = ("android", *DESKTOP)
ALL = (*JVM, "ios")
SOURCE_TARGETS = {
    **dict.fromkeys(("commonMain", "commonTest"), ALL),
    **dict.fromkeys(("jvmCommonMain", "jvmCommonTest"), JVM),
    **dict.fromkeys(("desktopMain", "desktopTest"), DESKTOP),
    **dict.fromkeys(("main", "release", "debug", "test", "androidMain", "androidTest", "androidUnitTest"),
                    ("android",)),
    **dict.fromkeys((platform + suffix for platform in ("ios", "iosArm64", "iosSimulatorArm64", "apple", "native")
                     for suffix in ("Main", "Test")), ("ios",)),
}

# Git blob IDs pin the whole declaration, including conditional includes,
# source set relationships and task configuration. Regex extraction alone
# cannot prove arbitrary Kotlin scripts do not add a consumer.
BUILD_INPUTS = {
    "settings.gradle.kts": "d5c85b6ee1d7d10d057df4115419af158b84a588",
    "build.gradle.kts": "9cd77d84a6c7139382ad06ab37d1f9b11441c712",
    "gradle.properties": "f0a2e55f89e383466d2c6b481c8c468a3aa0b13d",
    "gradle/libs.versions.toml": "a896de4b5ae2d796669f45c509aa8907a4245b21",
    "app/build.gradle.kts": "7355515f38c139a06d7081d49c763bb33c4f827c",
    "core-anime/build.gradle.kts": "08684346f083c776b3a659034f55ac0d104b2931",
    "core-common/build.gradle.kts": "87e06465240761435fc5ae69e2c9a65b091208cf",
    "core-music/build.gradle.kts": "357edeb7787f86810b6a4cf2594834f87373e9c8",
    "desktop-macos/build.gradle.kts": "f73eaa25f75c7f994a8a744671a28ad2c53b1868",
    "desktop-shared/build.gradle.kts": "4d13902e7110d87bc1556ff18dd117bdf9a44ab7",
    "desktop-windows/build.gradle.kts": "25859b182c4e96b24c70199bcdcd339672a287ef",
    "shared-ios/build.gradle.kts": "1612f36cd4f078845f9f2a1d489eca2778adfb94",
}


def consumers(module, targets):
    """One shortest source-to-shell chain per applicable consumer."""
    queue = deque([(module,)])
    visited = set()
    routes = {}
    while queue:
        chain = queue.popleft()
        here = chain[-1]
        if here in visited:
            continue
        visited.add(here)
        target = SHELLS.get(here)
        if target in targets:
            routes[target] = " -> ".join(chain)
        for owner, dependencies in DEPENDENCIES.items():
            if here in dependencies:
                if owner in chain:
                    raise ValueError("cyclic Gradle dependencies")
                queue.append((*chain, owner))
    if set(routes) != set(targets):
        raise ValueError("unresolved Gradle consumers")
    return routes


def reviewed_tree(revision):
    """Read just object metadata from an immutable commit, including deleted inputs at the base."""
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise ValueError("invalid snapshot")
    data = subprocess.check_output(["git", "ls-tree", "-rz", revision, "--", "apps/android"],
                                   stderr=subprocess.DEVNULL).decode("utf-8")
    if not data.endswith("\0"):
        return False
    inputs = {}
    for row in data[:-1].split("\0"):
        info, name = row.split("\t", 1)
        mode, kind, blob = info.split()
        if kind != "blob" or mode not in ("100644", "100755") or not name.startswith("apps/android/"):
            return False
        path = name[len("apps/android/"):]
        if (path.endswith((".gradle.kts", ".gradle", "gradle.properties"))
                or path.startswith(("gradle/", "buildSrc/"))):
            inputs[path] = blob
        elif "/src/" in path:
            parts = path.split("/", 3)
            if len(parts) != 4 or parts[1] != "src" or parts[0] not in DEPENDENCIES:
                return False
            module, _, source, _ = parts
            if module in CORE and source not in SOURCE_TARGETS:
                return False
            if module == "shared-ios" and "ios" not in SOURCE_TARGETS.get(source, ()):
                return False
            if module == "app" and source not in ("main", "debug", "release", "test", "androidTest"):
                return False
            if module.startswith("desktop-") and source not in ("main", "test"):
                return False
    return inputs == BUILD_INPUTS
