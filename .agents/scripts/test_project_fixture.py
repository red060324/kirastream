"""Disposable local Git histories for the project-status and parallel-check tests."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
PLAY = "specs/capabilities/playback/spec.md"
NAV = "specs/capabilities/navigation/spec.md"
DESKTOP = "apps/android/desktop-shared/src/main/kotlin/Settings.kt"
WIN = "apps/android/desktop-windows"
MAC = "apps/android/desktop-macos"
APP = "apps/android/app"
CORE = "apps/android/core-music"
ACTIVE = "specs/changes/episode"
GIT = shutil.which("git")


def doc(key, state="DRAFT", extra="", tier="Full"):
    return (f"# Proposal\nFormat: 2\nSpec ID: {key}\nTier: {tier}\nStatus: {state}\n"
            f"Branch: feat/{key}\n\n{extra}\n")


def report():
    # Use the locations in the real merged report, without its contents.
    lines = [""] * 78
    lines[0] = "BLOCKED"
    lines[1] = "<!-- |V-9|x|x|x|x|BLOCKED| -->"
    lines[2:5] = ["```", "|V-8|x|x|x|x|BLOCKED|", "```"]
    lines[28:32] = ["|测试 ID|环境|输入|实际输出|证据|结果|", "|---|---|---|---|---|---|",
                    "|V-1.a|a|b|c|d|PASS|", "|V-1.b|a|b|c|d|BLOCKED|"]
    lines[71:78] = ["|门禁|证据|结果|", "|---|---|---|", "|规格对齐|x|PASS|", "|合入任务|x|BLOCKED|",
                    "|需求追踪|x|PASS|", "|合规与资源|x|PASS|", "|验证执行|x|BLOCKED|"]
    return "\n".join(lines) + "\n"


def write(root, path, text):
    target = root / path
    target.parent.mkdir(parents=True, exist_ok=True)
    if isinstance(text, bytes):
        target.write_bytes(text)
    else:
        target.write_text(text, encoding="utf-8")
    return target


class LocalRepo(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name).resolve()
        self.root = self.home / "project"
        self.root.mkdir()
        self.env = dict(HOME=str(self.home), PATH=os.environ["PATH"], GIT_CONFIG_NOSYSTEM="1",
                        GIT_CONFIG_GLOBAL=os.devnull, OFFLINE="1", LC_ALL="C", PYTHONUTF8="1",
                        GIT_AUTHOR_DATE="2026-12-01T01:01:01Z", GIT_COMMITTER_DATE="2026-12-01T01:01:01Z")
        self.git("init", "-q", "-b", "main")
        self.git("config", "user.name", "Fixture")
        self.git("config", "user.email", "fixture@example.invalid")
        self.git("config", "core.hooksPath", os.devnull)
        self.base = self.commit("base")
        self.cache(self.base)

    def git(self, *args, root=None, check=True):
        return subprocess.run([GIT, "--no-optional-locks", *args], cwd=root or self.root, env=self.env,
                              stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                              timeout=15, check=check).stdout.decode().strip()

    def commit(self, name, root=None):
        self.git("add", "-A", root=root)
        self.git("commit", "-qm", name, "--allow-empty", root=root)
        return self.git("rev-parse", "HEAD", root=root)

    def cache(self, sha):
        self.git("update-ref", "refs/remotes/origin/main", sha)

    def work(self, name, base=None, folder=None):
        p = self.home / (folder or name)
        self.git("worktree", "add", "-qb", "feat/" + name, str(p), base or self.base)
        return p

    def make(self, target="project-status", **env):
        return subprocess.run(["make", "-sf", ROOT / "Makefile", target], cwd=self.root,
                              env={**self.env, **env}, text=True, encoding="utf-8",
                              capture_output=True, timeout=60, check=True).stdout

    def shared(self):
        for mod in (WIN, MAC):
            write(self.root, mod + "/build.gradle.kts", '    implementation(project(":desktop-shared"))\n')
        for mod in (APP, "apps/android/shared-ios", "apps/android/desktop-shared"):
            write(self.root, mod + "/build.gradle.kts", '    api(project(":core-music"))\n')
        write(self.root, DESKTOP, "old")
        self.base = self.commit("modules")
        self.cache(self.base)

    def nine(self):
        """A pair with 4 raw vs 1 task paths. One old tree differs in 466 paths."""
        old = self.base
        self.work("old", old)
        for i in range(456):
            write(self.root, f"docs/f{i}.md", str(i))
        self.shared()
        caps = [PLAY, NAV, "specs/capabilities/workflow/spec.md", "specs/capabilities/resolution/spec.md"]
        for p in caps:
            dom = p.split("/")[2]
            write(self.root, p, f"# {dom}\n### {dom}.one\n1\n2\n3\n4\n5\n6\n7\n")
        fork = self.commit("fork")
        web = self.work("web", fork)
        for p in caps:
            write(web, p, (web / p).read_text().replace("\n1\n", "\nweb\n"))
        write(web, ".agents/scripts/test_platform_release.py", "web")
        for i in range(55):
            write(web, f"apps/web/src/view{i}.ts", "web")
        self.web = self.commit("web", web)
        for p in caps:
            write(self.root, p, (self.root / p).read_text().replace("\n7\n", "\nmain\n"))
        self.base = self.commit("main")
        self.cache(self.base)
        self.work("ios")
        self.work("merged")
        self.windows = self.work("windows", fork)
        self.admin = self.work("admin", fork)
        self.desktop = self.work("desktop")
        self.player = self.work("player")
        for i in range(7):
            write(self.admin, "specs/changes/admin/" + ("spec.md" if not i else f"n{i}.md"),
                  doc("admin") if not i else "")
        for i in range(4):
            write(self.windows, f"{WIN}/licenses/item{i}.txt", str(i))
        win = "specs/changes/windows/"
        write(self.windows, win + "spec.md", doc("windows", extra="\n" * 8 + "`Settings.kt`"))
        for p in ("tasks.md", "test-plan.md"):
            write(self.windows, win + p, "note")
        for tree, n in ((self.desktop, 3), (self.player, 6)):
            write(tree, PLAY, (tree / PLAY).read_text() + "".join(
                f"### playback.{tree.name}{i}\nnew\n" for i in range(n)))
        (self.desktop / DESKTOP).unlink()
        for path in caps[1:]:
            write(self.desktop, path, (self.desktop / path).read_text() + "### " + path.split("/")[2] + ".desktop\nextra\n")
        write(self.desktop, ".agents/scripts/test_platform_release.py", "desktop")
        for i in range(81):
            write(self.desktop, f"{MAC}/src/main/A{i}.kt", "desktop")
        self.mac = self.commit("desktop", self.desktop)
        for i in range(6):
            write(self.player, f"specs/archive/feat{i}/spec.md", doc(f"feat{i}", "IMPLEMENTED"))
        write(self.player, ACTIVE + "/spec.md", doc("episode", "APPROVED"))
        write(self.player, ACTIVE + "/report.md", report())
        for i in range(108):
            write(self.player, f"{APP}/src/main/A{i}.kt", "changes")
        self.android = self.commit("player", self.player)
        self.git("merge", "-q", "--no-ff", "-m", "merge player", self.android)
        self.merged = self.git("rev-parse", "HEAD")
        # Keep the original nine participants on their original heads.
        self.git("switch", "-q", "--detach", self.base)
        self.assertEqual(len(self.git("worktree", "list").splitlines()), 9)
        self.assertEqual(len(self.git("diff", "--name-only", old, self.base).splitlines()), 466)
        self.assertEqual(len(self.git("diff", "--name-only", self.base, self.android).splitlines()), 117)
        self.assertEqual(len(self.git("diff", "--name-only", self.base, self.mac).splitlines()), 87)
        self.assertEqual(len(self.git("diff", "--name-only", fork, self.web).splitlines()), 60)
        raw_a = set(self.git("diff", "--name-only", fork, self.android).splitlines())
        raw_b = set(self.git("diff", "--name-only", fork, self.web).splitlines())
        self.assertEqual(len(raw_a & raw_b), 4)
