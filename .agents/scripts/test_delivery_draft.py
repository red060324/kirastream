"""Round-trip draft assets in memory, including independent reads before publication."""
from contextlib import contextmanager
from copy import deepcopy
import hashlib
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release


@contextmanager
def drafts(initial=()):
    pages, blobs = list(initial), {}

    def identify(row):
        row.setdefault("id", 120)
        row.setdefault("name", row["tag_name"])
        row.setdefault("body", "")
        row.setdefault("prerelease", False)
        row["upload_url"] = (f"https://uploads.github.com/repos/{release.REPO}/releases/{row['id']}/assets"
                              + "{?name,label}")

    for row in pages:
        identify(row)

    def gh(*args):
        if args[:2] == ("git", "ls-remote"):
            return ""
        if args[:3] == ("gh", "release", "create"):
            row = dict(tag_name=args[3], target_commitish=args[args.index("--target")+1],
                       draft=True, assets=[], body=args[-1].removeprefix("--notes="))
            identify(row)
            pages.append(row)
        elif args[:4] == ("gh", "api", "--method", "PATCH"):
            if args[4] != f"repos/{release.REPO}/releases/{pages[-1]['id']}" or args[-1] != "draft=false":
                raise AssertionError(args)
        else:
            raise AssertionError(args)
        return ""

    def upload(rid, file):
        if rid != pages[-1]["id"]:
            raise AssertionError("wrong draft ID")
        content = file.read_bytes()
        idx = 1 + len(blobs)
        blobs[idx] = content
        pages[-1]["assets"].append(dict(id=idx, name=file.name, state="uploaded", download_count=0,
            size=len(content), digest="sha256:" + hashlib.sha256(content).hexdigest()))

    def read(argv, *, stdout, check, timeout):
        if argv[:2] != ["gh", "api"] or not check or timeout != 90:
            raise AssertionError(argv)
        idx = int(argv[-1].split("/")[-1])
        pages[-1]["assets"][idx-1]["download_count"] += 1
        stdout.write(blobs[idx])

    with patch.object(release, "run", side_effect=gh) as cmd, \
            patch.object(release, "upload_asset", side_effect=upload) as send, \
            patch.object(release, "api_pages", side_effect=lambda *_: deepcopy(pages)), \
            patch.object(release.subprocess, "run", side_effect=read), \
            patch("delivery_guard.before_write") as guard:
        cmd.uploads = send
        yield cmd, guard, pages, blobs


class DraftTest(unittest.TestCase):
    def test_replaced_draft_with_its_own_consistent_manifest_cannot_be_published(self):
        with tempfile.TemporaryDirectory() as root:
            old = os.getcwd()
            try:
                os.chdir(root)
                source = Path("source")
                source.write_bytes(b"verified bytes")
                data = dict(version="1.5.12", changes=["修复"], previous="v1.5.11", sha="b"*40)
                with drafts() as (cli, gate, pages, blobs), patch.object(release, "check_apk"):
                    files = release.signed_candidate(data, Path("."), "", source)
                    record = release.PLAN.read_bytes()
                    release.write_draft(data, files)
                    blobs[1] = b"different build of the same version"
                    replaced = hashlib.sha256(blobs[1]).hexdigest()
                    blobs[2] = f"{replaced}  {files[0].name}\n".encode()
                    blobs[3] = json.dumps(dict(data, sha256=replaced), ensure_ascii=False).encode()
                    for asset in pages[0]["assets"]:
                        raw = blobs[asset["id"]]
                        asset.update(size=len(raw), digest="sha256:" + hashlib.sha256(raw).hexdigest())
                    with self.assertRaises(ValueError):
                        release.public(data, Path("."), "")
                    self.assertEqual(release.PLAN.read_bytes(), record)
                    self.assertEqual(gate.call_count, 4)
                    self.assertFalse(any("draft=false" in c.args for c in cli.call_args_list))
            finally:
                os.chdir(old)

    def test_same_draft_reused_and_swapped_content_or_digest_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            old = os.getcwd()
            try:
                os.chdir(folder)
                data = dict(version="1.5.12", changes=["修复"], previous="v1.5.11", sha="b"*40)
                source = Path("source")
                source.write_bytes(b"verified bytes")
                with drafts() as (cli, gate, pages, blobs), patch.object(release, "check_apk"):
                    files = release.signed_candidate(data, Path("."), "", source)
                    release.write_draft(data, files)
                    release.write_draft(data, files)
                    self.assertEqual(gate.call_count, 4)
                    with patch.dict(blobs, {1: b"replaced bytes"}), self.assertRaises(ValueError):
                        release.public(data, Path("."), "")
                    with patch.dict(pages[0]["assets"][0], digest="sha256:" + "0"*64), self.assertRaises(ValueError):
                        release.write_draft(data, files)
                    self.assertEqual(gate.call_count, 4)
                    release.public(data, Path("."), "")
                    self.assertEqual([x.args[0] for x in gate.call_args_list], ["draft"] * 4 + ["public"])
                    self.assertEqual([x.kwargs["request"] for x in gate.call_args_list[:4]],
                                     ["create", "apk", "checksum", "metadata"])
                    calls = [x.args[:4] for x in cli.call_args_list if x.args[0] == "gh"]
                    self.assertEqual(calls, [("gh", "release", "create", data["tag"]),
                                             ("gh", "api", "--method", "PATCH")])
                    self.assertEqual([c.args for c in cli.uploads.call_args_list], [(120, f) for f in files])
                    self.assertTrue(all(a["download_count"] > 0 for a in pages[0]["assets"]))
            finally:
                os.chdir(old)
