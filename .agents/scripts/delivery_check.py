"""Read only. Inspect setup from a maintainer account. Never print secret values."""
import json
import subprocess
import sys

import delivery as d
from delivery_controller import GATE
from release import REPO

ENVS = {
    "delivery-control": {"DELIVERY_APP_KEY"},
    "android-production": {"ANDROID_KEYSTORE_BASE64","ANDROID_STORE_PASSWORD","ANDROID_KEY_ALIAS",
                           "ANDROID_KEY_PASSWORD","ECS_HOST","ECS_SSH_KEY"},
    "ecs-production": {"ECS_HOST","ECS_SSH_KEY","ACR_USERNAME","ACR_PASSWORD"},
}


def get(path):
    result = subprocess.run(["gh","api","repos/"+REPO+path], capture_output=True)
    if result.returncode:
        raise RuntimeError("无法核实 GitHub 设置，请检查权限或资源是否存在")
    return json.loads(result.stdout)


def check():
    repo = get("")
    variables = {r["name"]:r["value"] for r in get("/actions/variables?per_page=100")["variables"]}
    environments = {e["name"] for e in get("/environments?per_page=100")["environments"]}
    secret_names = {s["name"] for s in get("/actions/secrets?per_page=100")["secrets"]}
    issues = []
    for key in ("allow_merge_commit","delete_branch_on_merge","has_issues"):
        if not repo.get(key):
            issues.append("仓库设置 "+key)
    for key in ("DELIVERY_BOOTSTRAP","DELIVERY_SIGNERS","DELIVERY_APP_ID","DELIVERY_MAINTAINER",
                "DELIVERY_EXISTING","KIRASTREAM_API_URL"):
        if not variables.get(key):
            issues.append("缺配置 "+key)
    for name, names in ENVS.items():
        if name not in environments:
            issues.append("缺受保护环境 "+name)
            continue
        env = get("/environments/"+name)
        protection = env.get("deployment_branch_policy") or {}
        if not protection.get("custom_branch_policies"):
            issues.append(name+" 未限制为 main 分支")
        else:
            policies = get("/environments/"+name+"/deployment-branch-policies")["branch_policies"]
            if [(p["name"],p.get("type")) for p in policies] != [("main","branch")]:
                issues.append(name+" 分支或标签配置有误")
        present = {s["name"] for s in get("/environments/"+name+"/secrets?per_page=100")["secrets"]}
        for missing in sorted(names-present):
            issues.append(name+" 缺 "+missing)
    if secret_names & ENVS["delivery-control"]:
        issues.append("App 私钥只能保存于 delivery-control 环境")
    retained = secret_names & (ENVS["android-production"] | ENVS["ecs-production"])
    if retained:
        print(f"警告：仓库层保留了 {len(retained)} 项生产凭据，未受环境分支策略限制。")
    if not get("/branches/main")["protected"]:
        issues.append("主干未保护")
    else:
        cfg = get("/branches/main/protection")
        checks = cfg.get("required_status_checks") or {}
        if (cfg.get("required_pull_request_reviews") is None or not checks.get("strict")
                or not cfg["enforce_admins"]["enabled"] or cfg["allow_force_pushes"]["enabled"]
                or cfg["allow_deletions"]["enabled"]):
            issues.append("核对主干 PR 要求、严格模式、管理员、强推和删除限制")
        origins = {v["context"]:str(v.get("app_id")) for v in checks.get("checks",[])}
        if origins.get(GATE) != variables.get("DELIVERY_APP_ID") or any(
                origins.get(k) != "15368" for k in d.JOBS):
            issues.append("核对三项 GitHub Actions 检查和 App 授权检查的来源")
    print("自动交付模式", variables.get("DELIVERY_MODE","关闭"))
    for issue in issues:
        print("需核实",issue)
    print("仅核对静态配置，仍须核验 App 安装、隔离仓实际事件和站内收件。")
    return bool(issues)


if __name__ == "__main__":
    try:
        sys.exit(check())
    except RuntimeError as exc:
        sys.exit(str(exc))
