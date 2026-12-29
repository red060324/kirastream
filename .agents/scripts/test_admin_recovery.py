"""Comprehensive verification suite for Admin single-service recovery (V-1.a through V-11.b)."""
from __future__ import annotations

import copy
from datetime import datetime, timedelta, timezone
import gzip
import hashlib
import http.server
import io
import json
import os
from pathlib import Path
import shutil
import socketserver
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch
import urllib.request

SCRIPTS_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPTS_DIR.parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import admin_recovery as ar
import platform_release as pr


IMG_CURRENT_DIGEST = "a" * 64
IMG_TARGET_DIGEST = "b" * 64
IMG_CURRENT_REF = f"registry.example.internal/kirastream/admin@sha256:{IMG_CURRENT_DIGEST}"
IMG_TARGET_REF = f"registry.example.internal/kirastream/admin@sha256:{IMG_TARGET_DIGEST}"
IMG_CURRENT_LOCAL_ID = "sha256:" + ("1" * 64)
IMG_TARGET_LOCAL_ID = "sha256:" + ("2" * 64)
CFG_CURRENT_FP = "sha256:" + ("3" * 64)
CFG_TARGET_FP = "sha256:" + ("4" * 64)
ORIGIN_SHA = "c56ad2f85a1776fe51822da19a3cbc103d069536"
BASELINE_COUNTS = {
    "activeRooms": 2,
    "onlineConnections": 7,
    "totalDanmakus": 42,
    "filterWordCount": 5,
    "trackedProgressCount": 9,
    "fingerprintCount": 3,
}
EXPECTED_VERSION = "1.5.11"


def _sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _make_manifest(html_bytes: bytes, js_path: str, js_bytes: bytes, css_path: str, css_bytes: bytes, *, source: str = "trusted_history") -> dict:
    return {
        "source": source,
        "entry_path": "/",
        "assets": {
            "/": {"sha256": _sha256_hex(html_bytes), "content_type": "text/html"},
            js_path: {"sha256": _sha256_hex(js_bytes), "content_type": "application/javascript"},
            css_path: {"sha256": _sha256_hex(css_bytes), "content_type": "text/css"},
        },
    }


def _sample_permit(now: datetime | None = None) -> dict:
    now_dt = now or datetime.now(timezone.utc)
    html_cur = b'<!doctype html><html><head><script type="module" src="/assets/cur.js"></script><link rel="stylesheet" href="/assets/cur.css"></head><body><div id="root"></div></body></html>'
    html_tgt = b'<!doctype html><html><head><script type="module" src="/assets/tgt.js"></script><link rel="stylesheet" href="/assets/tgt.css"></head><body><div id="root"></div></body></html>'
    return {
        "permit_type": "admin_recovery",
        "permit_id": "permit-admin-001",
        "repository": "red060324/kirastream",
        "host_id": "isolated-host-01",
        "docker_context": "isolated-ctx",
        "compose_project": "kirastream-admin-drill",
        "service": "admin",
        "current_container_id": "cid-admin-current-001",
        "admin_origin": "https://admin.isolated.example",
        "proxy_mapping": {
            "external_origin": "https://admin.isolated.example",
            "upstream_service": "admin",
            "upstream_port": 80,
        },
        "expected_api_origin": "https://api.isolated.example",
        "current_image_ref": IMG_CURRENT_REF,
        "current_local_image_id": IMG_CURRENT_LOCAL_ID,
        "target_image_ref": IMG_TARGET_REF,
        "target_local_image_id": IMG_TARGET_LOCAL_ID,
        "config_fingerprints": {
            "current": CFG_CURRENT_FP,
            "target": CFG_TARGET_FP,
        },
        "trusted_static_manifest": {
            "current": _make_manifest(html_cur, "/assets/cur.js", b"console.log('cur');", "/assets/cur.css", b"body{color:#111}"),
            "target": _make_manifest(html_tgt, "/assets/tgt.js", b"console.log('tgt');", "/assets/tgt.css", b"body{color:#222}"),
        },
        "auth_policy": "token",
        "data_scope": "isolated_overview_read_only",
        "valid_until": (now_dt + timedelta(hours=1)).isoformat(),
        "rollback_allowed": True,
        "origin_sha": ORIGIN_SHA,
        "origin_attempt": "attempt-20261228-01",
        "operation_id": "op-admin-recovery-001",
    }


def _observations(permit):
    return {
        "operation_id": permit["operation_id"], "origin_attempt": permit["origin_attempt"],
        "proxy_mapping": copy.deepcopy(permit["proxy_mapping"]), "proxy_container_id": "cid-caddy-001",
        "api_container_id": "cid-api-001", "api_origin": permit["expected_api_origin"],
        "auth_policy": permit["auth_policy"], "current_compatible": True, "target_compatible": True,
        "conflicts_cleared": True, "permission_active": True,
    }


def _bind_config(permit, rendered):
    for role in ("current", "target"):
        permit["config_fingerprints"][role] = ar.compose_fingerprint(rendered, permit[role + "_image_ref"])


def _check_write_guards(case, permit, base, lock, runner, state, flag, rollback=None):
    observed = _observations(permit)
    for key, value in (("upstream_port", None), ("external_origin", None), ("upstream_port", 0),
                       ("upstream_port", True), ("upstream_port", 65536), ("upstream_port", "80")):
        changed = copy.deepcopy(permit)
        if value is None:
            del changed["proxy_mapping"][key]
        else:
            changed["proxy_mapping"][key] = value
        with case.assertRaises(ar.IdentityError):
            ar.docker_apply_admin_switch(changed, [base], lock, execute=True, runner=runner,
                                         observations=_observations(changed), rollback=rollback)
        case.assertFalse(state[flag])

    for failure in ("revoked", "nonce", "operation_id"):
        writes = []

        def interrupt(argv, **kwargs):
            proc = runner(argv, **kwargs)
            if "up" in argv:
                writes.append(argv)
                if failure != "revoked":
                    owner = json.loads(lock.read_text())
                    owner[failure] = "successor"
                    lock.write_text(json.dumps(owner))
            return proc

        def reread():
            current = dict(permit, revoked=True) if writes and failure == "revoked" else permit
            return current, observed, rollback

        with case.assertRaises(ar.UnknownStateError):
            ar.docker_apply_admin_switch(permit, [base], lock, execute=True, runner=interrupt,
                                         observations=observed, rollback=rollback, reread=reread)
        case.assertEqual(len(writes), 1)
        if failure != "revoked":
            case.assertEqual(json.loads(lock.read_text())[failure], "successor")
            lock.unlink()
        else:
            case.assertFalse(lock.exists())
        state[flag] = False


def _sample_live_state(permit: dict) -> dict:
    return {
        "running": True,
        "host_id": permit["host_id"],
        "docker_context": permit["docker_context"],
        "compose_project": permit["compose_project"],
        "service": "admin",
        "container_id": permit["current_container_id"],
        "container_name": "kirastream-admin",
        "image_id": permit["current_local_image_id"],
        "platform": "linux/amd64",
        "config_fingerprint": permit["config_fingerprints"]["current"],
        "origin_attempt": permit["origin_attempt"],
        "proxy_mapping": copy.deepcopy(permit["proxy_mapping"]),
        "other_services": {
            "api": {"container_id": "cid-api-001", "state": "running"},
            "caddy": {"container_id": "cid-caddy-001", "state": "running"},
        },
    }


def _sample_prepulled(platform: str = "linux/amd64") -> dict:
    return {
        IMG_CURRENT_REF: {
            "local_image_id": IMG_CURRENT_LOCAL_ID,
            "repo_digests": [IMG_CURRENT_REF],
            "platform": platform,
            "locally_built": False,
        },
        IMG_TARGET_REF: {
            "local_image_id": IMG_TARGET_LOCAL_ID,
            "repo_digests": [IMG_TARGET_REF],
            "platform": platform,
            "locally_built": False,
        },
    }


def _sample_lock(permit: dict, now: datetime | None = None) -> dict:
    now_dt = now or datetime.now(timezone.utc)
    return {
        "held": True,
        "owner_operation_id": permit["operation_id"],
        "expires_at": (now_dt + timedelta(minutes=5)).isoformat(),
        "timed_out": False,
        "bypass_writers": [],
        "manual_concurrent_edit": False,
    }


