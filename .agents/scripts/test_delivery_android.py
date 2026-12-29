"""V-28/V-29. Temporary keys and repositories, no GitHub credentials or requests."""
import hashlib
import io
import json
import os
from pathlib import Path
import unittest
from unittest.mock import patch
import zipfile

import android_notes as notes
import android_preview as preview
import delivery as d
import release as r
import test_delivery as fixture
from test_delivery_draft import drafts


class AndroidNotes(unittest.TestCase):
    def test_manual_preflight_uses_current_ci_attempt(self):
        from test_delivery_queue import A, History
        history = History(A)
        history.repo = r.REPO
        history.add(A)
        latest, jobs = history.add(A, attempt=2)
        latest["path"] += "@main"
        with (patch.dict(os.environ, GITHUB_REPOSITORY=r.REPO, GITHUB_SHA=A, DELIVERY_MODE="merge",
                         DELIVERY_STOPPED="", DELIVERY_REPLACEMENT="", GITHUB_EVENT_NAME="workflow_dispatch"),
              patch.object(r, "guard"), patch.object(r, "api", side_effect={"branches/main": {"protected": True}}.__getitem__),
              patch("delivery_origin.client", return_value=history)):
            preview.preflight()
            for target, key, value in ((latest, "conclusion", "failure"),
                                       (latest, "path", ".github/workflows/ci.yml@refs/tags/main"),
                                       (latest, "workflow_id", 99), (latest, "head_branch", "fix/other"),
                                       (jobs[0], "run_attempt", 1), (jobs[0], "conclusion", "skipped")):
                with self.subTest(key=key, value=value), patch.dict(target, {key: value}), self.assertRaises(ValueError):
                    preview.preflight()

    def test_paths_and_attribution(self):
        app = "apps/android/core-music/src/commonMain/Playback.kt"
        for path in (
            "apps/android/app/build.gradle.kts",
            "apps/android/gradle/libs.versions.toml",
            "apps/android/settings.gradle.kts",
            "apps/android/build.gradle.kts",
            app,
        ):
            self.assertEqual(notes.impact([path]), "client")
        for path in (
            "services/api/main.go",
            ".agents/test.py",
            "docs/index.md",
            "apps/web/page.ts",
            "apps/android/core-common/src/commonTest/Test.kt",
            "apps/android/shared-ios/build.gradle.kts",
            "apps/android/desktop-macos/native/macos/KiraNowPlayingBridge.swift",
            "apps/android/desktop-macos/licenses/LGPL-2.1.txt",
            "apps/android/desktop-shared/src/main/Main.kt",
            "apps/android/desktop-windows/build.gradle.kts",
            "apps/android/core-common/src/macosMain/Platform.kt",
            "apps/android/core-common/src/appleMain/Platform.kt",
            "apps/android/core-common/src/wasmJsMain/Platform.kt",
            "apps/android/core-common/src/nativeMain/Platform.kt",
        ):
            self.assertEqual(notes.impact([path]), "other")
            self.assertEqual(notes.impact([path, app]), "mixed")
        self.assertEqual(
            notes.impact(["apps/android/shared-ios/build.gradle.kts", "apps/android/app/src/main/App.kt"]),
            "mixed",
        )
        for changed in (
            [],
            ["unclassified"],
            ["apps/android/foo"],
            ["apps/android/unknown-mod/Foo.kt"],
            ["apps/android/core-common/src/unknownMain/Foo.kt"],
        ):
            with self.assertRaises(ValueError):
                notes.impact(changed)
        for items in ([], ["English"], ["服务端升级"], ["[Android] English"], ["[Android] "],
                      ["[Android] 修复播放", "[Android " + "a"*40 + "] 不存在的历史"]):
            with self.assertRaises(ValueError):
                notes.aggregate([], "mixed", items)
        sha = "f"*40
        history = [(sha, "client", ["保留中文", "English"])]
        with self.assertRaises(ValueError):
            notes.aggregate(history, "client", ["修复列表"])
        self.assertEqual(notes.aggregate(history, "client", ["修复列表", f"[Android {sha}] 修复播放"]),
                         ["保留中文", "修复播放", "修复列表"])


