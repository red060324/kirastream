"""Comprehensive offline unit and state-machine tests for API single-service recovery.

Covers every required test ID (V-1.a through V-11.b) in
the 20261228-api-service-recovery test plan.
"""
from __future__ import annotations

import copy
from datetime import datetime, timedelta, timezone
import io
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPTS_DIR = Path(__file__).resolve().parent
REPO_ROOT = SCRIPTS_DIR.parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import api_recovery as ar
import ci_changes
import ota_store
import release

DIGEST_OLD = "sha256:" + "1" * 64
DIGEST_NEW = "sha256:" + "2" * 64
LOCAL_ID_OLD = "sha256:" + "a" * 64
LOCAL_ID_NEW = "sha256:" + "b" * 64
CONTAINER_OLD = "c" * 64
CONTAINER_NEW = "d" * 64
CONFIG_FP = "sha256:" + "e" * 64
ORIGIN_SHA = "f" * 40
REPO_PREFIX = "crpi-80dvxw9gjxwditzc-vpc.cn-hangzhou.personal.cr.aliyuncs.com/red-1/kirastream-api"
IMAGE_OLD = f"{REPO_PREFIX}@{DIGEST_OLD}"
IMAGE_NEW = f"{REPO_PREFIX}@{DIGEST_NEW}"

NOW = datetime(2026, 12, 28, 12, 0, 0, tzinfo=timezone.utc)


def make_valid_permit(**overrides):
    permit = {
        "permit_type": ar.PERMIT_TYPE_API_RECOVERY,
        "secret_scope": "protected_recovery_env",
        "repository": "red060324/kirastream",
        "service": "api",
        "host_id": "ecs-hz-isolated-01:uuid-9876",
        "docker_context": "isolated-recovery-ctx",
        "compose_project": "kirastream-isolated",
        "operator_principal": "recovery-operator-1",
        "current_container_id": CONTAINER_OLD,
        "current_image_ref": IMAGE_OLD,
        "current_local_image_id": LOCAL_ID_OLD,
        "target_image_ref": IMAGE_NEW,
        "target_local_image_id": LOCAL_ID_NEW,
        "target_platform": "linux/amd64",
        "config_fingerprint": CONFIG_FP,
        "data_scope": {
            "allow_db_rollback": False,
            "allow_schema_migration": False,
            "allow_cache_flush": False,
            "preserve_volumes": True,
        },
        "valid_from": (NOW - timedelta(minutes=10)).isoformat(),
        "valid_until": (NOW + timedelta(minutes=30)).isoformat(),
        "allowed_rollback": True,
        "origin_task": "task-api-recovery-20261228",
        "origin_sha": ORIGIN_SHA,
        "origin_attempt": 1,
        "operation_id": "op-rec-001",
    }
    permit.update(overrides)
    return permit


def make_valid_host(**overrides):
    host = {
        "host_id": "ecs-hz-isolated-01:uuid-9876",
        "docker_context": "isolated-recovery-ctx",
        "compose_project": "kirastream-isolated",
        "operator_principal": "recovery-operator-1",
        "services": ["postgres", "redis", "api"],
        "api_containers": [
            {"container_id": CONTAINER_OLD, "image_id": LOCAL_ID_OLD}
        ],
        "other_containers": {
            "postgres": {"container_id": "1" * 64, "image_id": "sha256:" + "3" * 64},
            "redis": {"container_id": "2" * 64, "image_id": "sha256:" + "4" * 64},
        },
        "volumes": {
            "postgres": ["kirastream_pg_data"],
            "api": ["kirastream_api_data"],
        },
        "mounts": {
            "api": [{"Type": "volume", "Name": "kirastream_api_data", "Destination": "/data", "RW": True}]
        },
        "networks": {
            "postgres": ["kirastream_net"],
            "redis": ["kirastream_net"],
            "api": ["kirastream_net"],
        },
        "original_config_present": True,
        "config_fingerprint": CONFIG_FP,
        "prepulled_images": {
            IMAGE_OLD: {
                "present": True,
                "local_image_id": LOCAL_ID_OLD,
                "platform": "linux/amd64",
                "repo_digests": [IMAGE_OLD],
            },
            IMAGE_NEW: {
                "present": True,
                "local_image_id": LOCAL_ID_NEW,
                "platform": "linux/amd64",
                "repo_digests": [IMAGE_NEW],
            },
        },
    }
    host.update(overrides)
    return host


def make_rendered_compose(api_image=IMAGE_OLD):
    return {
        "name": "kirastream-isolated",
        "services": {
            "postgres": {
                "image": "pgvector/pgvector:pg17",
                "volumes": [{"type": "volume", "source": "kirastream_pg_data", "target": "/var/lib/postgresql/data"}],
            },
            "redis": {
                "image": "redis:7-alpine",
            },
            "api": {
                "image": api_image,
                "ports": [{"mode": "ingress", "target": 8080, "published": "8080", "protocol": "tcp"}],
                "environment": {
                    "KIRASTREAM_API_ADDR": ":8080",
                    "KIRASTREAM_DATA_DIR": "/data",
                },
                "volumes": [{"type": "volume", "source": "kirastream_api_data", "target": "/data"}],
            },
        },
        "volumes": {
            "kirastream_pg_data": {"name": "kirastream_pg_data"},
            "kirastream_api_data": {"name": "kirastream_api_data"},
        },
        "networks": {
            "kirastream_net": {"name": "kirastream_net", "driver": "bridge"},
        },
    }


def live_generation():
    return ota_store.snapshot(dict(version="1.5.12", tag="android-v1.5.12",
                                   sha=ORIGIN_SHA, text="Isolated rehearsal"), 4)


def make_valid_compat_audit(**overrides):
    audit = {
        "rehearsal": {
            "isolated_from_production": True,
            "target_run_passed": True,
            "original_after_target_passed": True,
            "original_can_read_current_data": True,
        },
        "schema": {
            "requires_migration": False,
            "irreversible_ddl_detected": False,
            "startup_sql": [
                "CREATE EXTENSION IF NOT EXISTS vector",
                "CREATE TABLE IF NOT EXISTS anime_embeddings (bgm_id BIGINT PRIMARY KEY)",
            ],
            "pgvector_extension_present": True,
            "pgvector_index_present": True,
            "vector_dimension_compatible": True,
            "seed_corpus_unapproved_change": False,
            "sync_corpus_unapproved_rewrite": False,
        },
        "fallback_snapshots": {
            "danmakus.json": {
                "exists": True,
                "baseline_sha256": "sha256:" + "5" * 64,
                "after_sha256": "sha256:" + "5" * 64,
                "rewrite_events": 0,
                "inode_changed": False,
                "unapproved_rewrite_detected": False,
            },
            "sync.json": {
                "exists": True,
                "baseline_sha256": "sha256:" + "6" * 64,
                "after_sha256": "sha256:" + "6" * 64,
                "rewrite_events": 0,
                "inode_changed": False,
                "unapproved_rewrite_detected": False,
            },
        },
        "ota": {
            "active_host_mode": "external_live_metadata",
            "inflight_ota_active": False,
            "legacy_client_parse_ok": True,
            "mount_present": True,
            "mount_read_only": True,
            "current_supports_external_metadata": True,
            "target_supports_external_metadata": True,
            "fell_back_to_legacy_env": False,
            "confirmed_ota": live_generation()[0],
            "confirmed_generation": 4,
            "candidate_generation": 4,
            "version_floor": "1.5.11",
            "candidate_latest_version": "1.5.12",
        },
        "queue": {
            "enabled": True,
            "authorized_by_unrelated_merge": False,
            "pending_related_tasks": [],
            "realtime_authorization_valid": True,
        },
    }
    audit.update(overrides)
    return audit


def make_valid_mutex_state(**overrides):
    state = {
        "lock_scope": "shared_all_writers",
        "legacy_ota_lock_only": False,
        "lock_held_by": "op-rec-001",
        "legacy_bypass_possible": False,
        "deploy_workflow_active": False,
        "deploy_syncing_compose": False,
        "ota_writer_active": False,
        "manual_writer_active": False,
        "inflight_remote_commands": 0,
        "disconnected_remote_commands": 0,
        "entrypoint_mode": "trusted_host_entrypoint",
        "entrypoint_kind": "single_service_recovery",
        "entrypoint_capabilities": {
            "supports_single_service_recovery": True,
            "requires_local_image_proof": True,
            "compose_unchanged_enforced": True,
            "env_only_image_var_mutable": True,
            "no_pull_or_build": True,
            "preserves_freeze_and_no_implicit_unfreeze": True,
            "preserves_conditional_compensation": True,
            "preserves_finish_identity_check": True,
        },
        "freeze_active": True,
        "old_snapshot_mismatch": False,
        "compose_or_other_env_changed": False,
        "requires_pull": False,
        "instance_changed_before_finish": False,
    }
    state.update(overrides)
    return state


def make_valid_drain_state(**overrides):
    marker = "KS-DRILL-DM-20261228-001"
    state = {
        "inbound_writes_paused": True,
        "new_ws_connections_paused": True,
        "inflight_requests": 0,
        "active_ws_connections": 0,
        "danmaku_evidence_available": True,
        "danmaku_receipt_manifest_complete": True,
        "manual_replay_or_backfill_used": False,
        "received_danmakus": [
            {
                "receiver_snowflake_id": 1823456789012345,
                "content_marker": marker,
                "episode_id": 9901,
                "time_ms": 12345,
                "mode": 1,
                "color": "#FFFFFF",
                "sender_name": "drill_user",
                "is_spoiler": False,
                "content": f"isolated danmaku {marker}",
                "redis_visible": True,
                "archive_status": "archived",
            }
        ],
        "pg_danmaku_rows": [
            {
                "id": 42,
                "episode_id": 9901,
                "time_ms": 12345,
                "mode": 1,
                "color": "#FFFFFF",
                "sender_name": "drill_user",
                "is_spoiler": False,
                "content": f"isolated danmaku {marker}",
            }
        ],
        "watch_party_evidence_available": True,
        "observed_at": NOW.isoformat(),
        "switch_budget_sec": 30,
        "rollback_budget_sec": 30,
        "reconnect_budget_sec": 60,
        "watch_party_rooms": [
            {
                "room_code": "KIRA99",
                "active_connections": 0,
                "freeze_snapshot_persisted_in_redis": True,
                "expected_frozen_position_ms": 98765,
                "remaining_ttl_sec": 240,
                "ttl_extended_by_recovery": False,
                "manual_backfill": False,
                "redis_snapshot": {
                    "code": "KIRA99",
                    "positionMs": 98765,
                    "isPlaying": False,
                    "emptySince": "2026-12-28T11:59:00Z",
                },
            }
        ],
    }
    state.update(overrides)
    return state


