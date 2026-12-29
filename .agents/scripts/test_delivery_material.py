"""Offline integration tests for workflow contracts and protected transfer."""
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch
import zipfile

import delivery as d
from delivery_api import Api
import delivery_current as current
import delivery_image as image
import delivery_origin as origin
import delivery_permit as permit
import delivery_transfer as transfer
import release
from test_ci_split import parse_yaml_subset
from test_delivery_queue import A, B

SCRIPTS = Path(__file__).resolve().parent
WORKFLOWS = SCRIPTS.parents[1] / ".github/workflows"


def check_workflows(sources):
    jobs = {k: parse_yaml_subset(v)["jobs"] for k, v in sources.items()}
    for key in ("release-android", "deploy-backend"):
        source = parse_yaml_subset(sources[key])
        pre = jobs[key]["preflight"]
        if ("concurrency" in source or any(k in pre for k in ("concurrency", "environment"))
                or "secrets." in str(pre) or pre["permissions"]["contents"] != "read"):
            raise ValueError("read-only release preflight cannot hold production lock")
        receipt = jobs[key]["receipt"]
        if not all(s in receipt["if"] for s in ("always()", "!cancelled()", "!failure()")):
            raise ValueError("missing receipt gate")
    for key, name, group in [
        ("release-android", "release", "kirastream-android-release"),
        ("delivery-android-write", "execute", "kirastream-android-release"),
        *(("deploy-backend", name, "deploy-backend-ecs")
          for name in ("build-image", "push-image", "build-and-deploy")),
    ]:
        if jobs[key][name]["concurrency"]["group"] != group:
            raise ValueError("inconsistent lock")
    backend = jobs["deploy-backend"]
    builds = backend["build-image"]["steps"]
    before = next(i for i, s in enumerate(builds) if s.get("id") == "prior")
    build = next(i for i, s in enumerate(builds) if "docker/build-push-action" in s.get("uses", ""))
    if (before >= build or not builds[before]["run"].endswith("delivery_image.py restore")
            or builds[build].get("if") != "steps.prior.outputs.restored == 'false'"):
        raise ValueError("rerun may rebuild a published digest")
    for job, action in image.WRITERS.items():
        steps = backend[job]["steps"]
        index = next(i for i, s in enumerate(steps) if s.get("name") == action)
        pin = steps[index - (1 if job == "build-image" else 2)]
        value = "${{ " + ("steps.candidate" if job == "build-image" else "needs.build-image") + ".outputs.content }}"
        if (pin["name"] != image.PIN + value or pin["env"]["CONTENT"] != value
                or pin.get("if") != steps[index].get("if")):
            raise ValueError("missing prior digest")
    actual = []
    for key, raw in sources.items():
        if "secrets: inherit" in raw:
            raise ValueError("unscoped credentials")
        for name, j in jobs[key].items():
            if j.get("environment") == "delivery-control":
                if key not in ("delivery-permit", "delivery-current") or "DELIVERY_APP_KEY" not in str(j):
                    raise ValueError("unexpected control job")
            elif "DELIVERY_APP_KEY" in str(j.get("steps", [])):
                raise ValueError("app key leaked")
            uses = j.get("uses", "")
            if uses.endswith(("delivery-permit.yml", "delivery-current.yml")):
                if j.get("secrets") != {"DELIVERY_APP_KEY": "${{ secrets.DELIVERY_APP_KEY }}"}:
                    raise ValueError("missing named control input")
            if uses.endswith("delivery-android-write.yml"):
                required = {"ANDROID_PREVIEW_APPROVAL"}
                if name == "draft":
                    required.add("DELIVERY_STAGE_KEY")
                if name in ("prepare", "confirm"):
                    required.update(("ECS_HOST", "ECS_SSH_KEY"))
                if set(j["secrets"]) != required or any(v != "${{ secrets." + k + " }}" for k, v in j["secrets"].items()):
                    raise ValueError("unverified nested secret")
            steps = j.get("steps", [])
            for index, step in enumerate(steps):
                if step.get("uses", "").startswith("actions/upload-artifact"):
                    if not step["with"]["path"].endswith(".sealed") or str(step["with"]["retention-days"]) != "1":
                        raise ValueError("unprotected artifact")
                if step.get("env", {}).get("DELIVERY_GRANT") and j.get("environment") != "delivery-control":
                    if step["name"].startswith("Ready for "):
                        continue
                    before = steps[index-1]
                    key = "${{ steps." + before["id"] + ".outputs.ready_key }}"
                    op = before["id"].removeprefix("ready-")
                    if (index == 0 or before.get("name") != "Ready for " + step["name"]
                            or step["env"]["READY_KEY"] != key
                            or before["env"]["DELIVERY_GRANT"] != step["env"]["DELIVERY_GRANT"]
                            or ("delivery_submit.py " + op) not in step["run"]):
                        raise ValueError("unbound preparation or missing submit barrier")
                    actual.append(step["name"])
    expected = {title for registered in current.REQUESTS.values() for _, title in registered}
    if len(actual) != len(expected) or set(actual) != expected:
        raise ValueError("missing consumption step")
    for stage, (provider, writer) in permit.STAGES.items():
        ecs = stage.startswith("ecs-")
        job = jobs["deploy-backend" if ecs else "release-android"]["build-and-deploy" if stage == "ecs-deploy" else writer]
        if provider not in job["needs"] or ("needs." + provider + ".outputs.grant") not in str(job):
            raise ValueError("unbound output")


