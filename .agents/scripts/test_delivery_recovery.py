"""Exercise production OTA logic only against temporary files and fake services."""
import io
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import ota


class Recovery(unittest.TestCase):
    def test_health_failure_restores_then_retries(self):
        old = "KIRASTREAM_LATEST_APP_VERSION=1.5.13\nOTHER=preserved\n"
        version = "1.5.14"
        notes = "修复播放"
        good = dict(
            status="ok",
            latestVersion=version,
            minSupportedVersion="0.1.0",
            downloadUrl="https://github.com/red060324/kirastream/releases/download/android-v1.5.14/KiraStream-android-v1.5.14.apk",
            changelog=notes,
        )
        for change in (dict(status="bad"),dict(latestVersion="1.5.13"),
                       dict(downloadUrl="wrong"),dict(downloadUrl=ota.legacy_url(version)),dict(changelog="stale")):
            with self.subTest(change=change), tempfile.TemporaryDirectory() as folder:
                path = Path(folder)/"test.env"
                path.write_text(old)
                response = dict(good,**change)

                def read(url, timeout):
                    self.assertIn(url.split("8080")[-1], ("/healthz","/api/v1/app/version"))
                    return io.BytesIO(json.dumps(response).encode())

                with patch.object(ota,"Path",return_value=path), patch.object(ota.os,"fchown"), \
                        patch.object(ota,"current_api_image",return_value="registry.example/kirastream-api@sha256:abc123"), \
                        patch.object(ota.subprocess,"check_call") as restart, \
                        patch.object(ota.time,"sleep") as wait, patch.object(ota,"urlopen",read):
                    with self.assertRaisesRegex(RuntimeError,"health check failed"):
                        ota.apply(version,notes)
                    self.assertEqual(wait.call_count,20)
                    self.assertEqual(restart.call_count,2)
                    for call in restart.call_args_list:
                        self.assertEqual(call.kwargs["env"].get("KIRASTREAM_IMAGE"),
                                         "registry.example/kirastream-api@sha256:abc123")
                    self.assertEqual(path.read_text(),old)
                    response = good
                    ota.apply(version,notes)
                    expected = ota.render(old,version,notes)
                    self.assertEqual(path.read_text(),expected)
                    ota.apply(version,notes)
                    self.assertEqual(path.read_text(),expected)


class ReleaseVerification(unittest.TestCase):
    def test_incorrect_checksum_or_certificate_aborts_before_ota(self):
        import hashlib
        import release

        sample = b"test-only"
        digest = hashlib.sha256(sample).hexdigest()
        data = dict(version="1.5.14",sha="a"*40,sha256=digest,tag="android-v1.5.14")

        def fixture(command,*args):
            if command == "curl":
                target = Path(args[args.index("-o")+1])
                if target.suffix == ".apk":
                    target.write_bytes(sample)
                else:
                    target.write_text(f"{checksum}  {target.stem}\n")
                return ""
            self.assertEqual(command,"apksigner")
            return "Signer #1 certificate SHA-256 digest: incorrect"

        for checksum,reason in (("wrong","checksum mismatch"),(digest,"certificate mismatch")):
            with self.subTest(reason=reason), patch.object(release,"run",side_effect=fixture), \
                    patch.object(release,"latest",return_value="android-v1.5.14"), \
                    patch.object(release,"verify_remote_tag"), patch.object(release,"summary") as success:
                with self.assertRaisesRegex(ValueError,reason):
                    release.verify(data,Path("."),"https://example.org")
                success.assert_not_called()
