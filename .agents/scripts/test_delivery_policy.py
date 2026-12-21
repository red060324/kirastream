import unittest
import delivery as d

REQ = [
    "Validate release policy and workflow tools",
    "PRE_MERGE Gate (Compliance + Go + TypeScript)",
    "Android Native Gate (JVM Unit Tests + Debug/Release APK)",
]


def mk_job(name, sha="abc1234", conclusion="success", status="completed"):
    return {"name": name, "head_sha": sha, "conclusion": conclusion, "status": status}


class TestDelivery(unittest.TestCase):
    def test_is_task(self):
        valid = ["feat/a", "fix/a", "chore/a", "docs/a", "refactor/x/y"]
        invalid = [
            "main", "release/1.0.0", "hotfix/login-bug", "feat/", "tags/v1", "feature/a",
            "feat/../foo", "feat/evil.lock", "feat/a b",
        ]
        for b in valid:
            with self.subTest(branch=b):
                self.assertIs(d.is_task(b), True)
        for b in invalid:
            with self.subTest(branch=b):
                self.assertIs(d.is_task(b), False)

    def test_needs_ecs(self):
        cases = [
            (["services/api/main.go"], True),
            (["README.md", "services/api/v1/handler.go"], True),
            (["deploy/docker-compose.ecs.yml"], True),
            ([".github/workflows/deploy-backend.yml"], True),
            ([], False),
            (["README.md", "apps/android/build.gradle"], False),
            (["services/api"], False),
            (["services/api-v2/main.go"], False),
            (["deploy/docker-compose.yml"], False),
            ([".github/workflows/deploy-backend.yaml"], False),
            (["foo/deploy/docker-compose.ecs.yml"], False),
        ]
        for paths, expected in cases:
            with self.subTest(paths=paths):
                self.assertIs(d.needs_ecs(paths), expected)

    def test_check_jobs(self):
        sha = "abc1234"
        base = [mk_job(n, sha) for n in REQ]
        cases = [
            ("exact_ok", base, True),
            ("extra_unrelated", base + [mk_job("lint", sha, "failure")], True),
            ("missing_one", base[:2], False),
            ("duplicate_req", base + [mk_job(REQ[0], sha)], False),
            ("skipped", base[:2] + [mk_job(REQ[2], sha, "skipped")], False),
            ("cancelled", base[:2] + [mk_job(REQ[2], sha, "cancelled")], False),
            ("failure", base[:2] + [mk_job(REQ[2], sha, "failure")], False),
            ("stale_sha", base[:2] + [mk_job(REQ[2], "deadbeef")], False),
            ("in_progress", base[:2] + [mk_job(REQ[2], sha, None, "in_progress")], False),
            ("dup_with_stale", base + [mk_job(REQ[0], "oldsha")], False),
        ]
        for label, jobs, expected in cases:
            with self.subTest(case=label):
                self.assertIs(d.check_jobs(jobs, sha), expected)


if __name__ == "__main__":
    unittest.main()