def make_healthy_verify_pair():
    host = make_valid_host()
    expected = {
        "expected_local_image_id": LOCAL_ID_NEW,
        "previous_container_id": CONTAINER_OLD,
        "expect_container_changed": True,
        "expected_service_version": "1.5.11",
        "baseline_other_containers": host["other_containers"],
        "baseline_volumes": host["volumes"],
        "baseline_mounts": host["mounts"],
        "baseline_networks": host["networks"],
        "release_record": {
            "latestVersion": "1.5.12",
            "minSupportedVersion": "0.1.0",
            "downloadUrl": "https://github.com/red060324/kirastream/releases/download/android-v1.5.12/KiraStream-android-v1.5.12.apk",
            "changelog": "修复播放稳定性",
        },
        "sync_progress": {
            "profileId": "demo",
            "episodeId": 17,
            "positionMs": 42000,
            "version": 7,
        },
        "calendar_unique_marker": "ISOLATED-REDIS-CALENDAR-ENTRY-999",
        "require_admin_auth": True,
    }
    observed = {
        "api_container_id": CONTAINER_NEW,
        "api_image_id": LOCAL_ID_NEW,
        "persistent_render_matches": True,
        "other_containers": copy.deepcopy(host["other_containers"]),
        "volumes": copy.deepcopy(host["volumes"]),
        "mounts": copy.deepcopy(host["mounts"]),
        "networks": copy.deepcopy(host["networks"]),
        "logs_instance_id": CONTAINER_NEW,
        "startup_logs": (
            "[kirastream-api] PostgreSQL connected cleanly\n"
            "[kirastream-api] Redis connected cleanly\n"
            "[kirastream-api] Danmaku store active: Redis ZSET hot layer + async batch PostgreSQL archive\n"
            "[kirastream-api] Vector index ready (mode=local-hashed+pgvector model=local-hashed-256d count=24)\n"
            "[kirastream-api] v1.5.11 listening on :8080 (pg=true redis=true)\n"
        ),
        "vector_index_mode": "local-hashed+pgvector",
        "healthz": {"status": "ok", "service": "kirastream-api", "version": "1.5.11"},
        "app_version": copy.deepcopy(expected["release_record"]),
        "sync_progress": {
            "profileId": "demo",
            "episodeId": 17,
            "positionMs": 42000,
            "durationMs": 1440000,
            "deviceName": "isolated-client",
            "version": 7,
        },
        "calendar_probe": {
            "days": [{"weekday": 1, "items": [{"titleCn": "ISOLATED-REDIS-CALENDAR-ENTRY-999"}]}],
            "source": "bangumi",
            "cached": True,
            "redis_hit_verified_for_instance": True,
        },
        "admin_probe": {
            "status_code": 200,
            "unauth_status_code": 401,
            "serverVersion": "1.5.11",
            "trackedProgressCount": 1,
            "totalDanmakus": 1,
        },
        "external_probe": {"target_instance_id": CONTAINER_NEW, "ok": True},
        "snapshot_audit_clean": True,
    }
    return expected, observed


