"""Verify an original protected checkout against current main without ever checking out a successor."""
from contextlib import contextmanager
import base64
import os
from pathlib import Path
import subprocess
import tempfile

import delivery as d
from delivery import require
from ota_actions import client, run_info
import delivery_queue as q
import release


@contextmanager
def read_main(main):
    """A push runner may predate an independent successor. Fetch only into a private object store."""
    require(q.SHA.fullmatch(main), "主干不是完整提交")
    if subprocess.run(["git", "cat-file", "-e", main + "^{commit}"], stderr=subprocess.DEVNULL).returncode == 0:
        yield
        return
    with tempfile.TemporaryDirectory() as folder:
        root = Path(folder)
        child = dict(PATH=os.environ["PATH"], HOME=folder, GIT_CONFIG_NOSYSTEM="1", GIT_TERMINAL_PROMPT="0")
        subprocess.run(["git", "init", "--bare", "-q", folder], env=child, check=True, timeout=10)
        objects = Path(d.git("rev-parse", "--git-path", "objects")).resolve(strict=True)
        token = base64.b64encode(("x-access-token:" + os.environ["GH_TOKEN"]).encode()).decode()
        child.update(GIT_ALTERNATE_OBJECT_DIRECTORIES=str(objects), GIT_CONFIG_COUNT="2",
                     GIT_CONFIG_KEY_0="http.https://github.com/.extraHeader",
                     GIT_CONFIG_VALUE_0="Authorization: Basic " + token,
                     GIT_CONFIG_KEY_1="http.followRedirects", GIT_CONFIG_VALUE_1="false")
        subprocess.run(["git", "-C", folder, "fetch", "--quiet", "--no-tags", "--no-recurse-submodules",
                        "https://github.com/" + release.REPO + ".git", "refs/heads/main"], check=True,
                       timeout=60, env=child, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        require((root / "FETCH_HEAD").read_text().split()[0] == main, "拉取期间主干变化")
        old = os.getenv("GIT_ALTERNATE_OBJECT_DIRECTORIES")
        try:
            os.environ["GIT_ALTERNATE_OBJECT_DIRECTORIES"] = str(root / "objects")
            yield
        finally:
            if old is None:
                os.environ.pop("GIT_ALTERNATE_OBJECT_DIRECTORIES", None)
            else:
                os.environ["GIT_ALTERNATE_OBJECT_DIRECTORIES"] = old


def read_plan(api, policy):
    """A read-only calculation never needs a grant or a second complete queue replay."""
    sha = os.environ["GITHUB_SHA"]
    require(policy.enforced and os.environ["GITHUB_REPOSITORY"] == api.repo == release.REPO
            and os.environ["GITHUB_REF"] == "refs/heads/main" and os.environ["GITHUB_EVENT_NAME"] == "push"
            and os.environ["DELIVERY_MODE"] == "merge" and q.SHA.fullmatch(sha)
            and d.git("rev-parse", "HEAD") == sha and sha not in policy.stopped,
            "发布计划未绑定原合入")
    signers = os.environ["DELIVERY_SIGNERS"]
    main = api.request("commits/main")["sha"]
    with read_main(main):
        chain = q.first_parent(policy.anchor, main)
        require(sha in chain, "计划不属于受管提交")
        row = q._record(api, sha, signers)
        require("android" in row.targets, "原许可未授权发版")
        for next_sha in chain[chain.index(sha)+1:]:
            require(next_sha not in policy.stopped and q._record(api, next_sha, signers).separate,
                    "后继与发布相关")
        return row.data


def verify(api, policy, lane, *, scheduling=False, allow_skip=False):
    """No scheduling-only view is accepted as a permit to write."""
    require(policy.enforced and lane in ("android", "ecs"), "缺少受管交付配置")
    env = os.environ
    run = run_info(api)
    sha, n = run["head_sha"], run["id"]
    manual = run["event"] == "workflow_dispatch"
    workflow = q.ECS if lane == "ecs" else ("release-android.yml" if manual else q.CI)
    require(q.workflow_path(run["path"], sha) == ".github/workflows/" + workflow and sha not in policy.stopped
            and not policy.replacement.startswith(sha + ":"), "原交付已停止或工作流不符")
    if manual:
        identity = api.request("actions/workflows/" + workflow)
        require(q.positive(run["workflow_id"]) and identity["id"] == run["workflow_id"] and
                identity["path"] == ".github/workflows/" + workflow, "手工作业工作流不符")
    elif scheduling:
        # Even a preflight may open a protected build environment. An older run
        # must not displace a newer one for the very same merge.
        latest = q.checked_run(api, workflow, sha)
        require(latest.number == n and latest.attempt == run["run_attempt"]
                and latest.status == "in_progress" and latest.result is None, "不是当前调度尝试")
    main = api.request("commits/main")["sha"]
    if manual:
        release.guard(sha)
        require(sha == main, "手工运行只接受当前主干")
        if lane == "ecs":
            require(env.get("DELIVERY_MANUAL_ECS") == sha, "手工 ECS 未明确许可")
        else:
            import android_preview
            android_preview.preflight()
    preview = manual and lane == "android"
    if preview:
        parents = d.git("show", "-s", "--format=%P", sha).split()
        require(len(parents) == 2 and d.git("rev-parse", sha + "^{tree}") ==
                d.git("rev-parse", parents[1] + "^{tree}") and
                not any(s.startswith(d.PREFIX) for s in
                        d.git("show", "-s", "--format=%B", parents[1]).splitlines()) and
                not any(p.startswith((".agents/", ".github/", "deploy/")) or p == "Makefile"
                        for p in d.paths(parents[0], sha)), "预览缺少非控制类的普通合入")
    with read_main(main):
        if scheduling and allow_skip and not manual and lane == "android":
            # A skip preflight issues no permit, acquires no lock, and cannot
            # depend on an earlier writer whose authorization may need retry.
            row = q._record(api, sha, env["DELIVERY_SIGNERS"])
            if "android" not in row.targets:
                require(sha in q.first_parent(policy.anchor, main), "跳过发布的提交不在主干")
                return main, row
        ledger = q.rebuild(api, policy, main, env["DELIVERY_SIGNERS"],
                           manual_run=n if manual else None, manual_start=manual and scheduling, preview_tip=preview,
                           continuing=None if manual else sha,
                           initiating=sha if scheduling and not manual else None)
        if manual:
            require(ledger.manual_allowed(sha), "仍有在途自动交付或其他手工写入")
            return main, None
        found = [row for row in ledger.records if row.sha == sha]
        require(len(found) == 1 and not ledger.gaps, "缺少完整的受管合入历史")
        row = found[0]
        require(ledger.owner(sha, lane) is row and
                all(r.separate and r.settled for r in ledger.records[ledger.records.index(row)+1:]),
                "本次任务的后继未经核实")
        if not scheduling:
            current = row.runs[lane]
            require(current.number == n and current.attempt == run["run_attempt"]
                    and current.status == "in_progress", "非最新生产尝试")
            require(lane != "android" or "ecs" not in row.outstanding, "本次部署尚未完成")
        return main, row
