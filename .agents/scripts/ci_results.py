"""Check real Gradle test results, including per-target sentinels. Used only on read-only CI runners."""
from pathlib import Path
import sys
from xml.etree import ElementTree as ET

COMMON = {
    "core-common": ("DomainCoreContractsTest", "domainIdValidatesSafeOpenIdentifiers"),
    "core-anime": ("RoadSelectionTest", "followsTheEpisodeAcrossAnInsertedSpecialAndReordering"),
    "core-music": ("TrialClipPolicyTest", "v2a_expectedDurationMs_prefersPositiveEffectiveTrack_andFallsBackToOrigin"),
}
JVM = ("RoadLabelParserTest", "missingTitlesStayUntrustedAfterFilteringBadLinks")
IOS = {
    "core-common": ("PlatformHttpIosTest", "realDarwinClient_enforcesNoCookie_noCache_userAgent_noRedirect_andTimeoutClassification"),
    "core-anime": ("PlatformHtmlIosTest", "htmlXpathEngine_unregisteredThrows_andRegisteredDelegates"),
    "core-music": ("MusicCryptoAndOfflineIosTest", "musicCrypto_matchesCrossPlatformVectors_andHandlesBoundaryFailures"),
}


def suites(platform):
    if platform == "webview2":
        yield "desktop-windows", "test", (
            ("WindowsWebView2RealIntegrationTest", "V-13a real Windows WebView2 "),
            ("WindowsWebView2RealIntegrationTest", "V-14a real Windows JobObject "),
        )
        return
    tasks = {"windows": ("desktopTest",), "macos": ("desktopTest",),
             "android": ("desktopTest", "testDebugUnitTest"), "ios": ("iosSimulatorArm64Test",)}
    for task in tasks[platform]:
        for module, common in COMMON.items():
            markers = [common]
            if platform == "ios":
                markers.append(IOS[module])
            elif module == "core-anime":
                markers.append(JVM)
            yield module, task, tuple(markers)
    if platform == "android":
        yield "app", "testDebugUnitTest", (("DanmakuTrackSchedulerTest",
                                            "scheduleBatch_assignsDistinctTracksForSimultaneousDanmakus"),)
    if platform in ("macos", "windows"):
        yield "desktop-shared", "test", (("DesktopBoundaryAndStorageTest", "V-1a desktop-shared "),)
    if platform == "macos":
        yield "desktop-macos", "test", (("MacOsNativeAndPlaybackTest", "V-7a corrupted media "),)
    if platform == "windows":
        yield "desktop-windows", "test", (("WindowsAdaptersAndSingleInstanceTest", "V-9a WindowsSmokeCheck "),)


def completed_tests(folder):
    passed = []
    for report in folder.glob("TEST-*.xml"):
        tree = ET.parse(report)
        for case in tree.iter("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                raise ValueError("failed Gradle test")
            if case.find("skipped") is None and case.get("status") not in ("skipped", "notrun"):
                passed.append((case.attrib["classname"].split(".")[-1], case.attrib["name"]))
    return passed


def verify(platform, root=Path("apps/android"), *, fresh=False):
    for module, task, markers in suites(platform):
        folder = root / module / "build/test-results" / task
        if fresh:
            if any(folder.glob("TEST-*.xml")):
                raise ValueError(f":{module}:{task} has pre-existing test results")
            continue
        try:
            passed = completed_tests(folder)
        except (ET.ParseError, KeyError, OSError, ValueError) as exc:
            raise ValueError(f":{module}:{task} failed or unreadable test results") from exc
        for name, method in markers:
            hits = [test for cls, test in passed if cls == name and (
                test.startswith(method) if method.endswith(" ") else test.partition("[")[0] == method)]
            if len(hits) != 1:
                raise ValueError(f":{module}:{task} expected one executed {name}.{method}, found {len(hits)}")
        print(f":{module}:{task} {len(passed)} passed, verified {len(markers)} marker(s)")


if __name__ == "__main__":
    verify(sys.argv[1], fresh=sys.argv[2:] == ["--fresh"])