class TestApiServiceRecovery(unittest.TestCase):
    # ------------------------------------------------------------------
    # V-1.a: Existing workflow protection & Android release:skip isolation
    # ------------------------------------------------------------------
    def test_v1a_existing_workflow_boundaries_and_android_skip(self):
        res = ar.verify_existing_workflow_boundaries(REPO_ROOT)
        self.assertTrue(res["ok"])
        self.assertTrue(res["ecs_preflight_guarded"])
        self.assertTrue(res["ecs_environment_protected"])
        self.assertFalse(res["cross_platform_dispatch_added"])

        # API-only change does not trigger Android CI or Android release
        cls = ci_changes.classify(["services/api/cmd/server/main.go", ".agents/scripts/api_recovery.py"])
        self.assertFalse(cls["android"])
        self.assertEqual(cls["unknown_paths"], [])
        self.assertEqual(release.policy(["release:skip"]), "skip")

    # ------------------------------------------------------------------
    # V-2.a: Dependency isolation (missing optional client vs missing API)
    # ------------------------------------------------------------------
    def test_v2a_dependency_isolation(self):
        # Missing optional client environments MUST NOT block API recovery preflight
        ok_res = ar.check_dependency_isolation({
            "android_env_ready": False,
            "ios_env_ready": False,
            "macos_env_ready": False,
            "windows_env_ready": False,
            "web_env_ready": False,
            "api_host_ready": True,
            "api_service_ready": True,
        })
        self.assertTrue(ok_res["preflight_allowed"])
        self.assertEqual(ok_res["config_writes"], 0)
        self.assertEqual(ok_res["implicit_creates"], 0)

        # Missing API host or API service fails BEFORE config mutation and creates nothing
        for missing_key in ("api_host_ready", "api_service_ready"):
            cfg = {"api_host_ready": True, "api_service_ready": True, missing_key: False}
            with self.subTest(missing_key=missing_key):
                with self.assertRaises(ar.RecoveryError) as ctx:
                    ar.check_dependency_isolation(cfg)
                self.assertEqual(ctx.exception.category, ar.CATEGORY_MATERIAL)
                self.assertEqual(ctx.exception.details["config_writes"], 0)
                self.assertEqual(ctx.exception.details["implicit_creates"], 0)

    # ------------------------------------------------------------------
    # V-3.a: Material substitution & binding rejections
    # ------------------------------------------------------------------
    def test_v3a_material_and_identity_rejections(self):
        permit = make_valid_permit()
        valid = ar.validate_recovery_permit(permit, now=NOW, expected_repository="red060324/kirastream")
        self.assertTrue(valid["ok"])
        host_ok = ar.verify_target_host_and_instance(permit, make_valid_host())
        self.assertTrue(host_ok["ok"])

        # Floating tags & malformed digests rejected (never fall back to tag or build)
        for bad_ref in (
            f"{REPO_PREFIX}:latest",
            f"{REPO_PREFIX}:v1.5.11",
            f"{REPO_PREFIX}:latest@{DIGEST_NEW}",
            f"{REPO_PREFIX}@sha256:short",
            "kirastream-api",
        ):
            with self.subTest(bad_ref=bad_ref):
                with self.assertRaises(ar.RecoveryError) as ctx:
                    ar.validate_recovery_permit(make_valid_permit(target_image_ref=bad_ref), now=NOW)
                self.assertEqual(ctx.exception.category, ar.CATEGORY_MATERIAL)

        # Container name instead of hex ID & alias-only targeting rejected
        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(current_container_id="kirastream-api"), now=NOW)
        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(targeting_mode="host_alias"), now=NOW)
        with self.assertRaises(ar.RecoveryError):
            ar.verify_target_host_and_instance(permit, make_valid_host(targeting_mode="container_name"))

        # Wrong context, project, host_id, current container, platform, missing config, missing pre-pulled image
        mutations = [
            ("wrong_context", make_valid_host(docker_context="prod-ctx")),
            ("wrong_project", make_valid_host(compose_project="other-proj")),
            ("wrong_host", make_valid_host(host_id="other-host")),
            ("wrong_container", make_valid_host(api_containers=[{"container_id": "9" * 64, "image_id": LOCAL_ID_OLD}])),
            ("duplicate_api_instances", make_valid_host(api_containers=[
                {"container_id": CONTAINER_OLD, "image_id": LOCAL_ID_OLD},
                {"container_id": CONTAINER_NEW, "image_id": LOCAL_ID_OLD},
            ])),
            ("missing_original_config", make_valid_host(original_config_present=False)),
            ("drifted_config_fp", make_valid_host(config_fingerprint="sha256:" + "0" * 64)),
            ("missing_target_image", make_valid_host(prepulled_images={
                IMAGE_OLD: make_valid_host()["prepulled_images"][IMAGE_OLD],
                IMAGE_NEW: {"present": False},
            })),
            ("wrong_platform", make_valid_host(prepulled_images={
                IMAGE_OLD: make_valid_host()["prepulled_images"][IMAGE_OLD],
                IMAGE_NEW: {
                    "present": True,
                    "local_image_id": LOCAL_ID_NEW,
                    "platform": "linux/arm64",
                    "repo_digests": [IMAGE_NEW],
                },
            })),
            ("wrong_repo_digest", make_valid_host(prepulled_images={
                IMAGE_OLD: make_valid_host()["prepulled_images"][IMAGE_OLD],
                IMAGE_NEW: {
                    "present": True,
                    "local_image_id": LOCAL_ID_NEW,
                    "platform": "linux/amd64",
                    "repo_digests": [f"{REPO_PREFIX}@sha256:" + "9" * 64],
                },
            })),
        ]
        for label, bad_host in mutations:
            with self.subTest(label=label):
                with self.assertRaises(ar.RecoveryError):
                    ar.verify_target_host_and_instance(permit, bad_host)

    # ------------------------------------------------------------------
    # V-4.a: Independent authorization, mutex & trusted host entrypoint
    # ------------------------------------------------------------------
    def test_v4a_authorization_mutex_and_entrypoint(self):
        # Regular deploy permit, repo-only secret fallback, wrong repository, expired/revoked/stopped/replaced
        with self.assertRaises(ar.RecoveryError) as c1:
            ar.validate_recovery_permit(make_valid_permit(permit_type="deploy"), now=NOW)
        self.assertEqual(c1.exception.category, ar.CATEGORY_PERMISSION)

        with self.assertRaises(ar.RecoveryError) as c2:
            ar.validate_recovery_permit(make_valid_permit(secret_scope="repo"), now=NOW)
        self.assertEqual(c2.exception.category, ar.CATEGORY_PERMISSION)

        with self.assertRaises(ar.RecoveryError) as c3:
            ar.validate_recovery_permit(
                make_valid_permit(repository="attacker/kirastream"),
                now=NOW,
                expected_repository="red060324/kirastream",
            )
        self.assertEqual(c3.exception.category, ar.CATEGORY_PERMISSION)

        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(), now=NOW + timedelta(hours=2))
        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(), now=NOW, revoked_operation_ids={"op-rec-001"})
        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(), now=NOW, stopped_shas={ORIGIN_SHA})
        with self.assertRaises(ar.RecoveryError):
            ar.validate_recovery_permit(make_valid_permit(), now=NOW, replaced_shas={ORIGIN_SHA: "new-task"})

        # Valid shared mutex + trusted entrypoint passes
        self.assertTrue(ar.verify_shared_mutex_and_entrypoint(make_valid_mutex_state(), operation_id="op-rec-001")["ok"])

        # Reject legacy OTA lock only, concurrent writers, disconnected remote cmds, masquerading entrypoints, etc.
        bad_mutex_cases = [
            ("legacy_ota_lock_only", make_valid_mutex_state(legacy_ota_lock_only=True)),
            ("adhoc_unshared_lock", make_valid_mutex_state(lock_scope="local_adhoc")),
            ("lock_held_by_other", make_valid_mutex_state(lock_held_by="deploy-run-99")),
            ("deploy_syncing_compose", make_valid_mutex_state(deploy_syncing_compose=True)),
            ("ota_writer_active", make_valid_mutex_state(ota_writer_active=True)),
            ("manual_writer_active", make_valid_mutex_state(manual_writer_active=True)),
            ("inflight_remote_cmd", make_valid_mutex_state(inflight_remote_commands=1)),
            ("disconnected_remote_cmd", make_valid_mutex_state(disconnected_remote_commands=1)),
            ("legacy_bypass_open", make_valid_mutex_state(legacy_bypass_possible=True)),
            ("masquerade_regular_deploy", make_valid_mutex_state(entrypoint_kind="regular_deploy")),
            ("masquerade_old_snapshot", make_valid_mutex_state(entrypoint_kind="old_snapshot_rollback")),
            ("old_snapshot_mismatch", make_valid_mutex_state(old_snapshot_mismatch=True)),
            ("extra_config_mutation", make_valid_mutex_state(compose_or_other_env_changed=True)),
            ("requires_pull", make_valid_mutex_state(requires_pull=True)),
            ("freeze_missing", make_valid_mutex_state(freeze_active=False)),
            ("instance_changed_before_finish", make_valid_mutex_state(instance_changed_before_finish=True)),
        ]
        for label, st in bad_mutex_cases:
            with self.subTest(label=label):
                with self.assertRaises(ar.RecoveryError):
                    ar.verify_shared_mutex_and_entrypoint(st, operation_id="op-rec-001")

    # ------------------------------------------------------------------
    # V-10.a: Schema/pgvector/seed startup diff & reversibility
    # ------------------------------------------------------------------
    def test_v10a_isolated_startup_diff_and_reversibility(self):
        self.assertTrue(ar.audit_compatibility_and_snapshots(make_valid_compat_audit())["ok"])

        cases = [
            ("requires_migration", {"schema": {**make_valid_compat_audit()["schema"], "requires_migration": True}}),
            ("irreversible_ddl_flag", {"schema": {**make_valid_compat_audit()["schema"], "irreversible_ddl_detected": True}}),
            ("destructive_startup_sql", {"schema": {**make_valid_compat_audit()["schema"], "startup_sql": ["DROP TABLE danmakus"]}}),
            ("pgvector_ext_missing", {"schema": {**make_valid_compat_audit()["schema"], "pgvector_extension_present": False}}),
            ("pgvector_idx_missing", {"schema": {**make_valid_compat_audit()["schema"], "pgvector_index_present": False}}),
            ("seed_corpus_drift", {"schema": {**make_valid_compat_audit()["schema"], "seed_corpus_unapproved_change": True}}),
            ("original_cannot_read_after", {"rehearsal": {**make_valid_compat_audit()["rehearsal"], "original_can_read_current_data": False}}),
        ]
        for label, patch_data in cases:
            with self.subTest(label=label):
                with self.assertRaises(ar.RecoveryError):
                    ar.audit_compatibility_and_snapshots(make_valid_compat_audit(**patch_data))

    # ------------------------------------------------------------------
    # V-10.b: Legacy client & external OTA live-metadata compatibility
    # ------------------------------------------------------------------
    def test_live_state_requires_matching_read_only_pair_and_no_pending_update(self):
        from argparse import Namespace
        audit = make_valid_compat_audit()
        args = Namespace(docker_context="drill", evidence=({}, audit, {}))
        cfg = make_rendered_compose()
        cfg["networks"]["kirastream_net"]["internal"] = True
        cfg["services"]["api"]["environment"]["KIRASTREAM_OTA_MODE"] = "live"
        observed = make_valid_host()
        mounts = [{"Type": "bind", "Destination": "/run/kirastream-ota/" + name, "RW": False}
                  for name in ("state", "snapshots")]
        observed["mounts"]["api"] = mounts
        confirmed, raw = live_generation()
        state = dict(format=1, confirmed=confirmed, pending=None)

        def check(record=state, active=confirmed, allowed=confirmed, primary=raw, recovery=None):
            files = {"state/state.json": ota_store.encoded(record),
                     "snapshots/active.json": ota_store.encoded(active),
                     "snapshots/4.json": primary, "snapshots/4.recovery.json": recovery}

            def read(cmd, **kwargs):
                data = files[cmd[-1].removeprefix("/run/kirastream-ota/")]
                return subprocess.CompletedProcess(cmd, int(data is None), stdout=data or b"")

            with patch.object(ar.subprocess, "run", side_effect=read):
                ar._check_drill_target(args, dict(confirmed_ota=allowed), observed, cfg)

        check()
        check(primary=None, recovery=raw)
        audit["ota"]["confirmed_ota"] = dict(confirmed, sha="a" * 40)
        with self.assertRaises(ar.RecoveryError):
            check()
        audit["ota"]["confirmed_ota"] = confirmed
        check(primary=b"broken", recovery=raw)
        for label, kwargs in (
            ("pending", dict(record=dict(state, pending=confirmed))),
            ("format_bool", dict(record=dict(state, format=True))),
            ("format_missing", dict(record=dict(confirmed=confirmed, pending=None))),
            ("extra_state_key", dict(record=dict(state, other=1))),
            ("state_identity", dict(record=dict(state, confirmed=dict(confirmed, generation=4.0)))),
            ("active_identity", dict(active=dict(confirmed, generation=4.0))),
            ("permit_identity", dict(allowed=dict(confirmed, generation=4.0))),
            ("active_drift", dict(active=dict(confirmed, digest="2" * 64))),
            ("missing", dict(primary=None)),
            ("tampered", dict(primary=raw + b" ", recovery=b"broken")),
        ):
            with self.subTest(label=label), self.assertRaises(ar.RecoveryError):
                check(**kwargs)

        # A matching digest alone cannot authenticate invalid snapshot fields.
        for key, value in (("format", True), ("sha", "a" * 40), ("tag", "v1.5.12"),
                           ("generation", 5), ("latestVersion", "1.5.13"), ("downloadUrl", "")):
            body = ota_store.encoded(dict(json.loads(raw), **{key: value}))
            forged = dict(confirmed, digest=ota_store.digest(body))
            audit["ota"]["confirmed_ota"] = forged
            with self.subTest(key=key), self.assertRaises(ar.RecoveryError):
                check(dict(state, confirmed=forged), forged, forged, body)
        audit["ota"]["confirmed_ota"] = confirmed
        mounts[0]["RW"] = True
        with self.assertRaises(ar.RecoveryError):
            check()

    def test_external_audit_requires_intact_confirmed_identity(self):
        audit = make_valid_compat_audit()
        ota = audit["ota"]
        key = ota["confirmed_ota"]
        state = dict(format=1, pending=None, confirmed=key)
        ota.update(state_record=state, active_snapshot=key)
        self.assertTrue(ar.audit_compatibility_and_snapshots(audit)["ok"])
        for field, value in (
            ("confirmed_ota", None), ("confirmed_ota", dict(key, sha="broken")),
            ("confirmed_ota", dict(key, tag="android-v1.5.13")),
            ("confirmed_ota", dict(key, digest="1" * 63)), ("confirmed_ota", dict(key, extra=1)),
            ("state_record", None), ("state_record", dict(state, format=True)),
            ("state_record", dict(state, confirmed=dict(key, generation=4.0))),
            ("state_record", dict(state, pending=key)), ("state_record", dict(state, extra=True)),
            ("active_snapshot", dict(key, sha="a" * 40)),
            ("active_snapshot", dict(key, generation=4.0)),
            ("candidate_latest_version", "1.5.13"),
        ):
            with self.subTest(field=field, value=value), self.assertRaises(ar.RecoveryError):
                ar.audit_compatibility_and_snapshots(dict(audit, ota=dict(ota, **{field: value})))
        del ota["state_record"], ota["active_snapshot"]
        ota["confirmed_ota"] = dict(key, generation=5)
        with self.assertRaises(ar.RecoveryError):
            ar.audit_compatibility_and_snapshots(audit)
        del ota["confirmed_ota"]
        with self.assertRaises(ar.RecoveryError):
            ar.audit_compatibility_and_snapshots(audit)

    def test_fallback_snapshots_require_positive_evidence_and_no_rewrite(self):
        absent = dict(exists=False, baseline_sha256=None, after_sha256=None)
        for filename in ar.SNAPSHOT_FILENAMES:
            audit = make_valid_compat_audit()
            snapshots = audit["fallback_snapshots"]
            base = snapshots[filename]
            snapshots[filename] = dict(base, **absent, verified_absent=True)
            self.assertTrue(ar.audit_compatibility_and_snapshots(audit)["ok"])
            for label, changes in (
                ("present_but_absent", dict(verified_absent=True)),
                ("no_data", absent), ("contradictory", dict(exists=False, verified_absent=True)),
                ("forged_flag", dict(rewrite_events=2, rewrite_authorized=True)),
                ("changed_inode", dict(inode_changed=True, rewrite_authorized=True)),
                ("changed_digest", dict(after_sha256="sha256:" + "8"*64, rewrite_authorized=True)),
                ("unapproved", dict(unapproved_rewrite_detected=True, rewrite_authorized=True)),
                ("bad_hash", dict(after_sha256="x", baseline_sha256="x")),
                ("missing_hash", dict(baseline_sha256=None)),
                ("bool_event", dict(rewrite_events=False)), ("negative", dict(rewrite_events=-1)),
                ("non_bool", dict(exists=1)), ("unknown_inode", dict(inode_changed=None)),
            ):
                snapshots[filename] = dict(base, **changes)
                with self.subTest(file=filename, label=label), self.assertRaises(ar.RecoveryError):
                    ar.audit_compatibility_and_snapshots(audit)
            for field in base:
                snapshots[filename] = dict(base)
                del snapshots[filename][field]
                with self.subTest(file=filename, missing=field), self.assertRaises(ar.RecoveryError):
                    ar.audit_compatibility_and_snapshots(audit)

    def test_non_integer_counts_and_danmaku_type_confusion(self):
        for invalid in (False, 0.0, -1, "0", None):
            for field in ("inflight_remote_commands", "disconnected_remote_commands"):
                mutex = make_valid_mutex_state(**{field: invalid})
                with self.subTest(field=field, value=invalid), self.assertRaises(ar.RecoveryError):
                    ar.verify_shared_mutex_and_entrypoint(mutex, operation_id="op-rec-001")
            for field in ("inflight_requests", "active_ws_connections"):
                with self.subTest(field=field, value=invalid), self.assertRaises(ar.RecoveryError):
                    ar.verify_pre_switch_drain(make_valid_drain_state(**{field: invalid}), now=NOW)
        for section, field, value in (
            ("received_danmakus", "receiver_snowflake_id", True),
            ("received_danmakus", "receiver_snowflake_id", 1.0),
            ("pg_danmaku_rows", "id", True),
            ("pg_danmaku_rows", "id", 1.0),
            ("received_danmakus", "is_spoiler", 0),
            ("pg_danmaku_rows", "is_spoiler", 0.0),
        ):
            drain = make_valid_drain_state()
            drain[section][0][field] = value
            with self.subTest(section=section, field=field, value=value), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain, now=NOW)

    def test_room_budgets_and_freeze_positions_require_strict_integers(self):
        keys = ("switch_budget_sec", "rollback_budget_sec", "reconnect_budget_sec")
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(make_valid_drain_state(**dict(zip(keys, (-100, 101, 0)))), now=NOW)
        for field in keys:
            for invalid in (0, -1, True, "1", 1.5):
                with self.subTest(field=field, invalid=invalid), self.assertRaises(ar.RecoveryError):
                    ar.verify_pre_switch_drain(make_valid_drain_state(**{field: invalid}), now=NOW)
        drain = make_valid_drain_state()
        room = drain["watch_party_rooms"][0]
        for position, expected in ((None, None), (True, 1), (1, True), (-1, -1), (0.0, 0)):
            room["expected_frozen_position_ms"] = expected
            room["redis_snapshot"]["positionMs"] = position
            with self.subTest(position=position, expected=expected), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain, now=NOW)
        room["expected_frozen_position_ms"] = room["redis_snapshot"]["positionMs"] = 0
        self.assertTrue(ar.verify_pre_switch_drain(drain, now=NOW)["ok"])

    def test_drain_age_consumes_both_redis_and_hub_grace(self):
        drain = make_valid_drain_state()
        room = drain["watch_party_rooms"][0]
        limit = NOW + timedelta(seconds=120)
        result = ar.verify_pre_switch_drain(drain, now=limit)
        self.assertEqual(result["frozen_rooms"][0]["remaining_ttl_sec"], 120)
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(drain, now=limit + timedelta(microseconds=1))
        room["remaining_ttl_sec"] = 300
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(drain, now=limit + timedelta(seconds=1))
        for offset in (-1, 300):
            with self.subTest(offset=offset), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(make_valid_drain_state(watch_party_rooms=[]),
                                           now=NOW + timedelta(seconds=offset))

    def test_room_grace_is_measured_against_utc_observation(self):
        drain = make_valid_drain_state()
        room = drain["watch_party_rooms"][0]
        snap = room["redis_snapshot"]
        for invalid in ("invalid_ts", "2026-12-28T11:59:00", "2026-12-28T11:59:00+01:00",
                        "2026-12-28T11:54:59Z", "2026-12-28T12:00:06Z"):
            snap["emptySince"] = invalid
            with self.subTest(invalid=invalid), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain, now=NOW)
        snap["emptySince"] = "2026-12-28T12:00:05Z"
        self.assertTrue(ar.verify_pre_switch_drain(drain, now=NOW)["ok"])
        snap["emptySince"] = "2026-12-28T11:59:00.000000000Z"
        for ttl in ("240", 240.0, True, 301):
            room["remaining_ttl_sec"] = ttl
            with self.subTest(ttl=ttl), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain, now=NOW)
        room["remaining_ttl_sec"] = 240
        for offset in (125, 185):
            # Reject inconsistent TTL and an original hub deadline shorter than the budget.
            room["remaining_ttl_sec"] = 240 if offset == 125 else 120
            snap["emptySince"] = (NOW - timedelta(seconds=offset)).isoformat()
            with self.subTest(offset=offset), self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain, now=NOW)
        room["remaining_ttl_sec"] = 240
        snap["emptySince"] = "2026-12-28T11:59:00.123456789Z"
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(dict(drain, observed_at="2026-12-28T12:00:00"), now=NOW)
        del drain["observed_at"]
        with patch.object(ar, "datetime", wraps=datetime) as clock:
            clock.now.return_value = NOW
            self.assertTrue(ar.verify_pre_switch_drain(drain)["ok"])
            clock.now.return_value = NOW + timedelta(minutes=5)
            with self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(drain)

    def test_incomplete_receipts_and_unknown_results_stay_blocked(self):
        drain = make_valid_drain_state()
        row = drain["pg_danmaku_rows"][0]
        drain["pg_danmaku_rows"].append(dict(row, id=99, time_ms=22))
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(drain, now=NOW)
        for missing in ("received_danmakus", "watch_party_rooms", "pg_danmaku_rows"):
            sample = make_valid_drain_state()
            del sample[missing]
            with self.assertRaises(ar.RecoveryError):
                ar.verify_pre_switch_drain(sample, now=NOW)
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(make_valid_drain_state(inbound_writes_paused="false"), now=NOW)
        result = ar.resolve_interrupted_operation(dict(disconnected_after_switch=True,
                                                       observed_container_owned_by_this_op=True))
        self.assertEqual(result["action"], "query_only_no_replay")

    def test_v10b_legacy_client_and_ota_compatibility(self):
        base_ota = make_valid_compat_audit()["ota"]
        cases = [
            ("candidate_legacy_env_only", {**base_ota, "target_supports_external_metadata": False}),
            ("missing_external_mount", {**base_ota, "mount_present": False}),
            ("writable", {**base_ota, "mount_read_only": False}),
            ("unconfirmed_generation", {**base_ota, "candidate_generation": 5}),
            ("generation_downgrade", {**base_ota, "candidate_generation": 3}),
            ("version_below_floor", {**base_ota, "candidate_latest_version": "1.5.10"}),
            ("inflight_ota_active", {**base_ota, "inflight_ota_active": True}),
            ("legacy_client_parse_fail", {**base_ota, "legacy_client_parse_ok": False}),
            ("fallback_to_legacy_env", {**base_ota, "fell_back_to_legacy_env": True}),
        ]
        for label, bad_ota in cases:
            with self.subTest(label=label):
                with self.assertRaises(ar.RecoveryError):
                    ar.audit_compatibility_and_snapshots(make_valid_compat_audit(ota=bad_ota))

        # Queue isolation: unrelated merge or pending related tasks blocked
        with self.assertRaises(ar.RecoveryError):
            ar.audit_compatibility_and_snapshots(
                make_valid_compat_audit(queue={"enabled": True, "authorized_by_unrelated_merge": True, "pending_related_tasks": [], "realtime_authorization_valid": True})
            )
        with self.assertRaises(ar.RecoveryError):
            ar.audit_compatibility_and_snapshots(
                make_valid_compat_audit(queue={"enabled": True, "authorized_by_unrelated_merge": False, "pending_related_tasks": ["android-release-7"], "realtime_authorization_valid": True})
            )

    # ------------------------------------------------------------------
    # V-10.c & V-10.e: Single-service override diff, atomic .env & clean rebuild
    # ------------------------------------------------------------------
    def test_v10c_and_v10e_override_diff_atomic_env_and_clean_render(self):
        override_yaml = ar.build_override_compose(IMAGE_NEW)
        self.assertEqual(override_yaml, f"services:\n  api:\n    image: {IMAGE_NEW}\n")

        base_cfg = make_rendered_compose(IMAGE_OLD)
        good_preview = make_rendered_compose(IMAGE_NEW)
        diff_ok = ar.verify_rendered_compose_diff(
            base_cfg, good_preview, IMAGE_NEW, project_name="kirastream-isolated"
        )
        self.assertEqual(diff_ok["changed_paths"], ["services.api.image"])

        # Reject extra port, extra volume, extra service, or extra env diff
        bad_port = copy.deepcopy(good_preview)
        bad_port["services"]["api"]["ports"][0]["published"] = "9090"
        with self.assertRaises(ar.RecoveryError) as c_port:
            ar.verify_rendered_compose_diff(base_cfg, bad_port, IMAGE_NEW)
        self.assertIn("services.api.ports[0].published", c_port.exception.details["unexpected_diff_paths"])

        bad_service = copy.deepcopy(good_preview)
        bad_service["services"]["extra"] = {"image": "alpine"}
        with self.assertRaises(ar.RecoveryError):
            ar.verify_rendered_compose_diff(base_cfg, bad_service, IMAGE_NEW)

        # Exact single-service Compose command
        cmd = ar.build_single_service_up_command(
            ["/opt/kirastream/docker-compose.ecs.yml"],
            project_name="kirastream-isolated",
            env_file="/opt/kirastream/.env",
            docker_context="isolated-ctx",
        )
        self.assertEqual(
            cmd,
            [
                "docker", "--context", "isolated-ctx",
                "compose", "--project-name", "kirastream-isolated",
                "--env-file", "/opt/kirastream/.env",
                "-f", "/opt/kirastream/docker-compose.ecs.yml",
                "up", "-d", "--no-build", "--pull", "never", "--no-deps", "api",
            ],
        )

        # Atomic persistent .env update preserves all other lines, mode 0600, and creates restricted backup
        with tempfile.TemporaryDirectory() as tmpdir:
            env_file = Path(tmpdir) / ".env"
            backup_dir = Path(tmpdir) / "backups"
            original_env = (
                "# KiraStream ECS config\n"
                "KIRASTREAM_PG_PASSWORD=super-secret-value\n"
                f"KIRASTREAM_IMAGE={IMAGE_OLD}\n"
                "TZ=Asia/Shanghai\n"
            )
            env_file.write_text(original_env, encoding="utf-8")
            os.chmod(str(env_file), 0o600)

            receipt = ar.update_persistent_image_env(
                env_file, IMAGE_NEW, backup_dir=backup_dir, operation_id="op-rec-001"
            )
            self.assertEqual(stat.S_IMODE(env_file.stat().st_mode), 0o600)
            updated_text = env_file.read_text(encoding="utf-8")
            self.assertIn("KIRASTREAM_PG_PASSWORD=super-secret-value\n", updated_text)
            self.assertIn(f"KIRASTREAM_IMAGE={IMAGE_NEW}\n", updated_text)
            self.assertIn("TZ=Asia/Shanghai\n", updated_text)
            backup_path = Path(receipt["backup_path"])
            self.assertEqual(stat.S_IMODE(backup_path.stat().st_mode), 0o600)
            self.assertEqual(backup_path.read_text(encoding="utf-8"), original_env)

            # V-10.e: Clean-environment docker compose config strips KIRASTREAM_IMAGE from process env
            seen_env = {}

            def fake_runner(argv, **kwargs):
                seen_env.update(kwargs["env"])
                return subprocess.CompletedProcess(argv, 0, stdout=json.dumps(good_preview), stderr="")

            with patch.dict(os.environ, {"KIRASTREAM_IMAGE": IMAGE_OLD, "COMPOSE_FILE": "evil.yml"}):
                clean_cfg = ar.render_compose_config_cli(
                    ["/opt/kirastream/docker-compose.ecs.yml"],
                    project_name="kirastream-isolated",
                    env_file=str(env_file),
                    clean_env=True,
                    runner=fake_runner,
                )
            self.assertNotIn("KIRASTREAM_IMAGE", seen_env)
            self.assertNotIn("COMPOSE_FILE", seen_env)
            self.assertTrue(ar.verify_clean_render_matches_preview(good_preview, clean_cfg, IMAGE_NEW)["ok"])

            # If clean render drifted back to old image (simulating transient export only), MUST fail!
            with self.assertRaises(ar.RecoveryError):
                ar.verify_clean_render_matches_preview(good_preview, base_cfg, IMAGE_NEW)

            # Restore fails if external writer modified .env
            env_file.write_text(updated_text + "# external deploy\n", encoding="utf-8")
            with self.assertRaises(ar.RecoveryError) as c_ext:
                ar.restore_persistent_image_env(
                    env_file,
                    backup_path,
                    expected_current_sha256=receipt["updated_sha256"],
                    expected_original_sha256=receipt["original_sha256"],
                )
            self.assertEqual(c_ext.exception.code, "EXTERNAL_ENV_MODIFICATION")

            # Restore succeeds when .env still matches this operation's write
            env_file.write_text(updated_text, encoding="utf-8")
            restored = ar.restore_persistent_image_env(
                env_file,
                backup_path,
                expected_current_sha256=receipt["updated_sha256"],
                expected_original_sha256=receipt["original_sha256"],
            )
            self.assertEqual(restored["restored_sha256"], receipt["original_sha256"])
            self.assertEqual(env_file.read_text(encoding="utf-8"), original_env)

    # ------------------------------------------------------------------
    # V-10.d & V-10.h: Deep dependency, client, Admin & Redis cache readback
    # ------------------------------------------------------------------
    def test_v10d_and_v10h_post_switch_deep_verification(self):
        expected, observed = make_healthy_verify_pair()
        res = ar.verify_switched_api(expected, observed)
        self.assertTrue(res["ok"])
        self.assertTrue(res["pg_verified"])
        self.assertTrue(res["redis_verified"])
        self.assertTrue(res["admin_verified"])

        # Bailian-enabled healthy instance still proves +pgvector from startup logs
        obs_bailian = copy.deepcopy(observed)
        obs_bailian["vector_index_mode"] = "bailian-qwen-plus"
        self.assertTrue(ar.verify_switched_api(expected, obs_bailian)["ok"])

        # Reject mismatch on any of the 4 /api/v1/app/version fields
        for field in ("latestVersion", "minSupportedVersion", "downloadUrl", "changelog"):
            bad = copy.deepcopy(observed)
            bad["app_version"][field] = "tampered"
            with self.subTest(app_version_field=field):
                with self.assertRaises(ar.RecoveryError) as ctx:
                    ar.verify_switched_api(expected, bad)
                self.assertEqual(ctx.exception.code, "APP_VERSION_MISMATCH")

        # Reject wrong sync progress (must be 42000 / v7) or Admin unauth bypass
        bad_sync = copy.deepcopy(observed)
        bad_sync["sync_progress"]["version"] = 6
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_sync)

        bad_admin = copy.deepcopy(observed)
        bad_admin["admin_probe"]["unauth_status_code"] = 200
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_admin)

        # V-10.h: Reject Redis calendar cache miss, missing isolated marker, or unverified instance connection
        bad_cal_miss = copy.deepcopy(observed)
        bad_cal_miss["calendar_probe"]["cached"] = False
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_cal_miss)

        bad_cal_conn = copy.deepcopy(observed)
        bad_cal_conn["calendar_probe"]["redis_hit_verified_for_instance"] = False
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_cal_conn)

        # Reject sibling container / volume / mount changes
        bad_sibling = copy.deepcopy(observed)
        bad_sibling["other_containers"]["postgres"]["container_id"] = "9" * 64
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_sibling)

        # Reject late external probe targeting previous container instance
        bad_probe = copy.deepcopy(observed)
        bad_probe["external_probe"]["target_instance_id"] = CONTAINER_OLD
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, bad_probe)

    # ------------------------------------------------------------------
    # V-10.f: Fake-healthy rejection (/healthz 200 OK while PG/Redis/pgvector degraded)
    # ------------------------------------------------------------------
    def test_v10f_fake_healthy_rejected(self):
        expected, observed = make_healthy_verify_pair()

        # Case 1: PG unreachable -> memory store fallback while /healthz is still 200 ok
        pg_fallback = copy.deepcopy(observed)
        pg_fallback["startup_logs"] = (
            "[kirastream-api] PostgreSQL ping failed (dial tcp refused), falling back to memory store\n"
            "[kirastream-api] Redis connected cleanly\n"
            "[kirastream-api] Vector index ready (mode=local-hashed model=local-hashed-256d count=24)\n"
            "[kirastream-api] v1.5.11 listening on :8080 (pg=false redis=true)\n"
        )
        pg_fallback["vector_index_mode"] = "local-hashed"
        with self.assertRaises(ar.RecoveryError) as c_pg:
            ar.verify_switched_api(expected, pg_fallback)
        self.assertEqual(c_pg.exception.code, "FAKE_HEALTHY_DEGRADED_DEPENDENCY")
        self.assertTrue(c_pg.exception.details["healthz_ok"])

        # Case 2: Redis unreachable -> local cache fallback while /healthz is still 200 ok
        redis_fallback = copy.deepcopy(observed)
        redis_fallback["startup_logs"] = (
            "[kirastream-api] PostgreSQL connected cleanly\n"
            "[kirastream-api] Redis ping failed (dial tcp refused), falling back to local cache\n"
            "[kirastream-api] Vector index ready (mode=local-hashed+pgvector model=local-hashed-256d count=24)\n"
            "[kirastream-api] v1.5.11 listening on :8080 (pg=true redis=false)\n"
        )
        with self.assertRaises(ar.RecoveryError) as c_rd:
            ar.verify_switched_api(expected, redis_fallback)
        self.assertEqual(c_rd.exception.code, "FAKE_HEALTHY_DEGRADED_DEPENDENCY")

        # Case 3: pgvector schema init failed -> memory vector index while /healthz is still 200 ok
        vec_fallback = copy.deepcopy(observed)
        vec_fallback["startup_logs"] = (
            "[kirastream-api] PostgreSQL connected cleanly\n"
            "[kirastream-api] Redis connected cleanly\n"
            "[rag] pgvector schema init failed (extension vector not available), falling back to memory index\n"
            "[kirastream-api] Vector index ready (mode=local-hashed model=local-hashed-256d count=24)\n"
            "[kirastream-api] v1.5.11 listening on :8080 (pg=true redis=true)\n"
        )
        vec_fallback["vector_index_mode"] = "local-hashed"
        with self.assertRaises(ar.RecoveryError) as c_vec:
            ar.verify_switched_api(expected, vec_fallback)
        self.assertEqual(c_vec.exception.code, "FAKE_HEALTHY_DEGRADED_DEPENDENCY")

    # ------------------------------------------------------------------
    # V-10.g: Conditional rollback vs freeze for forward-fix
    # ------------------------------------------------------------------
    def test_v10g_conditional_rollback_and_freeze(self):
        safe_state = {
            "failure_confirmed": True,
            "permit_valid": True,
            "allowed_rollback": True,
            "lock_held_by_this_op": True,
            "current_instance_present": True,
            "current_instance_owned_by_this_op": True,
            "current_config_owned_by_this_op": True,
            "external_takeover": False,
            "newer_deployment_completed": False,
            "new_writes_after_reopen": False,
            "original_image_still_compatible": True,
            "rollback_attempts": 0,
            "previous_rollback_failed": False,
            "allow_data_volume_restore": False,
        }
        allow = ar.evaluate_conditional_rollback(safe_state)
        self.assertTrue(allow["allow_rollback"])
        self.assertEqual(allow["action"], "rollback_api_only")
        self.assertTrue(allow["repeat_full_verification"])

        freeze_cases = [
            ("third_party_takeover", {"external_takeover": True}),
            ("newer_deploy_completed", {"newer_deployment_completed": True}),
            ("original_incompatible", {"original_image_still_compatible": False}),
            ("int_failure", {"failure_confirmed": 1}),
            ("int_takeover", {"external_takeover": 0}),
            ("bool_attempts", {"rollback_attempts": False}),
            ("float_attempts", {"rollback_attempts": 0.0}),
            ("negative_attempts", {"rollback_attempts": -1}),
            ("missing_attempts", {"rollback_attempts": None}),
            ("rollback_already_failed_no_loop", {"rollback_attempts": 1, "previous_rollback_failed": True}),
            ("permit_revoked", {"permit_valid": False}),
            ("rollback_not_permitted", {"allowed_rollback": False}),
            ("failure_unconfirmed", {"failure_confirmed": False}),
            ("new_writes_after_reopen", {"new_writes_after_reopen": True}),
            ("volume_restore_forbidden", {"allow_data_volume_restore": True}),
        ]
        for label, delta in freeze_cases:
            with self.subTest(label=label):
                decision = ar.evaluate_conditional_rollback({**safe_state, **delta})
                self.assertFalse(decision["allow_rollback"])
                self.assertEqual(decision["action"], "freeze_for_forward_fix")
                self.assertTrue(decision["preserve_evidence"])

    # ------------------------------------------------------------------
    # V-10.i, V-10.j, V-10.k: Danmaku archival drain, continuity & snapshot audit
    # ------------------------------------------------------------------
    def test_v10i_v10j_v10k_danmaku_drain_and_snapshot_audit(self):
        # V-10.j positive case: distinct receiver snowflake ID (1823456789012345) vs PG row ID (42)
        drain_ok = ar.verify_pre_switch_drain(make_valid_drain_state(), now=NOW)
        self.assertTrue(drain_ok["ok"])
        corr = drain_ok["danmaku_correlations"][0]
        self.assertEqual(corr["receiver_snowflake_id"], 1823456789012345)
        self.assertEqual(corr["pg_row_id"], 42)
        self.assertTrue(corr["ids_distinct"])

        # V-10.i case 1: Redis visible & PG 0 rows + archive timeout -> blocked before .env write
        timeout_state = make_valid_drain_state()
        timeout_state["received_danmakus"][0]["archive_status"] = "timeout"
        timeout_state["pg_danmaku_rows"] = []
        with self.assertRaises(ar.RecoveryError) as c_to:
            ar.verify_pre_switch_drain(timeout_state, now=NOW)
        self.assertEqual(c_to.exception.code, "DANMAKU_ARCHIVE_INCOMPLETE")

        # V-10.i case 2: Redis visible & PG 0 rows even if status claims archived -> blocked!
        zero_pg_state = make_valid_drain_state(pg_danmaku_rows=[])
        with self.assertRaises(ar.RecoveryError) as c_zero:
            ar.verify_pre_switch_drain(zero_pg_state, now=NOW)
        self.assertEqual(c_zero.exception.code, "DANMAKU_NOT_ARCHIVED_IN_PG")

        # V-10.i case 3: Drain evidence unavailable / incomplete receipt manifest -> blocked!
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(make_valid_drain_state(danmaku_evidence_available=False), now=NOW)
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(make_valid_drain_state(danmaku_receipt_manifest_complete=False), now=NOW)

        # V-10.j: Ambiguous duplicate PG rows or manual replay rejected
        dup_rows = make_valid_drain_state()["pg_danmaku_rows"]
        with self.assertRaises(ar.RecoveryError) as c_dup:
            ar.verify_pre_switch_drain(make_valid_drain_state(pg_danmaku_rows=[dup_rows[0], {**dup_rows[0], "id": 43}]), now=NOW)
        self.assertEqual(c_dup.exception.code, "DANMAKU_ARCHIVE_AMBIGUOUS")
        with self.assertRaises(ar.RecoveryError):
            ar.verify_pre_switch_drain(make_valid_drain_state(manual_replay_or_backfill_used=True), now=NOW)

        # V-10.k: Unapproved fallback rewrite on /data/danmakus.json or /data/sync.json rejected
        # EVEN WHEN content SHA-256 is identical!
        same_digest_rewrite = make_valid_compat_audit()
        same_digest_rewrite["fallback_snapshots"]["danmakus.json"]["rewrite_events"] = 1
        same_digest_rewrite["fallback_snapshots"]["danmakus.json"]["inode_changed"] = True
        with self.assertRaises(ar.RecoveryError) as c_snap:
            ar.audit_compatibility_and_snapshots(same_digest_rewrite)
        self.assertEqual(c_snap.exception.code, "UNAPPROVED_SNAPSHOT_REWRITE")

        # Post-switch / post-rollback PG danmaku continuity check
        expected, observed = make_healthy_verify_pair()
        expected["expected_danmaku_pg"] = {
            "pg_row_id": 42,
            "episode_id": 9901,
            "time_ms": 12345,
            "mode": 1,
            "color": "#FFFFFF",
            "sender_name": "drill_user",
            "is_spoiler": False,
        }
        observed["danmaku_pg_check"] = {**expected["expected_danmaku_pg"], "marker_row_count": 1}
        self.assertTrue(ar.verify_switched_api(expected, observed)["ok"])
        for field, value in (("pg_row_id", 42.0), ("is_spoiler", 0), ("marker_row_count", True)):
            sample = dict(observed["danmaku_pg_check"], **{field: value})
            with self.subTest(field=field), self.assertRaises(ar.RecoveryError):
                ar.verify_switched_api(expected, dict(observed, danmaku_pg_check=sample))
        observed["danmaku_pg_check"]["marker_row_count"] = 2
        with self.assertRaises(ar.RecoveryError):
            ar.verify_switched_api(expected, observed)

    # ------------------------------------------------------------------
    # V-10.l: Conditional inbound restore & isolated write-after-read
    # ------------------------------------------------------------------
    def test_v10l_conditional_inbound_restore_and_write_readback(self):
        base_state = {
            "operation_id": "op-rec-001",
            "originally_open": True,
            "paused_by_this_op": True,
            "pause_owner_operation_id": "op-rec-001",
            "permit_valid": True,
            "lock_held_by_this_op": True,
            "current_instance_owned_by_this_op": True,
            "current_config_owned_by_this_op": True,
            "external_takeover": False,
            "result_unknown": False,
            "verification_passed": True,
            "host_deploy_freeze_tracked_separately": True,
        }
        ok = ar.evaluate_inbound_restore(base_state)
        self.assertTrue(ok["allow_restore"])
        self.assertTrue(ok["host_deploy_freeze_tracked_separately"])

        # Pre-switch abort after pause may restore ONLY when original instance/data safe & owned
        pre_abort = {
            **base_state,
            "verification_passed": False,
            "pre_switch_aborted_cleanly": True,
            "original_instance_and_data_safe": True,
        }
        self.assertTrue(ar.evaluate_inbound_restore(pre_abort)["allow_restore"])

        # Reject originally closed, revoked permit, external takeover, unknown result, unowned pause
        for label, delta in (
            ("originally_closed", {"originally_open": False}),
            ("permit_revoked", {"permit_valid": False}),
            ("external_takeover", {"external_takeover": True}),
            ("outcome_unknown", {"result_unknown": True}),
            ("pause_owned_by_other", {"pause_owner_operation_id": "other-op"}),
        ):
            with self.subTest(label=label):
                res = ar.evaluate_inbound_restore({**base_state, **delta})
                self.assertFalse(res["allow_restore"])
                self.assertEqual(res["action"], "keep_blocked")

        # Isolated PUT progress (43000ms, v7 -> v8) + GET & PG readback
        write_ok = ar.verify_post_restore_write_and_reconnect({
            "is_production_target": False,
            "profile_id": "demo",
            "episode_id": 17,
            "expected_position_ms": 43000,
            "expected_new_version": 8,
            "progress_put": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "progress_get": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "progress_pg": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "new_writes_observed_after_reopen": True,
        })
        self.assertTrue(write_ok["ok"])
        self.assertTrue(write_ok["compensation_permit_invalidated"])

        # Production synthetic write forbidden
        with self.assertRaises(ar.RecoveryError):
            ar.verify_post_restore_write_and_reconnect({"is_production_target": True})

    # ------------------------------------------------------------------
    # V-10.m: Watch-party room freeze snapshot, grace TTL & reconnect
    # ------------------------------------------------------------------
    def test_v10m_watch_party_room_freeze_and_reconnect(self):
        # Reject snapshot save failure, stale position, insufficient TTL, active clients, TTL extension, resurrection
        base_room = make_valid_drain_state()["watch_party_rooms"][0]
        bad_rooms = [
            ("snapshot_not_persisted", {**base_room, "freeze_snapshot_persisted_in_redis": False}),
            ("stale_position", {**base_room, "redis_snapshot": {**base_room["redis_snapshot"], "positionMs": 1000}}),
            ("not_paused", {**base_room, "redis_snapshot": {**base_room["redis_snapshot"], "isPlaying": True}}),
            ("insufficient_ttl", {**base_room, "remaining_ttl_sec": 60}),  # budget = 120
            ("active_clients", {**base_room, "active_connections": 1}),
            ("invalid_count", {**base_room, "active_connections": False}),
            ("invalid_expiry", {**base_room, "expired": "false"}),
            ("invalid_leave", {**base_room, "explicitly_left": "false"}),
            ("ttl_extended_forbidden", {**base_room, "ttl_extended_by_recovery": True}),
            ("expired_resurrected", {"room_code": "DEAD01", "expired": True, "resurrected": True}),
        ]
        for label, bad_room in bad_rooms:
            with self.subTest(label=label):
                with self.assertRaises(ar.RecoveryError):
                    ar.verify_pre_switch_drain(make_valid_drain_state(watch_party_rooms=[bad_room]), now=NOW)

        # Explicitly left / expired rooms that stay deleted do not block switch
        ok = ar.verify_pre_switch_drain(
            make_valid_drain_state(watch_party_rooms=[
                base_room,
                {"room_code": "LEFT01", "explicitly_left": True, "resurrected": False},
            ]), now=NOW,
        )
        self.assertEqual(len(ok["frozen_rooms"]), 1)

        # Grace-window reconnect check
        reconn = ar.verify_post_restore_write_and_reconnect({
            "is_production_target": False,
            "progress_put": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "progress_get": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "progress_pg": {"profileId": "demo", "episodeId": 17, "positionMs": 43000, "version": 8},
            "room_reconnect": {
                "reconnected_within_original_grace": True,
                "room_code": "KIRA99",
                "expected_room_code": "KIRA99",
                "initial_position_ms": 98765,
                "expected_frozen_position_ms": 98765,
                "initial_is_playing": False,
                "playback_resumed_ok": True,
                "ttl_extended_by_recovery": False,
                "expired_room_resurrected": False,
            },
        })
        self.assertTrue(reconn["ok"])

    # ------------------------------------------------------------------
    # V-11.a: Two-phase interruption, post-switch disconnect & callbacks
    # ------------------------------------------------------------------
    def test_v11a_two_phase_interruption_and_callbacks(self):
        # 1) Config written while container untouched (owned & authorized) -> restore config only, NO restart
        p1 = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "env_written": True,
            "container_unchanged": True,
            "lock_held_by_this_op": True,
            "permit_valid": True,
            "current_config_matches_this_op": True,
        })
        self.assertEqual(p1["action"], "restore_original_config_only")
        self.assertFalse(p1["restart_container"])

        # 2) Post-switch disconnect where switch already took effect -> confirm readonly, zero replay
        p2_done = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "disconnected_after_switch": True,
            "observed_container_image_id": LOCAL_ID_NEW,
            "target_local_image_id": LOCAL_ID_NEW,
            "observed_env_sha256": "sha256:" + "7" * 64,
            "expected_target_env_sha256": "sha256:" + "7" * 64,
            "observed_container_owned_by_this_op": True,
        })
        self.assertEqual(p2_done["action"], "confirm_existing_switch_readonly")
        self.assertFalse(p2_done["replay_write"])

        # 3) Post-switch disconnect with unknown remote state -> query only, zero replay
        p2_unknown = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "disconnected_after_switch": True,
            "observed_container_image_id": None,
            "target_local_image_id": LOCAL_ID_NEW,
        })
        self.assertEqual(p2_unknown["action"], "query_only_no_replay")
        self.assertFalse(p2_unknown["replay_write"])

        # 4) Duplicate / late / wrong-target callback ignored
        dup_cb = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "host_id": "ecs-hz-isolated-01:uuid-9876",
            "current_container_id": CONTAINER_NEW,
            "seen_callback_ids": ["cb-1"],
            "callback": {
                "callback_id": "cb-1",
                "operation_id": "op-rec-001",
                "service": "api",
                "host_id": "ecs-hz-isolated-01:uuid-9876",
                "target_instance_id": CONTAINER_NEW,
            },
        })
        self.assertEqual(dup_cb["action"], "ignore_callback")

        wrong_cb = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "host_id": "ecs-hz-isolated-01:uuid-9876",
            "current_container_id": CONTAINER_NEW,
            "callback": {
                "callback_id": "cb-2",
                "operation_id": "op-rec-001",
                "service": "api",
                "host_id": "ecs-hz-isolated-01:uuid-9876",
                "target_instance_id": CONTAINER_OLD,
            },
        })
        self.assertEqual(wrong_cb["action"], "ignore_callback")

        # 5) Newer deployment completed first -> zero overwrites by old attempt
        newer = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "env_written": True,
            "container_unchanged": True,
            "newer_deployment_completed": True,
        })
        self.assertEqual(newer["action"], "freeze_preserve_newer_deploy")
        self.assertEqual(newer["overwrite_count"], 0)

    # ------------------------------------------------------------------
    # V-11.b: Revocation, disablement, resource cleanup & secret redaction
    # ------------------------------------------------------------------
    def test_v11b_revocation_cleanup_and_redaction(self):
        # Disabling recovery blocks new operations but leaves query-op read-only available
        with self.assertRaises(ar.RecoveryError) as c_dis:
            ar.validate_recovery_permit(make_valid_permit(), now=NOW, recovery_disabled=True)
        self.assertEqual(c_dis.exception.code, "RECOVERY_DISABLED")

        rec_query = ar.resolve_interrupted_operation({
            "operation_id": "op-rec-001",
            "revoked_or_cancelled": True,
        })
        self.assertEqual(rec_query["action"], "stop_new_ops_keep_record_queryable")
        self.assertTrue(rec_query["record_queryable"])

        # Resource scope cleans owned temp files/handles/processes/locks while preserving valid config & other platform files
        class DummyHandle:
            def __init__(self):
                self.closed = False

            def close(self):
                self.closed = True

        class DummyLock:
            def __init__(self):
                self.released = False

            def release(self):
                self.released = True

        with tempfile.TemporaryDirectory() as tmpdir:
            tmp_override = Path(tmpdir) / "override.yml"
            tmp_override.write_text("services:\n  api:\n    image: x\n", encoding="utf-8")
            valid_env = Path(tmpdir) / ".env"
            valid_env.write_text("KEEP=1\n", encoding="utf-8")
            other_platform_file = Path(tmpdir) / "android-release.json"
            other_platform_file.write_text('{"version":"1.5.12"}\n', encoding="utf-8")

            handle = DummyHandle()
            lock = DummyLock()
            with self.assertRaises(RuntimeError):
                with ar.RecoveryResourceScope("op-rec-001") as scope:
                    scope.register_temp_path(tmp_override)
                    scope.register_preserved_path(valid_env)
                    scope.register_closable(handle)
                    scope.register_lock(lock)
                    raise RuntimeError("simulated force-stop / cancellation")

            self.assertFalse(tmp_override.exists())
            self.assertTrue(valid_env.exists())
            self.assertTrue(other_platform_file.exists())
            self.assertTrue(handle.closed)
            self.assertTrue(lock.released)
            self.assertEqual(scope.cleanup_receipt["locks_released"], 1)

        # Redaction guarantees zero secrets/DSNs leak in diagnostics
        redacted = ar.redact_value({
            "KIRASTREAM_PG_PASSWORD": "my-db-pass",
            "admin_token": "tok-123",
            "log_line": "postgres://user:pass@host:5432/db",
            "safe_field": "ok",
        })
        self.assertEqual(redacted["KIRASTREAM_PG_PASSWORD"], "<REDACTED>")
        self.assertEqual(redacted["admin_token"], "<REDACTED>")
        self.assertEqual(redacted["log_line"], "<REDACTED_URI>")
        self.assertEqual(redacted["safe_field"], "ok")

    # ------------------------------------------------------------------
    # CLI smoke test (audit-snapshots & query-op & validate-permit)
    # ------------------------------------------------------------------
    def test_cli_entrypoints_offline(self):
        with tempfile.TemporaryDirectory() as tmpdir:
            data_dir = Path(tmpdir) / "data"
            data_dir.mkdir()
            (data_dir / "danmakus.json").write_text('{"items":[]}\n', encoding="utf-8")
            (data_dir / "sync.json").write_text('{"progress":[],"fingerprints":[]}\n', encoding="utf-8")

            out = io.StringIO()
            with patch.object(sys, "stdout", out):
                rc = ar.main(["audit-snapshots", "--data-dir", str(data_dir)])
            self.assertEqual(rc, 0)
            parsed = json.loads(out.getvalue())
            self.assertTrue(parsed["snapshots"]["danmakus.json"]["exists"])
            self.assertTrue(parsed["snapshots"]["sync.json"]["exists"])

            permit_path = Path(tmpdir) / "permit.json"
            permit_path.write_text(
                json.dumps(make_valid_permit(
                    valid_from="2020-01-01T00:00:00Z",
                    valid_until="2099-01-01T00:00:00Z",
                )),
                encoding="utf-8",
            )
            out2 = io.StringIO()
            with patch.object(sys, "stdout", out2):
                rc2 = ar.main(["validate-permit", "--permit-file", str(permit_path)])
            self.assertEqual(rc2, 0)
            self.assertTrue(json.loads(out2.getvalue())["ok"])

            state_path = Path(tmpdir) / "state.json"
            state_path.write_text(
                json.dumps({"operation_id": "op-rec-001", "disconnected_after_switch": True}),
                encoding="utf-8",
            )
            out3 = io.StringIO()
            with patch.object(sys, "stdout", out3):
                rc3 = ar.main(["query-op", "--state-file", str(state_path)])
            self.assertEqual(rc3, 0)
            self.assertEqual(json.loads(out3.getvalue())["resolution"]["action"], "query_only_no_replay")

    def test_cli_docker_compose_workflows_and_live_http_probe(self):
        from http.server import BaseHTTPRequestHandler, HTTPServer
        import threading

        expected, observed = make_healthy_verify_pair()
        expected["expected_image_ref"] = IMAGE_NEW
        admin_secret = "drill-admin-secret-xyz"

        class MockApiHandler(BaseHTTPRequestHandler):
            def log_message(self, fmt, *args):
                return

            def _send(self, code, obj):
                raw = json.dumps(obj).encode("utf-8")
                self.send_response(code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                if self.path == "/healthz":
                    return self._send(200, observed["healthz"])
                if self.path == "/api/v1/app/version":
                    return self._send(200, observed["app_version"])
                if self.path == "/api/v1/sync/progress/17?profileId=demo":
                    return self._send(200, observed["sync_progress"])
                if self.path == "/api/v1/catalog/calendar":
                    return self._send(200, {
                        "days": observed["calendar_probe"]["days"],
                        "source": "bangumi",
                        "cached": True,
                    })
                if self.path == "/api/v1/admin/overview":
                    if self.headers.get("X-Admin-Token") != admin_secret:
                        return self._send(401, {"code": "UNAUTHORIZED"})
                    return self._send(200, {
                        "activeRooms": 0,
                        "onlineConnections": 0,
                        "totalDanmakus": 1,
                        "filterWordCount": 5,
                        "trackedProgressCount": 1,
                        "fingerprintCount": 0,
                        "serverVersion": "1.5.11",
                    })
                if self.path == "/api/v1/admin/ai/index-status":
                    if self.headers.get("X-Admin-Token") != admin_secret:
                        return self._send(401, {"code": "UNAUTHORIZED"})
                    return self._send(200, {"mode": "local-hashed+pgvector", "model": "local-hashed-256d", "indexedCount": 24})
                return self._send(404, {"code": "NOT_FOUND"})

        server = HTTPServer(("127.0.0.1", 0), MockApiHandler)
        port = server.server_address[1]
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        self.addCleanup(server.shutdown)
        self.addCleanup(server.server_close)

        with tempfile.TemporaryDirectory() as tmpdir:
            td = Path(tmpdir)
            compose_path = td / "docker-compose.ecs.yml"
            compose_path.write_text("name: kirastream-isolated\nservices:\n  api:\n    image: ${KIRASTREAM_IMAGE}\n", encoding="utf-8")
            env_path = td / ".env"
            orig_env_content = f"KIRASTREAM_PG_PASSWORD=secret\nKIRASTREAM_IMAGE={IMAGE_OLD}\n"
            env_path.write_text(orig_env_content, encoding="utf-8")
            os.chmod(str(env_path), 0o600)

            base_cfg = make_rendered_compose(IMAGE_OLD)
            base_cfg["networks"]["kirastream_net"]["internal"] = True
            new_cfg = copy.deepcopy(base_cfg)
            new_cfg["services"]["api"]["image"] = IMAGE_NEW
            config_fp = ar.compute_config_fingerprint(base_cfg, {".env": ar.sha256_file(env_path)})

            permit = make_valid_permit(
                valid_from="2020-01-01T00:00:00Z",
                valid_until="2099-01-01T00:00:00Z",
                config_fingerprint=config_fp,
                isolated_drill=True, active=True, operator_principal=str(os.geteuid()),
                shared_lock=str((td / "recovery.lock").resolve()),
            )
            permit_path = td / "permit.json"
            permit_path.write_text(json.dumps(permit), encoding="utf-8")
            drain_path = td / "drain.json"
            drain_path.write_text(json.dumps(make_valid_drain_state()), encoding="utf-8")
            expected_path = td / "expected.json"
            expected_path.write_text(json.dumps(expected), encoding="utf-8")
            backup_dir = td / "backups"
            lock_file = td / "recovery.lock"

            lock_file.touch()
            op = permit["operation_id"]
            mutex_path = td / "mutex.json"
            audit_path = td / "compat.json"
            mutex = make_valid_mutex_state(operation_id=op, entrypoint_mode="direct_controlled_host")
            mutex_path.write_text(json.dumps(mutex))
            audit = make_valid_compat_audit(operation_id=op)
            audit["ota"]["active_host_mode"] = "legacy_env"
            audit_path.write_text(json.dumps(audit))
            drain_path.write_text(json.dumps(make_valid_drain_state(operation_id=op)))
            evidence = ["--host-id", permit["host_id"], "--compat-file", str(audit_path),
                        "--mutex-file", str(mutex_path)]
            state = {"switched": False, "up_cmds": []}

            def fake_subprocess_run(cmd, **kwargs):
                if "info" in cmd:
                    return subprocess.CompletedProcess(cmd, 0, stdout=permit["host_id"], stderr="")
                if "config" in cmd and "--format" in cmd:
                    f_count = cmd.count("-f")
                    if f_count > 1 or IMAGE_NEW in Path(cmd[cmd.index("--env-file")+1]).read_text():
                        return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(new_cfg), stderr="")
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(base_cfg), stderr="")
                if "ps" in cmd and "-q" in cmd:
                    api_id = CONTAINER_NEW if state["switched"] else CONTAINER_OLD
                    return subprocess.CompletedProcess(cmd, 0, stdout=f"{api_id}\n{'1'*64}\n{'2'*64}\n", stderr="")
                if "image" in cmd and "inspect" in cmd:
                    ref = cmd[-1]
                    if ref == IMAGE_OLD:
                        info = {"Id": LOCAL_ID_OLD, "Os": "linux", "Architecture": "amd64", "RepoDigests": [IMAGE_OLD]}
                    else:
                        info = {"Id": LOCAL_ID_NEW, "Os": "linux", "Architecture": "amd64", "RepoDigests": [IMAGE_NEW]}
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(info) + "\n", stderr="")
                if "inspect" in cmd:
                    api_id = CONTAINER_NEW if state["switched"] else CONTAINER_OLD
                    api_img = LOCAL_ID_NEW if state["switched"] else LOCAL_ID_OLD
                    items = [
                        {
                            "Id": api_id,
                            "Image": api_img,
                            "Config": {"Labels": {"com.docker.compose.service": "api"}},
                            "Mounts": [{"Type": "volume", "Name": "kirastream_api_data", "Source": None, "Destination": "/data", "RW": True}],
                            "NetworkSettings": {"Networks": {"kirastream_net": {}}},
                        },
                        {
                            "Id": "1" * 64,
                            "Image": "sha256:" + "3" * 64,
                            "Config": {"Labels": {"com.docker.compose.service": "postgres"}},
                            "Mounts": [{"Type": "volume", "Name": "kirastream_pg_data", "Source": None, "Destination": "/var/lib/postgresql/data", "RW": True}],
                            "NetworkSettings": {"Networks": {"kirastream_net": {}}},
                        },
                        {
                            "Id": "2" * 64,
                            "Image": "sha256:" + "4" * 64,
                            "Config": {"Labels": {"com.docker.compose.service": "redis"}},
                            "Mounts": [],
                            "NetworkSettings": {"Networks": {"kirastream_net": {}}},
                        },
                    ]
                    return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps(items), stderr="")
                if "up" in cmd and "api" in cmd:
                    state["up_cmds"].append(cmd)
                    state["switched"] = IMAGE_NEW in env_path.read_text(encoding="utf-8")
                    return subprocess.CompletedProcess(cmd, 0, stdout="Recreated api\n", stderr="")
                if "logs" in cmd:
                    return subprocess.CompletedProcess(cmd, 0, stdout=observed["startup_logs"], stderr="")
                raise AssertionError(f"unexpected subprocess cmd: {cmd}")

            with patch.object(ar.subprocess, "run", side_effect=fake_subprocess_run), \
                    patch.object(ar, "datetime", wraps=datetime) as clock:
                clock.now.return_value = NOW
                # 1. preflight
                buf = io.StringIO()
                with patch.object(sys, "stdout", buf):
                    rc = ar.main([
                        "preflight", *evidence, "--permit-file", str(permit_path),
                        "-f", str(compose_path), "--project-name", "kirastream-isolated",
                        "--env-file", str(env_path), "--docker-context", "isolated-recovery-ctx",
                    ])
                self.assertEqual(rc, 0)
                self.assertTrue(json.loads(buf.getvalue())["ok"])

                # 2. render-check
                buf = io.StringIO()
                with patch.object(sys, "stdout", buf):
                    rc = ar.main([
                        "render-check", "-f", str(compose_path),
                        "--project-name", "kirastream-isolated", "--env-file", str(env_path),
                        "--target-image", IMAGE_NEW,
                    ])
                self.assertEqual(rc, 0)
                self.assertEqual(json.loads(buf.getvalue())["diff"]["changed_paths"], ["services.api.image"])

                # 3. drain-check
                buf = io.StringIO()
                with patch.object(sys, "stdout", buf):
                    rc = ar.main(["drain-check", "--drain-file", str(drain_path)])
                self.assertEqual(rc, 0)

                switch = [
                    "switch", *evidence, "--permit-file", str(permit_path),
                    "-f", str(compose_path), "--project-name", "kirastream-isolated",
                    "--env-file", str(env_path), "--drain-file", str(drain_path),
                    "--backup-dir", str(backup_dir), "--lock-file", str(lock_file),
                    "--docker-context", "isolated-recovery-ctx",
                ]
                for option in ("--drain-file", "--lock-file", "--mutex-file", "--compat-file"):
                    i = switch.index(option)
                    with patch.object(sys, "stderr", io.StringIO()), self.assertRaises(SystemExit):
                        ar.main(switch[:i] + switch[i+2:])
                with patch.object(sys, "stdout", io.StringIO()):
                    lock_file.unlink()
                    self.assertEqual(ar.main(switch), 1)
                    self.assertFalse(lock_file.exists())
                    lock_file.touch()
                    with ar.RecoveryResourceScope(op) as owner:
                        ar._acquire_posix_lock(lock_file, owner)
                        self.assertEqual(ar.main(switch), 1)
                    for change in (dict(freeze_active=False), dict(legacy_bypass_possible=True),
                                   dict(ota_writer_active=True), dict(operation_id="other")):
                        mutex_path.write_text(json.dumps(dict(mutex, **change)))
                        self.assertEqual(ar.main(switch), 1)
                    mutex_path.write_text(json.dumps(mutex))
                    self.assertEqual(state["up_cmds"], [])
                    self.assertEqual(env_path.read_text(), orig_env_content)
                # Internally consistent observations can be obsolete or from the future.
                for timestamp in ("2020-01-01T00:00:00Z", "2026-12-28T12:00:01Z"):
                    stale = make_valid_drain_state(operation_id=op, observed_at=timestamp)
                    stale["watch_party_rooms"][0]["redis_snapshot"]["emptySince"] = timestamp
                    drain_path.write_text(json.dumps(stale))
                    with self.subTest(timestamp=timestamp), patch.object(sys, "stdout", io.StringIO()):
                        self.assertEqual(ar.main(switch), 1)
                        self.assertEqual(env_path.read_text(), orig_env_content)
                        self.assertEqual(state["up_cmds"], [])

                # Elapsed time must consume Redis TTL even without an observation timestamp.
                recheck = ar._recheck_before_write

                def advance_clock(*args):
                    clock.now.return_value = NOW + timedelta(seconds=10)
                    return recheck(*args)

                for timestamped in (False, True):
                    drain = make_valid_drain_state(operation_id=op)
                    if not timestamped:
                        del drain["observed_at"]
                    drain["watch_party_rooms"][0]["remaining_ttl_sec"] = 125
                    drain_path.write_text(json.dumps(drain))
                    buf = io.StringIO()
                    with patch.object(ar, "_recheck_before_write", side_effect=advance_clock), \
                            patch.object(sys, "stdout", buf):
                        self.assertEqual(ar.main(switch), 1)
                    self.assertEqual(json.loads(buf.getvalue())["code"], "WATCH_PARTY_TTL_INSUFFICIENT")
                    self.assertEqual(env_path.read_text(), orig_env_content)
                    self.assertEqual(state["up_cmds"], [])
                    clock.now.return_value = NOW
                drain_path.write_text(json.dumps(make_valid_drain_state(operation_id=op)))

                # Recheck material types even when Python would compare 0 and False equal.
                def change_type(*args):
                    changed = make_valid_drain_state(operation_id=op)
                    changed["watch_party_rooms"][0]["active_connections"] = False
                    drain_path.write_text(json.dumps(changed))
                    return recheck(*args)

                buf = io.StringIO()
                with patch.object(ar, "_recheck_before_write", side_effect=change_type), patch.object(sys, "stdout", buf):
                    self.assertEqual(ar.main(switch), 1)
                self.assertEqual(json.loads(buf.getvalue())["code"], "OPERATION_DRIFT")
                self.assertEqual(env_path.read_text(), orig_env_content)
                self.assertEqual(state["up_cmds"], [])
                drain_path.write_text(json.dumps(make_valid_drain_state(operation_id=op)))

                # A valid pre-write sample can expire after persisting the selector.
                write_env = ar.update_persistent_image_env

                def expire_after_write(*args, **kwargs):
                    receipt = write_env(*args, **kwargs)
                    clock.now.return_value = NOW + timedelta(seconds=121)
                    return receipt

                expiring_switch = switch.copy()
                expiring_switch[switch.index("--backup-dir") + 1] = str(td / "expiry-backup")
                buf = io.StringIO()
                with patch.object(ar, "update_persistent_image_env", side_effect=expire_after_write), \
                        patch.object(sys, "stdout", buf):
                    self.assertEqual(ar.main(expiring_switch), 1)
                self.assertEqual(json.loads(buf.getvalue())["code"], "WATCH_PARTY_TTL_INSUFFICIENT")
                self.assertEqual(state["up_cmds"], [])
                self.assertIn(IMAGE_NEW, env_path.read_text())
                clock.now.return_value = NOW
                env_path.write_text(orig_env_content)

                # Revoke permission between writing the durable selector and restarting.

                def revoke_after_write(*args, **kwargs):
                    receipt = write_env(*args, **kwargs)
                    permit_path.write_text(json.dumps(dict(permit, revoked=True)))
                    return receipt

                with patch.object(ar, "update_persistent_image_env", side_effect=revoke_after_write), \
                        patch.object(sys, "stdout", io.StringIO()):
                    self.assertEqual(ar.main(switch), 1)
                self.assertEqual(state["up_cmds"], [])
                self.assertIn(IMAGE_NEW, env_path.read_text())
                # Start a separate clean fixture for the successful path.
                env_path.write_text(orig_env_content)
                permit_path.write_text(json.dumps(permit))
                switch[switch.index("--backup-dir") + 1] = str(td / "second-backup")
                buf = io.StringIO()
                with patch.object(sys, "stdout", buf):
                    rc = ar.main(switch)
                self.assertEqual(rc, 0)
                sw_res = json.loads(buf.getvalue())
                self.assertTrue(sw_res["ok"])
                self.assertIn("--no-build", sw_res["command"])
                self.assertIn("--pull", sw_res["command"])
                self.assertIn("never", sw_res["command"])
                self.assertIn("--no-deps", sw_res["command"])
                self.assertIn(IMAGE_NEW, env_path.read_text(encoding="utf-8"))

                # 5. verify against live local HTTP server!
                # Align expected mounts/volumes with fake inspect structure
                expected_for_cli = copy.deepcopy(expected)
                expected_for_cli["baseline_mounts"] = {
                    "api": [{"Type": "volume", "Name": "kirastream_api_data", "Source": None, "Destination": "/data", "RW": True}],
                    "postgres": [{"Type": "volume", "Name": "kirastream_pg_data", "Source": None, "Destination": "/var/lib/postgresql/data", "RW": True}],
                    "redis": [],
                }
                expected_for_cli["baseline_volumes"] = {
                    "api": ["kirastream_api_data"],
                    "postgres": ["kirastream_pg_data"],
                    "redis": [],
                }
                expected_path.write_text(json.dumps(expected_for_cli), encoding="utf-8")

                buf = io.StringIO()
                with patch.dict(os.environ, {"KIRASTREAM_ADMIN_TOKEN": admin_secret}), patch.object(sys, "stdout", buf):
                    rc = ar.main([
                        "verify", "-f", str(compose_path),
                        "--project-name", "kirastream-isolated", "--env-file", str(env_path),
                        "--expected-file", str(expected_path),
                        "--base-url", f"http://127.0.0.1:{port}",
                        "--redis-hit-verified",
                    ])
                self.assertEqual(rc, 0)
                self.assertTrue(json.loads(buf.getvalue())["ok"])

                # 6. rollback (safe path restores .env and runs up -d --no-build --pull never --no-deps api)
                rb_state = {
                    "operation_id": "op-rec-001",
                    "failure_confirmed": True,
                    "permit_valid": True,
                    "allowed_rollback": True,
                    "lock_held_by_this_op": True,
                    "current_instance_present": True,
                    "current_instance_owned_by_this_op": True,
                    "current_config_owned_by_this_op": True,
                    "external_takeover": False,
                    "newer_deployment_completed": False,
                    "new_writes_after_reopen": False,
                    "original_image_still_compatible": True,
                    "rollback_attempts": 0,
                    "previous_rollback_failed": False,
                    "allow_data_volume_restore": False,
                    "expected_current_env_sha256": sw_res["env_update"]["updated_sha256"],
                    "expected_original_env_sha256": sw_res["env_update"]["original_sha256"],
                }
                rb_state_path = td / "rb_state.json"
                rb_state.update(switched_container_id=CONTAINER_OLD,
                                switched_config_fingerprint=ar.compute_config_fingerprint(
                                    new_cfg, {".env": ar.sha256_file(env_path)}))
                rollback = [
                    "rollback", *evidence, "--permit-file", str(permit_path),
                    "--docker-context", "isolated-recovery-ctx", "--drain-file", str(drain_path),
                    "--state-file", str(rb_state_path), "-f", str(compose_path),
                    "--project-name", "kirastream-isolated", "--env-file", str(env_path),
                    "--backup-file", sw_res["env_update"]["backup_path"],
                    "--lock-file", str(lock_file),
                ]
                rb_state_path.write_text(json.dumps(rb_state))
                with patch.object(sys, "stdout", io.StringIO()):
                    self.assertEqual(ar.main(rollback), 1)
                    self.assertEqual(len(state["up_cmds"]), 1)
                    self.assertIn(IMAGE_NEW, env_path.read_text())
                rb_state["switched_container_id"] = CONTAINER_NEW
                switched_contents = env_path.read_bytes()
                rb_state_path.write_text(json.dumps(dict(rb_state, rollback_attempts=False)))
                with patch.object(sys, "stdout", io.StringIO()):
                    self.assertNotEqual(ar.main(rollback), 0)
                self.assertEqual(env_path.read_bytes(), switched_contents)
                self.assertEqual(len(state["up_cmds"]), 1)
                rb_state_path.write_text(json.dumps(rb_state))
                clock.now.return_value = NOW + timedelta(minutes=6)
                with patch.object(sys, "stdout", io.StringIO()):
                    self.assertEqual(ar.main(rollback), 1)
                self.assertEqual(env_path.read_bytes(), switched_contents)
                self.assertEqual(len(state["up_cmds"]), 1)
                clock.now.return_value = NOW

                # Tamper independently before restoring the selector and before restarting.
                for phase in (1, 2):
                    calls = []

                    def change_rollback(*args):
                        recheck(*args)
                        calls.append(True)
                        if len(calls) == phase:
                            rb_state_path.write_text(json.dumps(dict(
                                rb_state, failure_confirmed=1, external_takeover=0, rollback_attempts=False)))

                    rb_state_path.write_text(json.dumps(rb_state))
                    buf = io.StringIO()
                    with patch.object(ar, "_recheck_before_write", side_effect=change_rollback), \
                            patch.object(sys, "stdout", buf):
                        self.assertEqual(ar.main(rollback), 1)
                    self.assertEqual(json.loads(buf.getvalue())["code"], "OPERATION_DRIFT")
                    self.assertEqual(len(state["up_cmds"]), 1)
                    self.assertEqual(env_path.read_bytes(), switched_contents if phase == 1 else orig_env_content.encode())
                    env_path.write_bytes(switched_contents)
                rb_state_path.write_text(json.dumps(rb_state))
                with patch.object(sys, "stdout", io.StringIO()):
                    rc = ar.main(rollback)
                self.assertEqual(rc, 0)
                self.assertEqual(env_path.read_text(encoding="utf-8"), orig_env_content)


if __name__ == "__main__":
    unittest.main()