class Workflows(unittest.TestCase):
    def test_real_workflows_and_mutations(self):
        sources = {name: (WORKFLOWS / (name + ".yml")).read_text()
                   for name in ("release-android", "deploy-backend", "delivery-permit",
                                "delivery-android-write", "delivery-current")}
        check_workflows(sources)
        for key, old, new in [
            ("release-android", "  preflight:\n", "  preflight:\n    concurrency: kirastream-android-release\n"),
            ("deploy-backend", "  preflight:\n", "  preflight:\n    environment: ecs-production\n"),
            ("release-android", "          path: ${{ runner.temp }}/android.sealed", "          path: release.apk"),
            ("release-android", "      DELIVERY_APP_KEY: ${{ secrets.DELIVERY_APP_KEY }}", ""),
            ("release-android", "      DELIVERY_STAGE_KEY: ${{ secrets.DELIVERY_STAGE_KEY }}", ""),
            ("delivery-android-write", "group: kirastream-android-release", "group: different"),
            ("delivery-android-write", "Attach original APK", "Missing attachment"),
            ("deploy-backend", "needs.permit-image.outputs.grant", "needs.build-image.outputs.digest"),
            ("deploy-backend", "!failure()", "true"),
            ("deploy-backend", "ECS candidate sha256:", "other "),
            ("deploy-backend", "steps.prior.outputs.restored == 'false'", "true"),
            ("deploy-backend", "delivery_image.py restore", "delivery_image.py inspect"),
            ("deploy-backend", "delivery_submit.py ecs-deploy", "ota_remote.py deploy"),
            ("delivery-android-write", "steps.ready-apk.outputs.ready_key", "steps.ready-create.outputs.ready_key"),
            ("delivery-android-write", "Ready for Attach original APK", "Prepare unrelated request"),
        ]:
            changed = dict(sources)
            changed[key] = sources[key].replace(old, new)
            self.assertNotEqual(sources, changed)
            with self.subTest(old=old), self.assertRaises((ValueError, KeyError, TypeError)):
                check_workflows(changed)

    def test_no_approval_from_a_partial_or_moving_page(self):
        api = Api(release.REPO, "invalid")
        for key in ("branch_policies", "workflow_runs", "jobs", "check_runs"):
            def batch(count, ids):
                return {"total_count": count, key: [dict(id=n) for n in ids]}

            page = batch(101, range(1, 101))
            for series in ([None], [{key: []}], [batch(True, [1])], [batch(2, [1])],
                           [batch(0, [1])], [batch(1, [False])], [page, batch(100, [])],
                           [page, batch(101, [33])], [page, batch(101, [])]):
                api.request = Mock(side_effect=series)
                with self.subTest(key=key), self.assertRaises(RuntimeError):
                    api.pages("actions/runs", key)
            api.request = Mock(side_effect=[page, batch(101, [101])])
            self.assertEqual(len(api.pages("actions/runs", key)), 101)
            api.request = Mock(return_value=batch(100, range(1, 101)))
            self.assertEqual(len(api.pages("actions/runs", key)), 100)
            api.request.assert_called_once()

    def test_api_remaining_uses_core_header_only(self):
        api = Api(release.REPO, "invalid")
        response = Mock()
        response.status, response.read.return_value = 200, b"{}"
        with patch.object(api._opener, "open") as opened:
            opened.return_value.__enter__.return_value = response
            for scope, count, expected in [("core", "240", 240), ("core", "0", 0), ("core", "?", None),
                                           ("other", "30", None), ("core", "-1", None)]:
                response.headers = {"X-RateLimit-Resource": scope, "X-RateLimit-Remaining": count}
                api.request("commits/main")
                self.assertEqual(api.remaining, expected)

    def test_disposable_fetch_never_checks_out_successors(self):
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder, "source")
            clone = Path(folder, "worker")
            old = os.getcwd()
            real = subprocess.run
            try:
                d.git("init", "-q", "-b", "main", str(source))
                os.chdir(source)
                d.git("config", "user.name", "fixture")
                d.git("config", "user.email", "fixture@offline.invalid")
                Path("build").write_text("original")
                d.git("add", "build")
                d.git("commit", "-qm", "first")
                d.git("clone", "-q", "--no-local", str(source), str(clone))
                Path("later").write_text("may not be loaded")
                d.git("add", "later")
                d.git("commit", "-qm", "newer")
                main = d.git("rev-parse", "HEAD")
                os.chdir(clone)
                head = d.git("rev-parse", "HEAD")

                def local(argv, **kwargs):
                    if "fetch" in argv:
                        self.assertNotIn("fictional", str(argv))
                        self.assertNotIn("DELIVERY_APP_KEY", kwargs["env"])
                        self.assertIn("https://github.com/" + release.REPO + ".git", argv)
                        argv = [str(source) if x.startswith("https://") else x for x in argv]
                    return real(argv, **kwargs)

                with patch.dict(os.environ, GH_TOKEN="fictional", DELIVERY_APP_KEY="unavailable"), \
                        patch.object(origin.subprocess, "run", side_effect=local):
                    with origin.read_main(main):
                        self.assertEqual(d.git("show", main + ":later"), "may not be loaded")
                        self.assertEqual(d.git("rev-parse", "HEAD"), head)
                        self.assertFalse(Path("later").exists())
                    with self.assertRaises(ValueError):
                        with origin.read_main("0"*40):
                            self.fail("mismatched fetch")
                with self.assertRaises(subprocess.CalledProcessError):
                    d.git("cat-file", "-e", main + "^{commit}")
                self.assertFalse(Path(".git/FETCH_HEAD").exists())
                self.assertEqual(d.git("status", "--porcelain"), "")
            finally:
                os.chdir(old)