class _ThreadedHTTPServer(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


def _start_server(handler_cls):
    server = _ThreadedHTTPServer(("127.0.0.1", 0), handler_cls)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server, thread, f"http://127.0.0.1:{server.server_address[1]}"


def _stop_server(server, thread):
    server.shutdown()
    server.server_close()
    thread.join(timeout=3)


def _ensure_admin_dist(test_case: unittest.TestCase) -> Path:
    dist_dir = REPO_ROOT / "apps" / "admin" / "dist"
    assets_dir = dist_dir / "assets"
    if assets_dir.is_dir() and list(assets_dir.glob("*.js")) and list(assets_dir.glob("*.css")):
        return dist_dir
    if (REPO_ROOT / "node_modules").is_dir() and shutil.which("npm"):
        proc = subprocess.run(
            ["npm", "--workspace=@kirastream/admin", "run", "build"],
            cwd=str(REPO_ROOT),
            text=True,
            capture_output=True,
        )
        test_case.assertEqual(proc.returncode, 0, proc.stderr)
        return dist_dir
    tmp = tempfile.TemporaryDirectory(prefix="ks_admin_dist_fallback_")
    test_case.addCleanup(tmp.cleanup)
    root = Path(tmp.name)
    (root / "assets").mkdir(parents=True, exist_ok=True)
    (root / "index.html").write_text(
        '<!doctype html><html lang="zh-CN"><head><title>KiraStream Admin</title>'
        '<script type="module" crossorigin src="/assets/index-fallback.js"></script>'
        '<link rel="stylesheet" crossorigin href="/assets/index-fallback.css"></head>'
        '<body><div id="root"></div></body></html>',
        encoding="utf-8",
    )
    (root / "assets" / "index-fallback.js").write_text(
        'const GS="http://127.0.0.1:8080";async function Tu(f,c){return fetch(`${GS}${f}`,c)}'
        'const Eu={getOverview:()=>Tu("/api/v1/admin/overview")};',
        encoding="utf-8",
    )
    (root / "assets" / "index-fallback.css").write_text("body{margin:0;background:#0f172a;}", encoding="utf-8")
    return root


class AdminRecoveryTests(unittest.TestCase):
    def test_v1a_entry_regression_and_workflow_isolation(self):
        iso = ar.verify_workflow_isolation(REPO_ROOT)
        self.assertTrue(iso["ok"], iso)
        self.assertTrue(iso["web_client_ready"])
        self.assertIn("release-web.yml", iso["workflows_checked"])
        self.assertIn("release-android.yml", iso["workflows_checked"])
        self.assertIn("deploy-backend.yml", iso["workflows_checked"])
        self.assertTrue(pr.check_target_readiness("web", str(REPO_ROOT)))

        with tempfile.TemporaryDirectory(prefix="ks_admin_web_unready_") as tmp_dir:
            unready_root = Path(tmp_dir)
            shutil.copytree(REPO_ROOT / ".github" / "workflows", unready_root / ".github" / "workflows")
            shutil.copytree(REPO_ROOT / "deploy", unready_root / "deploy")
            unready_iso = ar.verify_workflow_isolation(unready_root)
            self.assertTrue(unready_iso["ok"], unready_iso)
            self.assertFalse(unready_iso["web_client_ready"])
            with self.assertRaisesRegex(ValueError, "missing apps/web/package.json"):
                pr.check_target_readiness("web", str(unready_root))

    def test_v2a_missing_target_ecs_build_only_and_web_masquerade(self):
        permit = _sample_permit()
        live = _sample_live_state(permit)
        pre = _sample_prepulled()
        lock = _sample_lock(permit)

        # 1. Real deploy/docker-compose.ecs.yml has no admin service
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(
                permit,
                live,
                compose_config=REPO_ROOT / "deploy" / "docker-compose.ecs.yml",
                pre_pulled_images=pre,
                lock_state=lock,
            )
        self.assertEqual(ctx.exception.code, "ecs_compose_missing_admin_service")

        # 2. Real deploy/docker-compose.prod.yml build-only template without running container
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(
                permit,
                {"running": False, "container_id": ""},
                compose_config=REPO_ROOT / "deploy" / "docker-compose.prod.yml",
                pre_pulled_images=pre,
                lock_state=lock,
            )
        self.assertEqual(ctx.exception.code, "build_only_template_without_running_instance")

        # 3. Missing historical config fingerprint
        bad_cfg = copy.deepcopy(permit)
        bad_cfg["config_fingerprints"] = {"current": CFG_CURRENT_FP}
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.validate_admin_recovery_permit(bad_cfg)
        self.assertEqual(ctx.exception.code, "missing_historical_config")

        # 4. Missing or untrusted (live-probe) static manifest
        bad_man = copy.deepcopy(permit)
        bad_man["trusted_static_manifest"]["target"]["source"] = "live_probe"
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.validate_admin_recovery_permit(bad_man)
        self.assertEqual(ctx.exception.code, "untrusted_static_manifest_source")

        # 5. Missing pre-pulled historical image
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(
                permit,
                live,
                pre_pulled_images={IMG_CURRENT_REF: pre[IMG_CURRENT_REF]},
                lock_state=lock,
            )
        self.assertEqual(ctx.exception.code, "missing_prepulled_image")

        # 6. Web client site masquerading as Admin (via proxy mapping, site_kind, and web_site_identity)
        web_permit = copy.deepcopy(permit)
        web_permit["proxy_mapping"]["upstream_service"] = "web"
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.validate_admin_recovery_permit(web_permit)
        self.assertEqual(ctx.exception.code, "web_site_cannot_substitute_admin")

        web_live = copy.deepcopy(live)
        web_live["site_kind"] = "web"
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(permit, web_live, pre_pulled_images=pre, lock_state=lock)
        self.assertEqual(ctx.exception.code, "web_site_cannot_substitute_admin")

        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(
                permit,
                live,
                pre_pulled_images=pre,
                lock_state=lock,
                web_site_identity={"origin": permit["admin_origin"], "container_id": "cid-web"},
            )
        self.assertEqual(ctx.exception.code, "web_site_cannot_substitute_admin")

    def test_v3a_item_by_item_mismatches_and_post_prepull_swap(self):
        permit = _sample_permit()
        live = _sample_live_state(permit)
        pre = _sample_prepulled()
        lock = _sample_lock(permit)

        rendered = {"name": permit["compose_project"], "services": {
            "admin": {"build": {"context": "."}}, "caddy": {"ports": ["51980:80"]}}}
        _bind_config(permit, rendered)
        live["config_fingerprint"] = permit["config_fingerprints"]["current"]
        ok = ar.verify_admin_live_target(
            permit,
            live,
            compose_config=rendered,
            pre_pulled_images=pre,
            lock_state=lock,
            expected_repo="red060324/kirastream",
        )
        self.assertTrue(ok["ok"])

        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "rendered.json"
            rendered["services"]["caddy"]["ports"] = ["51990:80"]
            path.write_text(json.dumps(rendered))
            for doc in (rendered, path, str(path), path.read_text()):
                with self.assertRaises(ar.IdentityError) as caught:
                    ar.verify_admin_live_target(permit, live, compose_config=doc)
                self.assertEqual(caught.exception.code, "config_fingerprint_mismatch")

        mismatches = [
            ("host_id", "wrong-host", "host_mismatch"),
            ("docker_context", "wrong-ctx", "docker_context_mismatch"),
            ("compose_project", "other-project", "compose_project_mismatch"),
            ("container_id", "cid-admin-same-name-decoy", "container_id_mismatch"),
            ("image_id", "sha256:" + "9" * 64, "live_image_id_mismatch"),
            ("config_fingerprint", "sha256:" + "8" * 64, "config_fingerprint_mismatch"),
            ("origin_attempt", "attempt-other", "origin_attempt_mismatch"),
        ]
        for field, bad_val, expected_code in mismatches:
            mutated = copy.deepcopy(live)
            mutated[field] = bad_val
            with self.assertRaises(ar.IdentityError, msg=f"field={field}") as ctx:
                ar.verify_admin_live_target(permit, mutated, pre_pulled_images=pre, lock_state=lock)
            self.assertEqual(ctx.exception.code, expected_code)

        # Wrong image platform
        bad_plat = copy.deepcopy(pre)
        bad_plat[IMG_TARGET_REF]["platform"] = "linux/arm64"
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(permit, live, pre_pulled_images=bad_plat, lock_state=lock)
        self.assertEqual(ctx.exception.code, "image_platform_mismatch")

        # Locally rebuilt untrusted image
        rebuilt = copy.deepcopy(pre)
        rebuilt[IMG_TARGET_REF]["locally_built"] = True
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(permit, live, pre_pulled_images=rebuilt, lock_state=lock)
        self.assertEqual(ctx.exception.code, "untrusted_locally_rebuilt_image")

        # Floating tag or tag+digest rejected
        for floating in (
            "registry.example.internal/kirastream/admin:latest",
            "registry.example.internal/kirastream/admin:v1.2.3",
            f"registry.example.internal/kirastream/admin:v1.2.3@sha256:{IMG_TARGET_DIGEST}",
        ):
            bad_p = copy.deepcopy(permit)
            bad_p["target_image_ref"] = floating
            with self.assertRaises(ar.IdentityError):
                ar.validate_admin_recovery_permit(bad_p)

        # Container swapped AFTER pre-pull (re-checked inside mutex)
        swapped_live = copy.deepcopy(live)
        swapped_live["container_id"] = "cid-replaced-after-prepull"
        swapped_live["image_id"] = "sha256:" + "7" * 64
        with self.assertRaises(ar.IdentityError) as ctx:
            ar.verify_admin_live_target(permit, swapped_live, pre_pulled_images=pre, lock_state=lock)
        self.assertEqual(ctx.exception.code, "container_id_mismatch")

    def test_v4a_authorization_scope_repo_spoof_lock_and_proxy_diff(self):
        permit = _sample_permit()
        live = _sample_live_state(permit)
        pre = _sample_prepulled()
        lock = _sample_lock(permit)

        # API deploy / OTA / queue permits cannot substitute
        for bad_type in ("api_deploy", "ecs_deploy", "web_deploy", "ota_live_metadata", "delivery_queue_isolation"):
            bad = copy.deepcopy(permit)
            bad["permit_type"] = bad_type
            with self.assertRaises(ar.AuthorizationError) as ctx:
                ar.validate_admin_recovery_permit(bad)
            self.assertEqual(ctx.exception.code, "wrong_permit_type")

        bad_src = copy.deepcopy(permit)
        bad_src["grant_source"] = "20261228-ota-live-metadata"
        with self.assertRaises(ar.AuthorizationError) as ctx:
            ar.validate_admin_recovery_permit(bad_src)
        self.assertEqual(ctx.exception.code, "forbidden_grant_source")

        # Same-name repository spoofing
        spoofed = copy.deepcopy(permit)
        spoofed["repository"] = "attacker-org/kirastream"
        with self.assertRaises(ar.AuthorizationError) as ctx:
            ar.validate_admin_recovery_permit(spoofed, expected_repo="red060324/kirastream")
        self.assertEqual(ctx.exception.code, "repository_mismatch")

        # Revoked permit
        with self.assertRaises(ar.AuthorizationError) as ctx:
            ar.validate_admin_recovery_permit(permit, revoked_permits={permit["operation_id"]})
        self.assertEqual(ctx.exception.code, "permit_revoked")

        # Expired permit
        expired = copy.deepcopy(permit)
        expired["valid_until"] = (datetime.now(timezone.utc) - timedelta(seconds=10)).isoformat()
        with self.assertRaises(ar.AuthorizationError) as ctx:
            ar.validate_admin_recovery_permit(expired)
        self.assertEqual(ctx.exception.code, "permit_expired")

        # Lock held by another writer / bypass writer
        other_lock = copy.deepcopy(lock)
        other_lock["owner_operation_id"] = "op-other-999"
        with self.assertRaises(ar.LockError) as ctx:
            ar.verify_admin_live_target(permit, live, pre_pulled_images=pre, lock_state=other_lock)
        self.assertEqual(ctx.exception.code, "lock_held_by_other")

        bypass_lock = copy.deepcopy(lock)
        bypass_lock["bypass_writers"] = ["manual-ssh-session"]
        with self.assertRaises(ar.LockError) as ctx:
            ar.verify_admin_live_target(permit, live, pre_pulled_images=pre, lock_state=bypass_lock)
        self.assertEqual(ctx.exception.code, "bypass_writer_detected")

        # Conflicting OTA API rebuild active on host
        with self.assertRaises(ar.LockError) as ctx:
            ar.validate_admin_recovery_permit(
                permit,
                active_conflicts=[
                    {"id": "20261228-ota-live-metadata", "status": "running", "host_id": permit["host_id"], "affects": ["api_rebuild"]}
                ],
            )
        self.assertEqual(ctx.exception.code, "conflicting_task_active")

        # Override modifying proxy/caddy or leaving build enabled rejected
        base_cfg = {
            "name": permit["compose_project"],
            "services": {
                "caddy": {"image": "caddy:2-alpine", "ports": ["80:80", "443:443"]},
                "api": {"image": "api@sha256:" + "c" * 64},
                "admin": {"build": {"context": ".."}, "container_name": "kirastream-admin", "restart": "unless-stopped"},
            },
            "volumes": {"api_data": {}},
        }
        mutated_proxy = copy.deepcopy(base_cfg)
        mutated_proxy["services"]["admin"] = {"image": IMG_TARGET_REF, "container_name": "kirastream-admin", "restart": "unless-stopped"}
        mutated_proxy["services"]["caddy"]["ports"] = ["8080:80"]
        with self.assertRaises(ar.ConfigDiffError) as ctx:
            ar.verify_admin_compose_diff(base_cfg, mutated_proxy, IMG_TARGET_REF, expected_project_name=permit["compose_project"])
        self.assertEqual(ctx.exception.code, "forbidden_compose_diff")

        still_builds = copy.deepcopy(base_cfg)
        still_builds["services"]["admin"]["image"] = IMG_TARGET_REF
        with self.assertRaises(ar.ConfigDiffError) as ctx:
            ar.verify_admin_compose_diff(base_cfg, still_builds, IMG_TARGET_REF, expected_project_name=permit["compose_project"])
        self.assertEqual(ctx.exception.code, "build_not_disabled_in_override")

    def test_v10a_api_dependency_mutations_and_no_backward_mutation(self):
        good_snapshot = {
            "instance_id": "api-inst-1",
            "auth_policy": "token",
            "overview_payload": {**BASELINE_COUNTS, "serverVersion": EXPECTED_VERSION},
        }
        res = ar.check_api_compatibility(
            good_snapshot,
            expected_auth_policy="token",
            expected_api_version=EXPECTED_VERSION,
            previous_api_instance_id="api-inst-1",
        )
        self.assertTrue(res["ok"])
        self.assertFalse(res["api_mutated"])

        # Missing required numeric field
        missing_field = copy.deepcopy(good_snapshot)
        del missing_field["overview_payload"]["fingerprintCount"]
        res_missing = ar.check_api_compatibility(missing_field, expected_auth_policy="token")
        self.assertFalse(res_missing["ok"])
        self.assertEqual(res_missing["reason"], "overview_schema_incompatible")
        self.assertIn("fingerprintCount", res_missing["missing_fields"])

        # Bool masquerading as int rejected
        bool_field = copy.deepcopy(good_snapshot)
        bool_field["overview_payload"]["activeRooms"] = True
        res_bool = ar.check_api_compatibility(bool_field, expected_auth_policy="token")
        self.assertFalse(res_bool["ok"])
        self.assertIn("activeRooms", res_bool["invalid_fields"])

        # Auth policy mismatch
        res_auth = ar.check_api_compatibility(good_snapshot, expected_auth_policy="tokenless")
        self.assertFalse(res_auth["ok"])
        self.assertEqual(res_auth["reason"], "auth_policy_mismatch")

        # API replaced by another task during verification -> requires recheck
        res_changed = ar.check_api_compatibility(
            good_snapshot,
            expected_auth_policy="token",
            previous_api_instance_id="api-inst-old",
        )
        self.assertFalse(res_changed["ok"])
        self.assertTrue(res_changed["needs_recheck"])
        self.assertEqual(res_changed["reason"], "api_instance_changed")

        # Refuses to mutate API/auth/data to appease old Admin bundle
        with self.assertRaises(ar.CompatibilityError) as ctx:
            ar.check_api_compatibility(good_snapshot, mutate_api_requested=True)
        self.assertEqual(ctx.exception.code, "api_mutation_forbidden")

    def test_v10b_real_admin_build_bundle_api_target_and_browser_metadata(self):
        dist_dir = _ensure_admin_dist(self)

        # Default build embeds http://127.0.0.1:8080; must fail even if restricted_probe_ok=True
        default_audit = ar.audit_admin_bundle_api_target(
            dist_dir,
            "https://api.isolated.example",
            admin_origin="https://admin.isolated.example",
            restricted_probe_ok=True,
        )
        self.assertFalse(default_audit["ok"])
        self.assertFalse(default_audit["browser_connection_ok"])
        self.assertTrue(default_audit["restricted_probe_masked_prevented"])
        self.assertIn("loopback_api_target", default_audit["reasons"])
        self.assertIn("api_origin_mismatch", default_audit["reasons"])

        # Old host baked into bundle + restricted_probe_ok=True must still fail
        old_host_js = {
            "index.js": 'const GS="https://old-api.example.com";async function Tu(f){return fetch(`${GS}${f}`)}Tu("/api/v1/admin/overview");'
        }
        old_audit = ar.audit_admin_bundle_api_target(
            old_host_js,
            "https://api.isolated.example",
            admin_origin="https://admin.isolated.example",
            browser_requests=[
                {"url": "https://old-api.example.com/api/v1/admin/overview", "method": "GET", "has_auth_header": True}
            ],
            restricted_probe_ok=True,
        )
        self.assertFalse(old_audit["ok"])
        self.assertTrue(old_audit["restricted_probe_masked_prevented"])
        self.assertIn("api_origin_mismatch", old_audit["reasons"])
        self.assertIn("browser_token_leak_to_wrong_target", old_audit["reasons"])

        # Valid bundle + CORS preflight failure -> still fails
        valid_js = {
            "index.js": 'const GS="https://api.isolated.example";async function Tu(f){return fetch(`${GS}${f}`)}Tu("/api/v1/admin/overview");'
        }
        cors_fail = ar.audit_admin_bundle_api_target(
            valid_js,
            "https://api.isolated.example",
            admin_origin="https://admin.isolated.example",
            cors_preflight={"ok": False, "status": 403, "allow_origin": "https://other.example"},
            restricted_probe_ok=True,
        )
        self.assertFalse(cors_fail["ok"])
        self.assertFalse(cors_fail["cors_ok"])
        self.assertIn("cors_preflight_failed", cors_fail["reasons"])

        # Valid bundle + valid CORS preflight + valid browser requests -> PASS
        good_audit = ar.audit_admin_bundle_api_target(
            valid_js,
            "https://api.isolated.example",
            admin_origin="https://admin.isolated.example",
            web_origin="https://web.isolated.example",
            cors_preflight={"ok": True, "status": 204, "allow_origin": "https://admin.isolated.example"},
            browser_requests=[
                {"url": "https://admin.isolated.example/", "method": "GET", "status": 200},
                {
                    "url": "https://api.isolated.example/api/v1/admin/overview",
                    "method": "GET",
                    "status": 200,
                    "content_type": "application/json",
                    "has_auth_header": False,
                },
            ],
        )
        self.assertTrue(good_audit["ok"], good_audit)
        self.assertEqual(good_audit["browser_overview_hits"], 1)

        # Also verify a REAL Vite build with VITE_API_BASE_URL injected into a temp outDir
        if (REPO_ROOT / "node_modules").is_dir() and shutil.which("npx"):
            with tempfile.TemporaryDirectory(prefix="ks_admin_vite_api_") as tmp_dist:
                env = dict(os.environ, VITE_API_BASE_URL="https://api.isolated.example")
                proc = subprocess.run(
                    ["npx", "--workspace=@kirastream/admin", "vite", "build", "--outDir", tmp_dist],
                    cwd=str(REPO_ROOT),
                    env=env,
                    text=True,
                    capture_output=True,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr)
                built_audit = ar.audit_admin_bundle_api_target(
                    Path(tmp_dist),
                    "https://api.isolated.example",
                    admin_origin="https://admin.isolated.example",
                )
                self.assertTrue(built_audit["ok"], built_audit)
                self.assertTrue(built_audit["expected_api_origin_matched"])

    def test_v10c_compose_override_real_docker_config_diff_and_controlled_switch(self):
        permit = _sample_permit()
        override = ar.build_admin_override_compose(IMG_TARGET_REF)
        self.assertTrue(override["temporary_override_only"])
        self.assertFalse(override["persistent_template_modified"])
        self.assertIn("build: !reset null", override["yaml"])
        self.assertIn(IMG_TARGET_REF, override["yaml"])

        with tempfile.TemporaryDirectory(prefix="ks_admin_v10c_") as tmp:
            base_yml = Path(tmp) / "docker-compose.base.yml"
            over_yml = Path(tmp) / "override.yml"
            base_text = (
                f"name: {permit['compose_project']}\n"
                "services:\n"
                "  caddy:\n"
                "    image: caddy:2-alpine\n"
                "    container_name: kirastream-caddy\n"
                "  api:\n"
                "    image: alpine:3.20\n"
                "    container_name: kirastream-api\n"
                "  admin:\n"
                "    build:\n"
                "      context: .\n"
                "      dockerfile: Dockerfile\n"
                "      args:\n"
                "        VITE_API_BASE_URL: https://api.isolated.example\n"
                "    container_name: kirastream-admin\n"
                "    restart: unless-stopped\n"
            )
            base_yml.write_text(base_text, encoding="utf-8")
            over_yml.write_text(override["yaml"], encoding="utf-8")
            base_sha_before = _sha256_hex(base_yml.read_bytes())

            # Real docker compose config --format json verification when Docker Compose v2+ is available
            has_compose = (
                shutil.which("docker") is not None
                and subprocess.run(["docker", "compose", "version"], capture_output=True).returncode == 0
            )
            if has_compose:
                r_base = subprocess.run(
                    ["docker", "compose", "--project-name", permit["compose_project"], "-f", str(base_yml), "config", "--format", "json"],
                    text=True,
                    capture_output=True,
                )
                r_over = subprocess.run(
                    ["docker", "compose", "--project-name", permit["compose_project"], "-f", str(base_yml), "-f", str(over_yml), "config", "--format", "json"],
                    text=True,
                    capture_output=True,
                )
                self.assertEqual(r_base.returncode, 0, r_base.stderr)
                self.assertEqual(r_over.returncode, 0, r_over.stderr)
                diff = ar.verify_admin_compose_diff(
                    r_base.stdout,
                    r_over.stdout,
                    IMG_TARGET_REF,
                    expected_project_name=permit["compose_project"],
                )
                self.assertTrue(diff["ok"])
                self.assertEqual(diff["changed_paths"], ["services.admin.image"])
                self.assertTrue(diff["build_disabled"])

                # Misapplying override to a wrong/new Compose project fails with zero switch
                with self.assertRaises(ar.ConfigDiffError) as ctx:
                    ar.verify_admin_compose_diff(
                        r_base.stdout,
                        r_over.stdout,
                        IMG_TARGET_REF,
                        expected_project_name="brand-new-wrong-project",
                    )
                self.assertEqual(ctx.exception.code, "compose_project_mismatch")

            # Verify exact targeted single-service replace command
            cmd = ar.build_admin_replace_command(
                permit["compose_project"],
                [base_yml],
                over_yml,
                docker_context=permit["docker_context"],
            )
            self.assertEqual(
                cmd["argv"][-7:],
                ["up", "-d", "--no-build", "--pull", "never", "--no-deps", "admin"],
            )
            self.assertNotIn("--build", cmd["argv"])

            # Verify controlled apply flow with simulated Docker runner (zero build, sibling unchanged, lock/temp cleaned)
            rendered_base = {
                "name": permit["compose_project"],
                "services": {
                    "caddy": {"image": "caddy:2-alpine"},
                    "api": {"image": "alpine:3.20"},
                    "admin": {"build": {"context": "."}, "container_name": "kirastream-admin"},
                },
            }
            rendered_over = {
                "name": permit["compose_project"],
                "services": {
                    "caddy": {"image": "caddy:2-alpine"},
                    "api": {"image": "alpine:3.20"},
                    "admin": {"image": IMG_TARGET_REF, "container_name": "kirastream-admin"},
                },
            }
            state = {"switched": False, "calls": []}

            def fake_runner(argv, text=True, capture_output=True):
                state["calls"].append(argv)
                if "info" in argv:
                    return subprocess.CompletedProcess(argv, 0, "isolated-host-01", "")
                if "--hash" in argv:
                    return subprocess.CompletedProcess(argv, 0, "admin " + "e" * 64, "")
                if "config" in argv:
                    is_override = sum(1 for a in argv if a == "-f") >= 2
                    return subprocess.CompletedProcess(argv, 0, json.dumps(rendered_over if is_override else rendered_base), "")
                if "up" in argv:
                    self.assertIn("--no-build", argv)
                    self.assertIn("--no-deps", argv)
                    self.assertEqual(argv[-1], "admin")
                    state["switched"] = True
                    return subprocess.CompletedProcess(argv, 0, "Container kirastream-admin Recreated\n", "")
                if "ps" in argv:
                    cid = "cid-admin-new-002" if state["switched"] else permit["current_container_id"]
                    out = f"{cid}\tadmin\trunning\ncid-api-001\tapi\trunning\ncid-caddy-001\tcaddy\trunning\n"
                    return subprocess.CompletedProcess(argv, 0, out, "")
                if "inspect" in argv and "image" not in argv:
                    img = IMG_TARGET_LOCAL_ID if state["switched"] else IMG_CURRENT_LOCAL_ID
                    cid = "cid-admin-new-002" if state["switched"] else permit["current_container_id"]
                    return subprocess.CompletedProcess(argv, 0, json.dumps([{"Id": cid, "Image": img, "State": {"Running": True}, "Config": {"Labels": {"com.docker.compose.config-hash": "e" * 64}}}]), "")
                if "image" in argv and "inspect" in argv:
                    if "--format" in argv:
                        return subprocess.CompletedProcess(argv, 0, "linux/amd64\n", "")
                    ref = argv[-1]
                    if ref == IMG_CURRENT_REF:
                        return subprocess.CompletedProcess(
                            argv, 0, json.dumps([{"Id": IMG_CURRENT_LOCAL_ID, "RepoDigests": [IMG_CURRENT_REF], "Os": "linux", "Architecture": "amd64"}]), ""
                        )
                    return subprocess.CompletedProcess(
                        argv, 0, json.dumps([{"Id": IMG_TARGET_LOCAL_ID, "RepoDigests": [IMG_TARGET_REF], "Os": "linux", "Architecture": "amd64"}]), ""
                    )
                return subprocess.CompletedProcess(argv, 1, "", f"unexpected argv: {argv}")

            lock_file = Path(tmp) / "recovery.lock"
            _bind_config(permit, rendered_base)
            observations = _observations(permit)
            for cfg in (rendered_base, rendered_over):
                cfg["services"]["caddy"]["ports"] = ["51990:80"]
            with self.assertRaisesRegex(ar.IdentityError, "configuration differs"):
                ar.docker_apply_admin_switch(permit, [base_yml], lock_file, execute=True,
                                             observations=observations, runner=fake_runner)
            self.assertFalse(state["switched"])
            for cfg in (rendered_base, rendered_over):
                del cfg["services"]["caddy"]["ports"]
            for key, value in (("proxy_mapping", {}), ("api_container_id", "old"), ("permission_active", False),
                               ("target_compatible", False), ("origin_attempt", "wrong")):
                with self.assertRaises(ar.AdminRecoveryError):
                    ar.docker_apply_admin_switch(permit, [base_yml], lock_file, execute=True,
                                                 observations=dict(observations, **{key: value}), runner=fake_runner)
                self.assertFalse(state["switched"])
            for bad in (dict(permit, host_id="other"), dict(permit, config_fingerprints={"current": CFG_CURRENT_FP, "target": CFG_TARGET_FP})):
                with self.assertRaises(ar.IdentityError):
                    ar.docker_apply_admin_switch(bad, [base_yml], lock_file, execute=True,
                                                 observations=observations, runner=fake_runner)
                self.assertFalse(state["switched"])
            _check_write_guards(self, permit, base_yml, lock_file, fake_runner, state, "switched")
            applied = ar.docker_apply_admin_switch(
                permit,
                [base_yml],
                lock_file,
                execute=True,
                observations=observations, runner=fake_runner,
            )
            self.assertTrue(applied["ok"])
            self.assertTrue(applied["executed"])
            self.assertEqual(applied["verified_image_id"], IMG_TARGET_LOCAL_ID)
            self.assertTrue(applied["other_services_unchanged"])
            self.assertFalse(lock_file.exists())
            self.assertEqual(_sha256_hex(base_yml.read_bytes()), base_sha_before)

    def test_v10d_real_localhost_static_assets_stale_missing_bad_css_and_200_html_fallback(self):
        dist_dir = _ensure_admin_dist(self)
        manifest = ar.build_static_manifest_from_dir(dist_dir, source="trusted_history")
        html_bytes = (dist_dir / "index.html").read_bytes()
        js_path = next(p for p in manifest["assets"] if p.endswith(".js"))
        css_path = next(p for p in manifest["assets"] if p.endswith(".css"))
        js_bytes = (dist_dir / js_path.lstrip("/")).read_bytes()
        css_bytes = (dist_dir / css_path.lstrip("/")).read_bytes()

        origin_routes = {
            "/": (200, "text/html; charset=utf-8", html_bytes, False),
            js_path: (200, "application/javascript; charset=utf-8", js_bytes, False),
            css_path: (200, "text/css; charset=utf-8", css_bytes, False),
        }
        external_routes = {
            "/": (200, "text/html; charset=utf-8", html_bytes, True),  # gzip encoded
            js_path: (200, "text/javascript; charset=utf-8", js_bytes, True),  # gzip encoded
            css_path: (200, "text/css; charset=utf-8", css_bytes, True),
        }

        def make_handler(routes_ref):
            class StaticHandler(http.server.BaseHTTPRequestHandler):
                def log_message(self, format, *args):
                    return

                def do_GET(self):
                    entry = routes_ref.get(self.path)
                    if not entry:
                        self.send_response(404)
                        self.end_headers()
                        return
                    status, ctype, body, use_gzip = entry
                    payload = gzip.compress(body) if use_gzip else body
                    self.send_response(status)
                    self.send_header("Content-Type", ctype)
                    if use_gzip:
                        self.send_header("Content-Encoding", "gzip")
                    self.send_header("Content-Length", str(len(payload)))
                    self.end_headers()
                    self.wfile.write(payload)
            return StaticHandler

        o_srv, o_thr, o_url = _start_server(make_handler(origin_routes))
        e_srv, e_thr, e_url = _start_server(make_handler(external_routes))
        self.addCleanup(_stop_server, o_srv, o_thr)
        self.addCleanup(_stop_server, e_srv, e_thr)

        # 1. Exact match across origin (identity) & external (gzip decoded)
        res_ok = ar.probe_static_assets(o_url, e_url, manifest)
        self.assertTrue(res_ok["ok"], res_ok)
        self.assertFalse(res_ok["executed_js"])

        # 2. Stale external cache for JS
        external_routes[js_path] = (200, "application/javascript", b"console.log('stale old bundle');", False)
        res_stale = ar.probe_static_assets(o_url, e_url, manifest)
        self.assertFalse(res_stale["ok"])
        self.assertTrue(any(f["reason"] == "stale_external_cache_or_proxy_mismatch" for f in res_stale["failures"]))

        # 3. Missing JS (404)
        external_routes[js_path] = (404, "text/plain", b"Not Found", False)
        res_missing = ar.probe_static_assets(o_url, e_url, manifest)
        self.assertFalse(res_missing["ok"])
        self.assertTrue(any(f["reason"] == "asset_http_error" and f["path"] == js_path for f in res_missing["failures"]))

        # 4. SPA 200 HTML fallback returned for missing JS!
        external_routes[js_path] = (200, "text/html; charset=utf-8", html_bytes, False)
        res_spa = ar.probe_static_assets(o_url, e_url, manifest)
        self.assertFalse(res_spa["ok"])
        self.assertTrue(any(f["reason"] == "spa_html_fallback_for_asset" and f["path"] == js_path for f in res_spa["failures"]))

        # 5. Wrong CSS content and wrong MIME type
        external_routes[js_path] = (200, "application/javascript", js_bytes, False)
        external_routes[css_path] = (200, "text/plain", b"corrupted css", False)
        res_css = ar.probe_static_assets(o_url, e_url, manifest)
        self.assertFalse(res_css["ok"])
        reasons = {f["reason"] for f in res_css["failures"]}
        self.assertIn("wrong_content_type", reasons)
        self.assertIn("stale_external_cache_or_proxy_mismatch", reasons)

    def test_v10e_and_v10h_real_localhost_token_mode_and_browser_degradation(self):
        secret_token = "adm-secret-token-v10e-never-log"
        hits = {"total": 0, "writes": 0}

        class TokenApiHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def do_GET(self):
                hits["total"] += 1
                if self.path != ar.OVERVIEW_PATH:
                    self.send_response(404)
                    self.end_headers()
                    return
                if self.headers.get("X-Admin-Token") != secret_token:
                    body = json.dumps({"code": "UNAUTHORIZED", "message": "missing or invalid X-Admin-Token"}).encode()
                    self.send_response(401)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(body)
                    return
                body = json.dumps({**BASELINE_COUNTS, "serverVersion": EXPECTED_VERSION}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                hits["writes"] += 1
                self.send_response(500)
                self.end_headers()

        srv, thr, api_url = _start_server(TokenApiHandler)
        self.addCleanup(_stop_server, srv, thr)

        # V-10.e & V-10.h (originally restricted-only -> reports browser restricted, no fabricated login)
        res = ar.probe_admin_overview(
            api_url,
            "token",
            EXPECTED_VERSION,
            BASELINE_COUNTS,
            admin_token=secret_token,
            allowed_api_origin=api_url,
            previous_browser_readable=False,
        )
        self.assertTrue(res["ok"], res)
        self.assertEqual(res["checks"]["unauthenticated"]["status"], 401)
        self.assertEqual(res["checks"]["unauthenticated"]["error_code"], "UNAUTHORIZED")
        self.assertEqual(res["checks"]["wrong_token"]["status"], 401)
        self.assertEqual(res["checks"]["wrong_token"]["error_code"], "UNAUTHORIZED")
        self.assertEqual(res["checks"]["authorized_restricted"]["status"], 200)
        self.assertTrue(res["restricted_client_readable"])
        self.assertFalse(res["browser_readable"])
        self.assertEqual(res["browser_status"], "restricted_by_policy")
        self.assertFalse(res["browser_token_injected"])
        self.assertFalse(res["browser_login_claimed"])
        self.assertEqual(hits["writes"], 0)
        clean, leaked = ar.assert_no_secrets_leaked(res, [secret_token])
        self.assertTrue(clean, leaked)

        # V-10.h: previously browser-readable, after switch only restricted client reads -> MUST fail!
        degraded = ar.probe_admin_overview(
            api_url,
            "token",
            EXPECTED_VERSION,
            BASELINE_COUNTS,
            admin_token=secret_token,
            allowed_api_origin=api_url,
            previous_browser_readable=True,
            browser_capability={"readable": False},
        )
        self.assertFalse(degraded["ok"])
        self.assertTrue(degraded["restricted_client_readable"])
        self.assertFalse(degraded["browser_readable"])
        self.assertTrue(degraded["browser_degraded"])
        self.assertIn("browser_readability_degraded", degraded["failure_reasons"])
        clean2, leaked2 = ar.assert_no_secrets_leaked(degraded, [secret_token])
        self.assertTrue(clean2, leaked2)

    def test_v10f_real_localhost_tokenless_and_login_layer_modes(self):
        state = {"writes": 0, "data": dict(BASELINE_COUNTS)}
        valid_cookie = "ks_admin_session=isolated-sess-secret-999"

        class TokenlessHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def do_GET(self):
                body = json.dumps({**state["data"], "serverVersion": EXPECTED_VERSION}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                state["writes"] += 1
                self.send_response(200)
                self.end_headers()

        class LoginLayerHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def do_GET(self):
                if self.headers.get("Cookie") != valid_cookie:
                    self.send_response(401)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(b'{"code":"UNAUTHORIZED"}')
                    return
                body = json.dumps({**state["data"], "serverVersion": EXPECTED_VERSION}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

        t_srv, t_thr, t_url = _start_server(TokenlessHandler)
        l_srv, l_thr, l_url = _start_server(LoginLayerHandler)
        self.addCleanup(_stop_server, t_srv, t_thr)
        self.addCleanup(_stop_server, l_srv, l_thr)

        res_tl = ar.probe_admin_overview(
            t_url,
            "tokenless",
            EXPECTED_VERSION,
            BASELINE_COUNTS,
            allowed_api_origin=t_url,
        )
        self.assertTrue(res_tl["ok"], res_tl)
        self.assertFalse(res_tl["browser_login_claimed"])
        self.assertEqual(state["writes"], 0)
        self.assertEqual(state["data"], BASELINE_COUNTS)

        res_ll = ar.probe_admin_overview(
            l_url,
            "login_layer",
            EXPECTED_VERSION,
            BASELINE_COUNTS,
            login_session_cookie=valid_cookie,
            allowed_api_origin=l_url,
        )
        self.assertTrue(res_ll["ok"], res_ll)
        self.assertEqual(res_ll["checks"]["unauthenticated"]["status"], 401)
        self.assertEqual(res_ll["checks"]["valid_session"]["status"], 200)
        self.assertFalse(res_ll["browser_login_claimed"])
        self.assertIsNone(res_ll["browser_readable"])
        self.assertIsNone(res_tl["browser_readable"])
        clean, leaked = ar.assert_no_secrets_leaked(res_ll, [valid_cookie, "isolated-sess-secret-999"])
        self.assertTrue(clean, leaked)

    def test_v10g_conditional_single_service_rollback_matrix(self):
        permit = _sample_permit()
        lock = _sample_lock(permit)
        op_state = {
            "operation_id": permit["operation_id"],
            "replaced_container_id": "cid-admin-new-002",
            "applied_config_fingerprint": CFG_TARGET_FP,
            "failure_confirmed": True,
            "outcome": "failed",
            "rollback_attempts": 0,
            "original_artifacts_available": True,
        }
        live_after_switch = {
            "running": True,
            "container_id": "cid-admin-new-002",
            "image_id": IMG_TARGET_LOCAL_ID,
            "config_fingerprint": CFG_TARGET_FP,
            "external_takeover": False,
        }
        compat_ok = {"ok": True}

        # 1. Safe branch -> rollback_once
        dec = ar.evaluate_admin_rollback(op_state, live_after_switch, permit, compat_ok, lock)
        self.assertEqual(dec["action"], "rollback_once")
        self.assertTrue(dec["rollback"])
        self.assertTrue(dec["post_rollback_reverify_required"])
        self.assertFalse(dec["touch_other_services"])
        self.assertEqual(dec["restore_image_ref"], IMG_CURRENT_REF)

        # 2. Third-party takeover -> freeze
        takeover_live = copy.deepcopy(live_after_switch)
        takeover_live["external_takeover"] = True
        dec_tk = ar.evaluate_admin_rollback(op_state, takeover_live, permit, compat_ok, lock)
        self.assertFalse(dec_tk["rollback"])
        self.assertEqual(dec_tk["action"], "freeze_forward_fix")

        # 3. Container swapped by external actor -> freeze
        swapped = copy.deepcopy(live_after_switch)
        swapped["container_id"] = "cid-external-999"
        dec_sw = ar.evaluate_admin_rollback(op_state, swapped, permit, compat_ok, lock)
        self.assertFalse(dec_sw["rollback"])
        self.assertEqual(dec_sw["reason"], "container_ownership_lost")

        # 4. Original image no longer compatible with current API -> freeze
        dec_inc = ar.evaluate_admin_rollback(op_state, live_after_switch, permit, {"ok": False}, lock)
        self.assertFalse(dec_inc["rollback"])
        self.assertEqual(dec_inc["reason"], "original_image_incompatible")

        # 5. Rollback already attempted/failed -> freeze
        failed_rb = copy.deepcopy(op_state)
        failed_rb["rollback_attempts"] = 1
        dec_dup = ar.evaluate_admin_rollback(failed_rb, live_after_switch, permit, compat_ok, lock)
        self.assertFalse(dec_dup["rollback"])
        self.assertEqual(dec_dup["reason"], "rollback_already_attempted")

        # 6. Outcome unknown -> readback first, never blind rollback
        unk = copy.deepcopy(op_state)
        unk["failure_confirmed"] = False
        unk["outcome"] = "unknown"
        dec_unk = ar.evaluate_admin_rollback(unk, live_after_switch, permit, compat_ok, lock)
        self.assertFalse(dec_unk["rollback"])
        self.assertEqual(dec_unk["action"], "freeze_readback_first")

        # 7. Controlled single-service rollback execution via docker_rollback_admin (simulated runner)
        with tempfile.TemporaryDirectory(prefix="ks_admin_v10g_") as tmp:
            base_yml = Path(tmp) / "base.yml"
            base_yml.write_text(f"name: {permit['compose_project']}\nservices:\n  admin:\n    build: .\n", encoding="utf-8")
            lock_file = Path(tmp) / "rb.lock"
            rendered_base = {
                "name": permit["compose_project"],
                "services": {
                    "caddy": {"image": "caddy:2-alpine"},
                    "api": {"image": "alpine:3.20"},
                    "admin": {"build": {"context": "."}, "container_name": "kirastream-admin"},
                },
            }
            rendered_over = {
                "name": permit["compose_project"],
                "services": {
                    "caddy": {"image": "caddy:2-alpine"},
                    "api": {"image": "alpine:3.20"},
                    "admin": {"image": IMG_CURRENT_REF, "container_name": "kirastream-admin"},
                },
            }
            rb_state = {"restored": False}

            def rb_runner(argv, text=True, capture_output=True):
                if "info" in argv:
                    return subprocess.CompletedProcess(argv, 0, "isolated-host-01", "")
                if "--hash" in argv:
                    return subprocess.CompletedProcess(argv, 0, "admin " + "e" * 64, "")
                if "config" in argv:
                    is_override = sum(1 for a in argv if a == "-f") >= 2
                    return subprocess.CompletedProcess(argv, 0, json.dumps(rendered_over if is_override else rendered_base), "")
                if "up" in argv:
                    self.assertIn("--no-build", argv)
                    self.assertIn("--no-deps", argv)
                    self.assertEqual(argv[-1], "admin")
                    rb_state["restored"] = True
                    return subprocess.CompletedProcess(argv, 0, "Container kirastream-admin Recreated\n", "")
                if "ps" in argv:
                    cid = "cid-admin-restored-003" if rb_state["restored"] else "cid-admin-new-002"
                    return subprocess.CompletedProcess(argv, 0, f"{cid}\tadmin\trunning\ncid-api-001\tapi\trunning\ncid-caddy-001\tcaddy\trunning\n", "")
                if "inspect" in argv and "image" not in argv:
                    img = IMG_CURRENT_LOCAL_ID if rb_state["restored"] else IMG_TARGET_LOCAL_ID
                    cid = "cid-admin-restored-003" if rb_state["restored"] else "cid-admin-new-002"
                    return subprocess.CompletedProcess(argv, 0, json.dumps([{"Id": cid, "Image": img, "State": {"Running": True}, "Config": {"Labels": {"com.docker.compose.config-hash": "e" * 64}}}]), "")
                if "image" in argv and "inspect" in argv:
                    if "--format" in argv:
                        return subprocess.CompletedProcess(argv, 0, "linux/amd64\n", "")
                    image = _sample_prepulled()[argv[-1]]
                    return subprocess.CompletedProcess(argv, 0, json.dumps([{
                        "Id": image["local_image_id"], "RepoDigests": image["repo_digests"],
                        "Os": "linux", "Architecture": "amd64",
                    }]), "")
                return subprocess.CompletedProcess(argv, 1, "", f"unexpected: {argv}")

            _bind_config(permit, rendered_base)
            op_state["applied_service_hash"] = "e" * 64
            op_state["applied_config_fingerprint"] = permit["config_fingerprints"]["target"]
            for bad in (dict(op_state, operation_id="other"), dict(op_state, applied_config_fingerprint=CFG_CURRENT_FP)):
                refused = ar.docker_rollback_admin(permit, bad, compat_ok, [base_yml], lock_file,
                                                    execute=True, observations=_observations(permit), runner=rb_runner)
                self.assertFalse(refused["executed"])
                self.assertFalse(rb_state["restored"])
            _check_write_guards(self, permit, base_yml, lock_file, rb_runner, rb_state, "restored", (op_state, compat_ok))
            rb_res = ar.docker_rollback_admin(
                permit,
                op_state,
                compat_ok,
                [base_yml],
                lock_file,
                execute=True,
                observations=_observations(permit), runner=rb_runner,
            )
            self.assertTrue(rb_res["ok"], rb_res)
            self.assertTrue(rb_res["executed"])
            self.assertEqual(rb_res["verified_image_id"], IMG_CURRENT_LOCAL_ID)
            self.assertTrue(rb_res["other_services_unchanged"])
            self.assertTrue(rb_res["post_rollback_reverify_required"])
            self.assertFalse(lock_file.exists())

    def test_v10i_real_localhost_302_and_307_redirect_zero_spy_hits(self):
        secret_token = "super-secret-v10i-token-must-never-reach-spy"
        spy_user_secret = "sensitive-user-record-do-not-log"
        spy_stats = {"requests": 0, "token_requests": 0}

        class SpyTargetHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def do_GET(self):
                spy_stats["requests"] += 1
                if self.headers.get("X-Admin-Token"):
                    spy_stats["token_requests"] += 1
                body = json.dumps({**BASELINE_COUNTS, "serverVersion": EXPECTED_VERSION, "secret": spy_user_secret}).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.end_headers()
                self.wfile.write(body)

        spy_srv, spy_thr, spy_url = _start_server(SpyTargetHandler)
        self.addCleanup(_stop_server, spy_srv, spy_thr)

        for redirect_code in (302, 307):
            for redirect_stage in ("first_hop", "authorized_hop"):
                class RedirectEntryHandler(http.server.BaseHTTPRequestHandler):
                    def log_message(self, format, *args):
                        return

                    def do_GET(self):
                        if redirect_stage == "authorized_hop" and self.headers.get("X-Admin-Token") != secret_token:
                            self.send_response(401)
                            self.send_header("Content-Type", "application/json")
                            self.end_headers()
                            self.wfile.write(b'{"code":"UNAUTHORIZED"}')
                            return
                        self.send_response(redirect_code)
                        self.send_header("Location", f"{spy_url}{ar.OVERVIEW_PATH}?leak={spy_user_secret}")
                        self.end_headers()

                ent_srv, ent_thr, ent_url = _start_server(RedirectEntryHandler)
                try:
                    res = ar.probe_admin_overview(
                        ent_url,
                        "token",
                        EXPECTED_VERSION,
                        BASELINE_COUNTS,
                        admin_token=secret_token,
                        allowed_api_origin=ent_url,
                    )
                    self.assertFalse(res["ok"], f"code={redirect_code} stage={redirect_stage}")
                    self.assertTrue(res["redirect_blocked"])
                    self.assertIn("redirect_rejected", res["failure_reasons"])
                    self.assertEqual(spy_stats["requests"], 0, "Redirect target must receive ZERO requests")
                    self.assertEqual(spy_stats["token_requests"], 0, "Redirect target must receive ZERO token requests")
                    clean, leaked = ar.assert_no_secrets_leaked(res, [secret_token, spy_user_secret])
                    self.assertTrue(clean, leaked)
                finally:
                    _stop_server(ent_srv, ent_thr)

    def test_v10j_browser_network_allowlist_and_zero_secret_redaction(self):
        dist_dir = _ensure_admin_dist(self)
        manifest = ar.build_static_manifest_from_dir(dist_dir, source="trusted_history")
        js_path = next(p for p in manifest["assets"] if p.endswith(".js"))
        css_path = next(p for p in manifest["assets"] if p.endswith(".css"))
        observed = []

        class IsolatedAppAndApiHandler(http.server.BaseHTTPRequestHandler):
            def log_message(self, format, *args):
                return

            def _record(self, method):
                observed.append({"method": method, "url": f"{srv_url}{self.path}", "headers": dict(self.headers.items())})

            def do_OPTIONS(self):
                self._record("OPTIONS")
                self.send_response(204)
                self.send_header("Access-Control-Allow-Origin", srv_url)
                self.send_header("Access-Control-Allow-Methods", "GET, OPTIONS")
                self.end_headers()

            def do_GET(self):
                self._record("GET")
                if self.path == "/":
                    data = (dist_dir / "index.html").read_bytes()
                    ctype = "text/html"
                elif self.path == js_path:
                    data = (dist_dir / js_path.lstrip("/")).read_bytes()
                    ctype = "application/javascript"
                elif self.path == css_path:
                    data = (dist_dir / css_path.lstrip("/")).read_bytes()
                    ctype = "text/css"
                elif self.path == ar.OVERVIEW_PATH:
                    data = json.dumps({**BASELINE_COUNTS, "serverVersion": EXPECTED_VERSION}).encode()
                    ctype = "application/json"
                else:
                    data = b'{"profileId":"real-user-123"}'
                    ctype = "application/json"
                self.send_response(200)
                self.send_header("Content-Type", ctype)
                self.end_headers()
                self.wfile.write(data)

            def do_POST(self):
                self._record("POST")
                self.send_response(200)
                self.end_headers()

        srv, thr, srv_url = _start_server(IsolatedAppAndApiHandler)
        self.addCleanup(_stop_server, srv, thr)

        # 1. Non-executing static probe never triggers history/filter/index/write endpoints
        static_res = ar.probe_static_assets(srv_url, srv_url, manifest)
        self.assertTrue(static_res["ok"])
        observed.clear()

        # 2. Browser network-layer allowlist blocks App.tsx auto-fetches, polls, retries, and admin writes
        policy = ar.BrowserNetworkPolicy(
            admin_origin=srv_url,
            expected_api_origin=srv_url,
            approved_static_paths=set(manifest["assets"].keys()),
            allow_overview=True,
            network_restriction_available=True,
            target_has_real_user_data=False,
        )
        # Simulated browser traffic: initial load + App.tsx 4 queries + polling cycle + retries + admin writes
        attempted_browser_calls = [
            ("GET", f"{srv_url}/"),
            ("GET", f"{srv_url}{js_path}"),
            ("GET", f"{srv_url}{css_path}"),
            ("OPTIONS", f"{srv_url}{ar.OVERVIEW_PATH}"),
            ("GET", f"{srv_url}{ar.OVERVIEW_PATH}"),
            ("GET", f"{srv_url}/api/v1/admin/filter/words"),
            ("GET", f"{srv_url}/api/v1/sync/history?profileId=*&limit=20"),
            ("GET", f"{srv_url}/api/v1/admin/ai/index-status"),
            # Second poll + retry
            ("GET", f"{srv_url}{ar.OVERVIEW_PATH}"),
            ("GET", f"{srv_url}/api/v1/sync/history?profileId=*&limit=20"),
            ("GET", f"{srv_url}/api/v1/admin/ai/index-status"),
            # Forbidden admin writes
            ("POST", f"{srv_url}/api/v1/admin/filter/words"),
            ("DELETE", f"{srv_url}/api/v1/admin/filter/words?word=test"),
            ("POST", f"{srv_url}/api/v1/catalog/sync"),
            ("POST", f"{srv_url}/api/v1/admin/ai/reindex"),
        ]
        intercepted = []
        for method, url in attempted_browser_calls:
            dec = policy.evaluate_request(method, url)
            intercepted.append({"action": dec["action"], "reason": dec["reason"], "mocked_200": False})
            if dec["action"] == "allow":
                req = urllib.request.Request(url, method=method)
                with urllib.request.urlopen(req, timeout=5) as resp:
                    resp.read()

        audit = ar.audit_browser_requests(policy, observed, intercepted_requests=intercepted, mock_responses_used=False)
        self.assertTrue(audit["ok"], audit)
        self.assertEqual(audit["counts"]["static_hits"], 3)
        self.assertEqual(audit["counts"]["preflight_hits"], 1)
        self.assertEqual(audit["counts"]["overview_hits"], 2)
        self.assertEqual(audit["counts"]["history_hits"], 0)
        self.assertEqual(audit["counts"]["filter_words_hits"], 0)
        self.assertEqual(audit["counts"]["ai_index_hits"], 0)
        self.assertEqual(audit["counts"]["write_hits"], 0)
        self.assertEqual(audit["counts"]["disallowed_server_hits"], 0)
        self.assertGreaterEqual(audit["counts"]["blocked_by_browser"], 9)

        # 3. Mocking 200 for blocked endpoints is forbidden
        bad_mock = ar.audit_browser_requests(policy, observed, mock_responses_used=True)
        self.assertFalse(bad_mock["ok"])
        self.assertIn("mock_200_responses_forbidden", bad_mock["violations"])

        # 4. If network restriction unavailable, refuse to open page and record explicit gap
        unrestricted_policy = ar.BrowserNetworkPolicy(
            admin_origin=srv_url,
            expected_api_origin=srv_url,
            approved_static_paths=set(manifest["assets"].keys()),
            network_restriction_available=False,
        )
        gap = ar.audit_browser_requests(unrestricted_policy, [])
        self.assertFalse(gap["ok"])
        self.assertFalse(gap["page_opened"])
        self.assertEqual(gap["browser_verification_gap"], "browser_network_restriction_unavailable")

        # 5. Sanitizer strips secrets, headers, query strings, raw bodies, and user data
        raw_dirty = {
            "target_alias": "admin_api",
            "X-Admin-Token": "tok-secret-123",
            "response_body": "raw user payload",
            "user_data": {"profileId": "u-999"},
            "url": "https://api.isolated.example/api/v1/sync/history?profileId=u-999&token=tok-secret-123",
            "note": "checked tok-secret-123",
        }
        sanitized = ar.sanitize_probe_report(raw_dirty, secret_values=["tok-secret-123", "u-999"])
        clean, leaked = ar.assert_no_secrets_leaked(sanitized, ["tok-secret-123", "u-999", "raw user payload"])
        self.assertTrue(clean, leaked)
        self.assertNotIn("X-Admin-Token", sanitized)
        self.assertNotIn("response_body", sanitized)
        self.assertNotIn("user_data", sanitized)
        self.assertNotIn("?", sanitized["url"])

    def test_v11a_disconnect_lost_receipt_duplicates_and_successor_protection(self):
        permit = _sample_permit()
        op_state = {
            "operation_id": permit["operation_id"],
            "origin_attempt": permit["origin_attempt"],
            "host_id": permit["host_id"],
            "compose_project": permit["compose_project"],
            "current_local_image_id": IMG_CURRENT_LOCAL_ID,
            "target_local_image_id": IMG_TARGET_LOCAL_ID,
            "seen_notification_ids": ["notif-1"],
        }

        # Disconnect when live state unreachable -> freeze, zero replay
        r_unk = ar.resolve_admin_interruption("disconnect", op_state, live_state={"reachable": False}, permit=permit)
        self.assertEqual(r_unk["action"], "freeze_readback_required")
        self.assertFalse(r_unk["replay_allowed"])

        # Lost receipt when target ALREADY switched -> verify only, no replay
        r_done = ar.resolve_admin_interruption(
            "lost_receipt",
            op_state,
            live_state={"reachable": True, "image_id": IMG_TARGET_LOCAL_ID, "operation_id": permit["operation_id"]},
            permit=permit,
        )
        self.assertEqual(r_done["action"], "verify_only_no_replay")
        self.assertFalse(r_done["replay_allowed"])

        # Duplicate notification -> ignored
        r_dup = ar.resolve_admin_interruption(
            "notification",
            op_state,
            incoming_event={
                "host_id": permit["host_id"],
                "compose_project": permit["compose_project"],
                "service": "admin",
                "operation_id": permit["operation_id"],
                "notification_id": "notif-1",
            },
        )
        self.assertEqual(r_dup["action"], "ignore_duplicate")

        # Wrong target notification -> ignored
        r_wrong = ar.resolve_admin_interruption(
            "wrong_target_notification",
            op_state,
            incoming_event={
                "host_id": "other-host",
                "compose_project": permit["compose_project"],
                "service": "admin",
                "operation_id": permit["operation_id"],
            },
        )
        self.assertEqual(r_wrong["action"], "ignore_wrong_target")

        # Late operation after successor image already completed -> abort, never overwrite
        r_succ = ar.resolve_admin_interruption(
            "late_operation",
            op_state,
            live_state={"reachable": True, "image_id": "sha256:" + "f" * 64, "operation_id": "op-successor-2"},
            permit=permit,
        )
        self.assertEqual(r_succ["action"], "abort_no_overwrite")
        self.assertFalse(r_succ["overwrite_live"])

    def test_v11b_revocation_cancellation_and_full_resource_cleanup(self):
        op_state = {"operation_id": "op-admin-recovery-001", "origin_attempt": "attempt-1", "in_flight": True}
        rev = ar.resolve_admin_interruption("permit_revoked", op_state)
        self.assertEqual(rev["action"], "block_new_actions_and_cleanup")
        self.assertTrue(rev["admin_new_actions_blocked"])
        self.assertTrue(rev["original_operation_traceable"])
        self.assertFalse(rev["other_platforms_affected"])
        self.assertFalse(rev["independent_tasks_affected"])

        with tempfile.TemporaryDirectory(prefix="ks_admin_v11b_") as tmp:
            override_file = Path(tmp) / "temp-override.yml"
            auth_file = Path(tmp) / "temp-auth.env"
            lock_file = Path(tmp) / "admin.lock"
            override_file.write_text("services:\n  admin:\n    image: x\n", encoding="utf-8")
            auth_file.write_text("TEMP_SECRET=cleanup-secret-val\n", encoding="utf-8")

            lock = ar.RecoveryMutexLock(lock_file, "op-admin-recovery-001")
            lock.acquire()
            # Another owner cannot steal/release lock
            self.assertFalse(ar.RecoveryMutexLock(lock_file, "op-other").release())
            self.assertTrue(lock_file.exists())

            closed_log = []

            class DummyHandle:
                def __init__(self, name):
                    self.name = name

                def close(self):
                    closed_log.append(self.name)

            cleaned = ar.cleanup_recovery_resources(
                temp_files=[override_file, auth_file],
                lock=lock,
                active_handles=[DummyHandle("browser_poller"), DummyHandle("http_conn")],
            )
            self.assertTrue(cleaned["all_cleaned"], cleaned)
            self.assertFalse(override_file.exists())
            self.assertFalse(auth_file.exists())
            self.assertFalse(lock_file.exists())
            self.assertEqual(closed_log, ["browser_poller", "http_conn"])
            clean, leaked = ar.assert_no_secrets_leaked(cleaned, ["cleanup-secret-val"])
            self.assertTrue(clean, leaked)

    def test_untrusted_entry_cannot_expand_static_scope(self):
        script = "/assets/app.js"
        html = b'<script src="/assets/app.js"></script>'
        manifest = _make_manifest(html, script, b"", "/assets/app.css", b"")
        hits = []

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                hits.append(self.path)
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b'<script src="/api/v1/sync/history?profileId=private"></script>')

        srv, thread, url = _start_server(Handler)
        self.addCleanup(_stop_server, srv, thread)
        result = ar.probe_static_assets(url, url, manifest)
        self.assertFalse(result["ok"])
        self.assertTrue(set(hits) <= set(manifest["assets"]))
        self.assertNotIn("private", json.dumps(result))
        policy = ar.BrowserNetworkPolicy(url, url, manifest["assets"])
        for method, path, headers in (
            ("OPTIONS", ar.OVERVIEW_PATH + "?q=1", {}),
            ("GET", ar.OVERVIEW_PATH, {"Cookie": "forbidden"}),
        ):
            self.assertEqual(policy.evaluate_request(method, url + path, headers)["action"], "block")

    def test_require_explicit_authorization_and_baseline_before_probe(self):
        with patch.object(ar, "_http_get_no_redirect") as get:
            url = "http://127.0.0.1:1"
            for origin, counts in ((None, BASELINE_COUNTS), (url, {}), (url, dict(BASELINE_COUNTS, activeRooms=True))):
                with self.assertRaises(ar.AdminRecoveryError):
                    ar.probe_admin_overview(url, "token", EXPECTED_VERSION, counts,
                                            admin_token="unused", allowed_api_origin=origin)
            get.assert_not_called()

    def test_duplicate_attempt_cannot_release_another_writers_lock(self):
        permit = _sample_permit()
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "held"
            lock = ar.RecoveryMutexLock(path, permit["operation_id"])
            lock.acquire()
            with self.assertRaises(ar.LockError):
                ar.docker_apply_admin_switch(permit, ["unused"], path)
            self.assertTrue(lock.inspect()["held"])
            self.assertTrue(lock.release())

    def test_multiple_admin_containers_are_ambiguous(self):
        def runner(argv, **kwargs):
            if "info" in argv:
                return subprocess.CompletedProcess(argv, 0, "drill", "")
            self.assertIn("ps", argv)
            return subprocess.CompletedProcess(argv, 0, "a\tadmin\trunning\nb\tadmin\trunning\n", "")

        with self.assertRaises(ar.IdentityError):
            ar.inspect_docker_admin_live_state("project", docker_context="default", runner=runner)

    def test_cli_entrypoints_smoke(self):
        with tempfile.TemporaryDirectory(prefix="ks_admin_cli_") as tmp:
            permit_path = Path(tmp) / "permit.json"
            override_path = Path(tmp) / "override.yml"
            permit_path.write_text(json.dumps(_sample_permit()), encoding="utf-8")

            buf = io.StringIO()
            with patch("sys.stdout", buf):
                rc1 = ar.main(["check-isolation", "--repo-root", str(REPO_ROOT)])
            self.assertEqual(rc1, 0, buf.getvalue())

            buf = io.StringIO()
            with patch("sys.stdout", buf):
                rc2 = ar.main(["validate-permit", "--permit", str(permit_path), "--expected-repo", "red060324/kirastream"])
            self.assertEqual(rc2, 0, buf.getvalue())

            buf = io.StringIO()
            with patch("sys.stdout", buf):
                rc3 = ar.main(["generate-override", "--target-image", IMG_TARGET_REF, "--output", str(override_path)])
            self.assertEqual(rc3, 0, buf.getvalue())
            self.assertTrue(override_path.is_file())

            # Exercise probe-overview CLI reading token strictly from env var
            cli_token = "cli-secret-env-token-987"
            baseline_path = Path(tmp) / "baseline.json"
            baseline_path.write_text(json.dumps(BASELINE_COUNTS), encoding="utf-8")

            class CliTokenHandler(http.server.BaseHTTPRequestHandler):
                def log_message(self, format, *args):
                    return

                def do_GET(self):
                    if self.headers.get("X-Admin-Token") != cli_token:
                        self.send_response(401)
                        self.send_header("Content-Type", "application/json")
                        self.end_headers()
                        self.wfile.write(b'{"code":"UNAUTHORIZED"}')
                        return
                    self.send_response(200)
                    self.send_header("Content-Type", "application/json")
                    self.end_headers()
                    self.wfile.write(json.dumps({**BASELINE_COUNTS, "serverVersion": EXPECTED_VERSION}).encode())

            srv, thr, url = _start_server(CliTokenHandler)
            self.addCleanup(_stop_server, srv, thr)
            buf = io.StringIO()
            with patch.dict(os.environ, {"TEST_ADMIN_PROBE_TOKEN": cli_token}), patch("sys.stdout", buf):
                rc4 = ar.main([
                    "probe-overview",
                    "--api-url", url,
                    "--auth-policy", "token",
                    "--expected-version", EXPECTED_VERSION,
                    "--baseline", str(baseline_path),
                    "--allowed-api-origin", url,
                    "--token-env", "TEST_ADMIN_PROBE_TOKEN",
                    "--previous-browser-readable", "false",
                ])
            self.assertEqual(rc4, 0, buf.getvalue())
            clean, leaked = ar.assert_no_secrets_leaked(buf.getvalue(), [cli_token])
            self.assertTrue(clean, leaked)


if __name__ == "__main__":
    unittest.main()
