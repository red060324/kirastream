import unittest
from unittest.mock import patch
import io
import delivery_check as c

class TestDeliveryCheck(unittest.TestCase):
    def make_get(self, repo_secrets=(), drop_env=None, env_secrets=None):
        envs = [e for e in c.ENVS if e != drop_env]
        es = env_secrets if env_secrets is not None else {k: list(v) for k, v in c.ENVS.items()}
        vars_ = ["DELIVERY_BOOTSTRAP", "DELIVERY_SIGNERS", "DELIVERY_APP_ID", "DELIVERY_MAINTAINER", "DELIVERY_EXISTING", "KIRASTREAM_API_URL"]
        checks = [{"context": c.GATE, "app_id": 99}] + [{"context": j, "app_id": 15368} for j in c.d.JOBS]
        base = {
            "": {"allow_merge_commit": True, "delete_branch_on_merge": True, "has_issues": True},
            "/actions/variables?per_page=100": {"variables": [{"name": n, "value": "99" if n == "DELIVERY_APP_ID" else "v"} for n in vars_]},
            "/environments?per_page=100": {"environments": [{"name": e} for e in envs]},
            "/actions/secrets?per_page=100": {"secrets": [{"name": s} for s in repo_secrets]},
            "/branches/main": {"protected": True},
            "/branches/main/protection": {
                "required_status_checks": {"strict": True, "checks": checks},
                "required_pull_request_reviews": {},
                "enforce_admins": {"enabled": True},
                "allow_force_pushes": {"enabled": False},
                "allow_deletions": {"enabled": False},
            },
        }
        for e in c.ENVS:
            base[f"/environments/{e}"] = {"deployment_branch_policy": {"custom_branch_policies": True}}
            base[f"/environments/{e}/deployment-branch-policies"] = {"branch_policies": [{"name": "main", "type": "branch"}]}
            base[f"/environments/{e}/secrets?per_page=100"] = {"secrets": [{"name": s} for s in es.get(e, ())]}
        return base.__getitem__

    def run_check(self, **kw):
        with patch.object(c, "get", side_effect=self.make_get(**kw)), patch("sys.stdout", new_callable=io.StringIO) as out:
            return c.check(), out.getvalue()

    def test_healthy_and_legacy_repo_secrets_warn_only(self):
        legacy = [s for v in c.ENVS.values() for s in v if s != "DELIVERY_APP_KEY"]
        self.assertFalse(self.run_check()[0])
        blocked, output = self.run_check(repo_secrets=set(legacy))
        self.assertFalse(blocked)
        self.assertIn("保留了 8 项", output)

    def test_repository_secret_does_not_replace_environment_secret(self):
        values = dict(c.ENVS)
        values["ecs-production"] = values["ecs-production"] - {"ACR_PASSWORD"}
        blocked, output = self.run_check(repo_secrets=["ACR_PASSWORD"], env_secrets=values)
        self.assertTrue(blocked)
        self.assertIn("ecs-production 缺 ACR_PASSWORD", output)

    def test_missing_env_and_app_key_in_repo_block(self):
        first_env = next(iter(c.ENVS))
        self.assertTrue(self.run_check(drop_env=first_env, repo_secrets=list(c.ENVS[first_env]))[0])
        self.assertTrue(self.run_check(repo_secrets=["DELIVERY_APP_KEY"])[0])
