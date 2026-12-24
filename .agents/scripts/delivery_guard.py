"""Main-only preflight before requesting a production environment."""
import os
import sys
import delivery as d
import release


def guard(kind):
    env = os.environ
    sha = env["GITHUB_SHA"]
    d.require(env["GITHUB_REPOSITORY"] == release.REPO and env["DELIVERY_MODE"]=="merge", "交付未启用")
    release.guard(sha)
    d.require(sha not in env.get("DELIVERY_STOPPED","").split(), "已终止的交付")
    d.require(not env.get("DELIVERY_REPLACEMENT","").startswith(sha+":"), "已有替代任务")
    if env["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        d.require(kind == "ecs" and env.get("DELIVERY_MANUAL_ECS")==sha, "手工部署必须匹配主干授权")
        return
    d.require(env["GITHUB_EVENT_NAME"]=="push","非主干推送")
    data = d.merged_intent(sha,release.REPO,env["DELIVERY_SIGNERS"])
    pr = release.merged_pr(sha)
    d.require(pr and pr["head"]["sha"] == d.git("rev-parse",sha+"^2")
              and pr["head"]["ref"] == data["branch"],"合入记录不符")
    labels = [x["name"] for x in pr["labels"] if x["name"].startswith("release:")]
    d.require(labels == ["release:"+data["policy"]] and
              release.notes(pr["body"]) == data["notes"],"合入后策略或说明变化")
    if kind == "ecs":
        d.require(data["deploy"],"未获部署许可")
    elif data["policy"] != "skip":
        release.output("ship","true")
    return data


if __name__ == "__main__":
    if sys.argv[1] == "android" and os.environ["GITHUB_EVENT_NAME"] == "workflow_dispatch":
        import android_preview
        android_preview.preflight()
        release.output("ship", "true")
    elif (sys.argv[1] == "android" and os.environ["GITHUB_EVENT_NAME"] == "push"
          and not any(line.startswith(d.PREFIX) for line in
                      d.git("show", "-s", "--format=%B", "HEAD^2").splitlines())):
        release.summary("无签署记录，跳过自动发布")
    else:
        guard(sys.argv[1])