class AndroidRelease(unittest.TestCase):
    setUp = fixture.GitFixture.setUp
    merge = fixture.GitFixture.merge

    def add(self, path, content):
        file = Path(path)
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(content)
        d.git("add", path)

    def sign(self, rows, extra):
        args = self.args[:self.args.index("--note")] + extra
        args[args.index("--base")+1] = self.base
        for row in rows:
            args.extend(["--note", row])
        with patch("sys.argv", args):
            d.authorize()
        self.sha = d.git("rev-parse", "HEAD")

    def branch(self, name):
        d.git("update-ref", "refs/remotes/origin/main", self.base)
        d.git("switch", "-c", "feat/"+name)

    def history(self):
        d.git("tag", "v1.5.11", self.base)
        self.base = self.merge()
        self.prs = {self.base: dict(number=1, body="## 用户更新说明\n- 修复列表")}
        self.branch("api")
        self.add("services/api/server.go", "backend")
        d.git("commit", "-qm", "fix(api): Backend only")
        self.sign(["服务更新"], ["--deploy"])
        self.base = self.merge()
        self.prs[self.base] = dict(number=2, body="## 用户更新说明\n- 服务更新")
        self.branch("rename")
        d.git("mv", self.source, "services/api/moved")
        d.git("commit", "-qm", "fix(ui): English")
        self.sign(["English", "仅后端"], ["--deploy"])
        self.base = self.merge()
        self.prs[self.base] = dict(number=3, body="## 用户更新说明\n- English\n- 仅后端")
        self.branch("new")
        self.add(self.source, "new")
        self.add("docs/index.md", "docs")
        d.git("commit", "-qm", "feat(ui): English title")
        self.rows = ["[Android] 修复列表", "工程更新", f"[Android {self.base}] 修复播放", "[Android] 新增菜单"]
        self.expected = ["修复列表", "修复播放", "新增菜单"]

    def simulate_publish(self, data, previous="v1.5.11"):
        apk = Path("apps/android/app/build/outputs/apk/release/app-release.apk")
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes(b"apk")
        expected_tag = r.android_tag(data["version"])
        with patch.object(r, "guard"), patch.object(r, "latest", return_value=previous), \
                patch.object(r, "check_apk"), drafts() as (run, gate, _, _):
            r.publish(data, Path("."), "")
            self.assertEqual([c.args[0] for c in gate.call_args_list], ["draft"] * 4 + ["public"])
            self.assertEqual(run.call_args.args[:5], ("gh", "api", "--method", "PATCH", f"repos/{r.REPO}/releases/120"))
            self.assertIn("tag_name=" + expected_tag, run.call_args.args)
            self.assertIn("body=- " + "\n- ".join(data["changes"]), run.call_args.args)

    def test_publish_paginated_draft_resume_and_conflict(self):
        self.history()
        apk = Path("apps/android/app/build/outputs/apk/release/app-release.apk")
        apk.parent.mkdir(parents=True, exist_ok=True)
        apk.write_bytes(b"apk")
        sha = "d" * 40
        data = dict(version="1.5.12", code=162, previous="v1.5.11", sha=sha, changes=["修复播放"])
        page1 = [{"tag_name": f"ios-v0.1.{i}", "draft": False} for i in range(100)]
        draft_ok = [{"tag_name": "android-v1.5.12", "draft": True, "target_commitish": sha, "assets": []}]
        with patch.object(r, "guard"), patch.object(r, "latest", return_value="v1.5.11"), \
                patch.object(r, "check_apk"), drafts(page1 + draft_ok) as (run, _, _, _):
            r.publish(dict(data), Path("."), "")
            self.assertEqual(run.uploads.call_count, 3)
            self.assertTrue(all(call.args[0] == 120 for call in run.uploads.call_args_list))
            self.assertFalse(any(c.args[:3] == ("gh", "release", "create") for c in run.call_args_list))
        draft_conflict = [{"tag_name": "android-v1.5.12", "draft": True, "target_commitish": "e" * 40}]
        with patch.object(r, "guard"), patch.object(r, "latest", return_value="v1.5.11"), \
                patch.object(r, "api_pages", return_value=page1 + draft_conflict), patch.object(r, "check_apk"), \
                patch.object(r, "run", return_value=""):
            with self.assertRaisesRegex(ValueError, "conflicting release"):
                r.publish(dict(data), Path("."), "")

    def test_automatic(self):
        self.history()
        args = ["--policy", "patch", "--version", "1.5.12", "--code", "162"]
        with patch.dict(os.environ, DELIVERY_SIGNERS=self.signers, GITHUB_EVENT_NAME="push",
                        GITHUB_ACTIONS="true", GITHUB_EVENT_PATH="../event"), \
                patch.object(r, "REPO", fixture.REPO), patch.object(r, "latest", return_value="v1.5.11"):
            before = d.git("rev-parse", "HEAD")
            for rows in ([], ["[Android] 新增菜单"]):
                with self.assertRaises(ValueError):
                    self.sign(rows, args)
                self.assertEqual(d.git("rev-parse", "HEAD"), before)
            self.sign(self.rows, args)
            sha = self.merge()
            record = d.merged_intent(sha, fixture.REPO, self.signers)
            self.assertEqual(record["aggregate"], d.digest(self.expected))
            with self.assertRaises(ValueError):
                d.preview(dict(record, aggregate=d.digest(self.rows)), fixture.REPO, self.signers, sha)
            os.environ["GITHUB_SHA"] = sha
            Path("../event").write_text("{}")
            with patch("delivery_guard.guard", return_value=record):
                r.plan()
                data = json.loads(r.PLAN.read_text())
                self.assertEqual(data["changes"], self.expected)
                self.simulate_publish(data)
                with patch.object(r, "metadata", return_value=data), patch.object(d, "preview") as recompute:
                    r.plan()
                    recompute.assert_not_called()
                    self.assertEqual(json.loads(r.PLAN.read_text()), data)
                # Second consecutive android-v* release (android-v1.5.12 -> android-v1.5.13)
                for tmp_f in (r.PLAN, Path("KiraStream-android-v1.5.12.apk"), Path("KiraStream-android-v1.5.12.apk.sha256")):
                    if tmp_f.exists():
                        tmp_f.unlink()
                import shutil
                shutil.rmtree(Path("apps/android/app/build"), ignore_errors=True)
                d.git("tag", "android-v1.5.12", sha)
                self.base = sha
                self.branch("second")
                self.add(self.source, "second-release")
                d.git("commit", "-qm", "fix(ui): second")
                with patch.object(r, "latest", return_value="android-v1.5.12"), \
                        patch.object(r, "metadata", return_value=data):
                    self.sign(["二轮中文修复"], ["--policy", "patch", "--version", "1.5.13", "--code", "163"])
                    sha2 = self.merge()
                    rec2 = d.merged_intent(sha2, fixture.REPO, self.signers)
                    self.assertEqual(rec2["previous"], "android-v1.5.12")
                    self.assertEqual(d.preview(rec2, fixture.REPO, self.signers, sha2), ["二轮中文修复"])

    def test_manual(self):
        self.history()
        self.sha = d.git("rev-parse", "HEAD")
        pr = dict(number=4, head=dict(sha=self.sha, repo=dict(full_name=r.REPO)),
                  base=dict(ref="main", sha=self.base), state="open",
                  labels=[dict(name="release:patch")], body="## 用户更新说明\n- " + "\n- ".join(self.rows))
        d.git("switch", "main")
        d.git("remote", "add", "origin", ".")
        d.git("update-ref", "refs/pull/4/head", self.sha)
        event = "../event"
        Path(event).write_text("{}")
        run = dict(id=7, repository=dict(full_name=r.REPO), path=".github/workflows/android-preview.yml",
                   head_repository=dict(full_name=r.REPO), status="completed",
                   head_branch="main", event="workflow_dispatch", conclusion="success", run_attempt=1,
                   head_sha=self.base)
        artifact = dict(id=8, workflow_run=dict(id=7), name=preview.NAME, expired=False)
        endpoints = {"pulls/4": pr, "actions/runs/7": run, "actions/artifacts/8": artifact}
        with patch.dict(os.environ, GITHUB_SHA=self.base, GITHUB_REPOSITORY=r.REPO, PR_NUMBER="4",
                        GITHUB_EVENT_NAME="workflow_dispatch", GITHUB_EVENT_PATH=event), \
                patch.object(r, "guard"), patch.object(preview, "preflight"), \
                patch.object(r, "merged_pr", side_effect=self.prs.get), \
                patch.object(r, "api", side_effect=endpoints.__getitem__), \
                patch.object(r, "latest", return_value="v1.5.11"):
            preview.create()
            frozen = json.loads(Path(preview.FILE).read_text())
            self.assertEqual(frozen["changes"], self.expected)
            self.assertEqual(frozen["aggregate"], d.digest(self.expected))
            self.assertEqual([item["impact"] for item in frozen["history"]], ["client", "other", "mixed"])
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as z:
                z.write(preview.FILE)
            blob = stream.getvalue()
            binding = "7:8:" + hashlib.sha256(blob).hexdigest()
            sha = self.merge()
            self.prs[sha] = pr
            os.environ.update(GITHUB_SHA=sha, PREVIEW_BINDING=binding, ANDROID_PREVIEW_APPROVAL=binding)
            with patch.object(preview, "download", return_value=blob):
                for suffix in ("", "@main", "@refs/heads/main", "@" + self.base):
                    with self.subTest(suffix=suffix), patch.dict(run, path=run["path"] + suffix):
                        self.assertEqual(preview.approved(), frozen)
                for suffix in ("@", "@main@main", "@refs/tags/main", "@" + sha):
                    with (self.subTest(suffix=suffix), patch.dict(run, path=run["path"] + suffix),
                          self.assertRaises(ValueError)):
                        preview.approved()
                for target, key, value in [(pr, "body", pr["body"].replace("新增菜单", "新增功能")),
                                           (self.prs[self.base], "body", "## 用户更新说明\n- 合法中文"),
                                           (artifact, "id", 9), (artifact, "expired", True),
                                           (run, "conclusion", "failure"), (run, "head_branch", "other"),
                                           (run, "head_repository", {"full_name": "other/repo"}),
                                           (run, "status", "in_progress"), (run, "run_attempt", 2),
                                           (os.environ, "PREVIEW_BINDING", "7:9:"+binding[4:]),
                                           (os.environ, "ANDROID_PREVIEW_APPROVAL", "")]:
                    with patch.dict(target, {key: value}), self.assertRaises(ValueError):
                        r.plan()
                    self.assertFalse(r.PLAN.exists())
                r.plan()
                data = json.loads(r.PLAN.read_text())
                self.assertEqual(data["changes"], self.expected)
                self.simulate_publish(data)
                # The release creates a remote tag after checkout. Re-run the
                # real metadata and remote tag checks against another local repo.
                d.git("clone", "--bare", ".", "../published")
                d.git("remote", "set-url", "origin", "../published")
                d.git("--git-dir=../published", "tag", "android-v1.5.12", sha)
                self.assertEqual(d.git("tag", "--list", "android-v1.5.12"), "")
                local = r.run

                def read_asset(*args):
                    return json.dumps(data) if args[0] == "curl" else local(*args)

                with patch.object(r, "run", side_effect=read_asset), \
                        patch.object(r, "latest", return_value="android-v1.5.12"), \
                        patch.object(preview, "snapshot") as rebuild:
                    self.assertEqual(preview.resolve(), (data, True))
                    r.plan()
                    rebuild.assert_not_called()
                    self.assertEqual(json.loads(r.PLAN.read_text()), data)
                    d.git("--git-dir=../published", "tag", "-f", "android-v1.5.12", self.base)
                    with self.assertRaisesRegex(ValueError, "remote tag"):
                        preview.resolve()

    def test_no_commit_title_or_control_fallback(self):
        self.sign([], [])
        self.assertEqual(d.intent(self.sha, "feat/sample", self.base, fixture.REPO, self.signers)["notes"], [])
        self.add(".agents/scripts/example.py", "changed")
        d.git("commit", "-qm", "fix(ui): 修复播放")
        with self.assertRaisesRegex(ValueError, "交付设施"):
            self.sign(["修复播放"], [])