class SealedTransfer(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        create = """const {generateKeyPairSync} = require('node:crypto')
        const keys = generateKeyPairSync('rsa', {modulusLength: 3072,
          publicKeyEncoding: {type:'spki',format:'pem'}, privateKeyEncoding:{type:'pkcs8',format:'pem'}})
        process.stdout.write(JSON.stringify(keys))"""
        cls.keys = json.loads(subprocess.check_output(["node", "-e", create], timeout=25))

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = dict(PATH=os.environ["PATH"], GITHUB_SHA=A, GITHUB_RUN_ID="27", GITHUB_RUN_ATTEMPT="2",
                        GITHUB_REF="refs/heads/main", GITHUB_REPOSITORY=release.REPO, RUNNER_TEMP=tmp.name,
                        GITHUB_OUTPUT=str(self.root/"output"), ARTIFACT_ID="22")

    def node(self, action, lane, **options):
        env = dict(self.env)
        if action == "seal":
            env["DELIVERY_STAGE_PUBLIC_KEY"] = self.keys["publicKey"]
        else:
            env["DELIVERY_STAGE_KEY"] = self.keys["privateKey"]
        result = subprocess.run(["node", str(SCRIPTS/"delivery_stage.mjs"), action, lane],
                                env=dict(env, **options), capture_output=True, timeout=15)
        self.assertNotIn(b"PRIVATE KEY", result.stdout+result.stderr)
        return result.returncode

    def test_real_envelope_and_zip(self):
        for lane, name in [("ecs", "image.tar"), ("android", "release.apk")]:
            file, locked = self.root/name, self.root/(lane+".sealed")
            candidate = b"original bytes of signed private artifact"*128
            file.write_bytes(candidate)
            self.assertEqual(self.node("seal", lane), 0)
            self.assertNotIn(candidate[:64], locked.read_bytes())
            hashes = dict(line.split("=") for line in (self.root/"output").read_text().splitlines())
            self.env.update(SEALED_SHA=hashes["sealed"], PLAIN_SHA=hashes["plain"])
            file.unlink()
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w") as archive:
                archive.write(locked, locked.name)
            locked.unlink()
            record = dict(id=22, expired=False, workflow_run=dict(id=27, head_sha=A),
                          name=lane+"-27-2", size_in_bytes=len(buf.getvalue()))

            def download(argv, *, stdout, check, timeout):
                self.assertEqual(argv[-1], "repos/"+release.REPO+"/actions/artifacts/22/zip")
                stdout.write(buf.getvalue())

            with patch.dict(os.environ, self.env), patch.object(release, "api", return_value=record), \
                    patch.object(transfer.subprocess, "run", side_effect=download):
                for bad in (dict(id=1), dict(expired=True), dict(name=lane+"-27-1"),
                            dict(workflow_run=dict(id=27, head_sha=B)), dict(size_in_bytes=1)):
                    with patch.dict(record, bad), self.assertRaises(ValueError):
                        transfer.receive(lane)
                    self.assertFalse(locked.exists())
                transfer.receive(lane)
            for changed in (dict(GITHUB_RUN_ATTEMPT="3"), dict(GITHUB_SHA=B), dict(PLAIN_SHA="0"*64),
                            dict(SEALED_SHA="a"*64), dict(DELIVERY_STAGE_KEY="")):
                self.assertNotEqual(self.node("open", lane, **changed), 0)
                self.assertFalse(file.exists())
            self.assertEqual(self.node("open", lane), 0)
            self.assertEqual(file.read_bytes(), candidate)

    def test_read_only_app_broker_limits_and_revokes_token(self):
        # An in-process fake transport rejects any request other than these four endpoints.
        harness = r"""
        let writes=0, revoked=false
        const token="sample-expiring-value"
        global.fetch=async (url,opts)=>{
          const reply=(data,status=200)=>({ok:status<400,status,json:async()=>data})
          if (opts.redirect!=="error") throw new Error()
          if (url.endsWith('/installation')) return reply({id:3,app_id:42})
          if (url.endsWith('/installations/3/access_tokens')) {
            const body=JSON.parse(opts.body)
            if (body.repositories.join()!=="kirastream" ||
                JSON.stringify(body.permissions)!=='{"variables":"read"}') throw new Error()
            return reply({token,permissions:{variables:process.env.FAIL==="scope"?"write":"read"},
              repositories:[{full_name:process.env.GITHUB_REPOSITORY}]})
          }
          if (opts.headers.Authorization!=="Bearer "+token) throw new Error()
          if (url.endsWith('/actions/variables?per_page=100')) return reply({
            total_count:process.env.FAIL==="page"?3:2,variables:[
             {name:'DELIVERY_MODE',value:'merge'},{name:'PRIVATE_OTHER',value:'unrelated'}]},
             process.env.FAIL==="403"?403:200)
          if (url.endsWith('/installation/token')&&opts.method==="DELETE") {
            revoked=true
            return reply({},204)
          }
          writes++
          throw new Error()
        }
        process.on("exit",()=>{if(!revoked||writes)process.exitCode=9})
        await import(process.env.BROKER)
        """
        env = dict(self.env, BROKER=(SCRIPTS/"delivery_variables.mjs").as_uri(),
                   DELIVERY_APP_ID="42", DELIVERY_APP_KEY=self.keys["privateKey"])
        for case in ("", "scope", "403", "page"):
            r = subprocess.run(["node", "--input-type=module", "-e", harness],
                               capture_output=True, timeout=10, env=dict(env, FAIL=case))
            self.assertEqual(r.returncode, int(bool(case)))
            self.assertFalse(r.stderr)
            self.assertEqual(r.stdout, b"" if case else b'{"DELIVERY_MODE":"merge"}')
