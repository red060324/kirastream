"""Check the immutable registry digest across lost replies and partial reruns."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock, patch

import delivery_guard
import delivery_image as image
import ota_actions as actions
import release

A, B = "1"*40, "2"*40
IMAGE = "sha256:" + "3"*64


class RegistryPush(unittest.TestCase):
    def test_registry_lost_response_and_replay(self):
        content = IMAGE[7:]
        tag = "sha-" + A + "-" + content
        attempts = []
        registry = dict(Repository=image.REPOSITORY, Tags=[])
        state = {}

        def skopeo(cmd, *args):
            if cmd == "list-tags":
                return json.dumps(registry)
            if cmd == "copy":
                attempts.append(args)
                self.assertEqual(args[0], "--preserve-digests")
                self.assertTrue(args[-1].endswith(":" + tag))
                state[args[-1]] = content
                registry["Tags"].append(tag)
                raise subprocess.TimeoutExpired("copy", 30)
            raise AssertionError(cmd)

        with patch.dict(os.environ, GITHUB_SHA=A, GITHUB_RUN_ATTEMPT="1", DELIVERY_CONTENT=content), \
                patch.object(image, "skopeo", side_effect=skopeo), \
                patch.object(image, "candidate", return_value=("oci-archive:local", content)), \
                patch.object(image, "manifest", side_effect=lambda src: state.get(src, content)), \
                patch.object(delivery_guard, "before_write") as gate, patch.object(release, "output") as out:
            image.publish()
            image.publish()
            self.assertEqual(len(attempts), 1)
            gate.assert_called_once_with("ecs-push", IMAGE, payload={"content": content})
            self.assertEqual([c.args for c in out.call_args_list],
                             [("digest", IMAGE), ("digest", IMAGE)])
            state[attempts[0][-1]] = "0"*64
            with self.assertRaises(ValueError):
                image.publish()
            self.assertEqual(len(attempts), 1)


class RegistryHistory(unittest.TestCase):
    def setUp(self):
        self.api = Mock()
        self.run = dict(id=88, head_sha=A, workflow_id=12, path=".github/workflows/deploy-backend.yml")
        self.digest = IMAGE[7:]
        env = patch.dict(os.environ, GITHUB_SHA=A, GITHUB_RUN_ATTEMPT="2",
                         RUNNER_TEMP="/private-example", DELIVERY_CONTENT=self.digest)
        for item in (env, patch.object(actions, "client", return_value=self.api),
                     patch.object(actions, "run_info", return_value=self.run)):
            item.start()
            self.addCleanup(item.stop)
        self.pages = {1: self.make_page()}
        self.api.request.side_effect = self.reply

    def make_page(self, attempt=1, producer="build-image", content=None):
        jobs = []
        for i, (name, title) in enumerate(image.WRITERS.items()):
            job = dict(name=name, id=100+i, run_id=88, run_attempt=attempt, head_sha=A, status="completed",
                       conclusion="skipped", steps=[])
            if name == producer:
                job.update(conclusion="failure", steps=[
                    dict(name=image.PIN+(content or self.digest), number=3, status="completed", conclusion="success"),
                    dict(name=title, number=5, status="completed", conclusion="failure")])
            jobs.append(job)
        return dict(total_count=len(jobs), jobs=jobs)

    def reply(self, route):
        if route == "actions/workflows/deploy-backend.yml":
            return dict(id=12, path=".github/workflows/deploy-backend.yml")
        self.assertRegex(route, r"^actions/runs/88/attempts/\d+/jobs\?per_page=100$")
        return self.pages[int(route.split("/")[4])]

    def test_strict_detached_and_partial_attempts(self):
        with patch.dict(os.environ, GITHUB_RUN_ATTEMPT="1"):
            self.assertIsNone(image.prior_content())
            self.api.request.assert_not_called()
        self.assertEqual(image.prior_content(), self.digest)
        self.pages[1] = self.make_page(producer="push-image")
        self.assertEqual(image.prior_content(), self.digest)
        self.pages[2] = self.make_page(2, producer=None)
        self.pages[2]["jobs"].pop()
        self.pages[2]["total_count"] -= 1
        with patch.dict(os.environ, GITHUB_RUN_ATTEMPT="3"):
            self.assertEqual(image.prior_content(), self.digest)
            self.pages[2] = self.make_page(2, content="9"*64)
            with self.assertRaises(ValueError):
                image.prior_content()
        self.pages[1]["jobs"][1]["steps"][-1]["conclusion"] = "skipped"
        with patch.object(image, "skopeo") as remote, patch.object(release, "output") as output:
            image.restore()
            output.assert_called_once_with("restored", "false")
            remote.assert_not_called()

    def test_explicit_revocation_precedes_push_unknown_is_pinned(self):
        page = self.pages[1] = self.make_page(producer="push-image")
        auth = dict(name="Authorize apply", number=5, status="completed", conclusion="failure")
        guard = dict(page["jobs"][1], id=203, name="recheck-image / observe", steps=[auth])
        page["jobs"].append(guard)
        page["total_count"] += 1
        self.assertIsNone(image.prior_content())
        for obj, update in [(auth, dict(conclusion="cancelled")), (auth, dict(conclusion="success")),
                            (guard, dict(steps=[])), (guard, dict(name="recheck-deploy / observe")),
                            (page["jobs"][1]["steps"][-1], dict(conclusion="success"))]:
            with patch.dict(obj, update):
                self.assertEqual(image.prior_content(), self.digest)
        with patch.dict(guard, run_attempt=2), self.assertRaises(ValueError):
            image.prior_content()
        with patch.dict(guard, steps=[auth, auth]), self.assertRaises(ValueError):
            image.prior_content()

    def test_incomplete_attempt_cannot_be_rebuilt(self):
        def no_pin(jobs):
            jobs[0]["steps"].pop(0)

        for mutate in (no_pin, lambda j: j.pop(), lambda j: j[0].update(head_sha=B),
                       lambda j: j[0].update(id=j[1]["id"]), lambda j: j[1].update(run_id=99),
                       lambda j: j[0].update(run_attempt=2), lambda j: j[0].update(status="in_progress"),
                       lambda j: j[0]["steps"][0].update(conclusion="failure"),
                       lambda j: j[0]["steps"][0].update(number=5),
                       lambda j: j[0]["steps"][0].update(name=image.PIN+"invalid"),
                       lambda j: j[0]["steps"].append(j[0]["steps"][0])):
            self.pages[1] = self.make_page()
            mutate(self.pages[1]["jobs"])
            with self.assertRaises(ValueError):
                image.prior_content()
        self.pages[1] = self.make_page()
        for wrong in (dict(workflow_id=34), dict(path=self.run["path"] + "@feat/example")):
            with patch.dict(self.run, wrong), self.assertRaises(ValueError):
                image.prior_content()
        with patch.dict(os.environ, GITHUB_RUN_ATTEMPT="11"), self.assertRaises(ValueError):
            image.prior_content()

    def test_rehydrate_exact_bytes_without_second_push(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, RUNNER_TEMP=tmp), \
                patch.object(image, "candidate", return_value=("local", self.digest)) as candidate, \
                patch.object(image, "skopeo") as client, patch.object(delivery_guard, "before_write") as gate, \
                patch.object(image, "manifest", return_value=self.digest) as inspect, \
                patch.object(release, "output") as output:
            image.restore()
            client.assert_called_once_with("copy", "--preserve-digests",
                                           "docker://"+image.REPOSITORY+"@"+IMAGE,
                                           "oci-archive:" + str(Path(tmp, "image.tar")))
            output.assert_called_once_with("restored", "true")
            tag = "sha-" + A + "-" + self.digest
            client.return_value = json.dumps(dict(Repository=image.REPOSITORY, Tags=[tag]))
            image.publish()
            self.assertEqual(output.call_args.args, ("digest", IMAGE))
            client.return_value = json.dumps(dict(Repository=image.REPOSITORY, Tags=[]))
            with self.assertRaises(ValueError):
                image.publish()
            with patch.dict(os.environ, DELIVERY_CONTENT="f"*64):
                candidate.return_value = ("local", "f"*64)
                with self.assertRaises(ValueError):
                    image.publish()
            gate.assert_not_called()
            self.assertEqual([c.args[0] for c in client.call_args_list], ["copy", "list-tags", "list-tags"])
            inspect.return_value = "e"*64
            with self.assertRaises(ValueError):
                image.restore()
            inspect.return_value = self.digest
            with self.assertRaises(ValueError):
                image.restore()
