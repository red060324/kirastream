"""Controlled API single-service recovery verifier and execution engine.

Supports offline deterministic unit/state-machine verification and real isolated
Docker Compose host execution via CLI subcommands. Uses Python standard library
only and redacts sensitive fields from logs and error diagnostics.
"""
from __future__ import annotations

import argparse
from contextlib import closing
import copy
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from typing import Any, Callable, Dict, List, Optional, Sequence, Set, Tuple
from urllib.error import HTTPError, URLError
from urllib.request import HTTPRedirectHandler, ProxyHandler, Request, build_opener

import ota as ota_protocol
import ota_store

CATEGORY_MATERIAL = "material"
CATEGORY_PERMISSION = "permission"
CATEGORY_CONFLICT = "conflict"
CATEGORY_DEPENDENCY = "dependency"
CATEGORY_UNKNOWN = "unknown"

VALID_CATEGORIES = frozenset({
    CATEGORY_MATERIAL,
    CATEGORY_PERMISSION,
    CATEGORY_CONFLICT,
    CATEGORY_DEPENDENCY,
    CATEGORY_UNKNOWN,
})

PERMIT_TYPE_API_RECOVERY = "api_service_recovery"
REQUIRED_SERVICE = "api"
DIGEST_RE = re.compile(r"^sha256:[a-f0-9]{64}$")
HEX64_RE = re.compile(r"^[a-f0-9]{64}$")
HEX40_RE = re.compile(r"^[a-f0-9]{40}$")
CONTAINER_ID_RE = re.compile(r"^[a-f0-9]{12,64}$")
PLATFORM_RE = re.compile(r"^[a-z0-9_-]+/[a-z0-9_-]+(?:/[a-z0-9_-]+)?$")
PORT_HOST_RE = re.compile(r"^[a-zA-Z0-9._-]+(?::[0-9]{1,5})?$")
REPO_SEGMENT_RE = re.compile(r"^[a-zA-Z0-9._-]+$")
SEMVER_RE = re.compile(r"^(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)$")

SENSITIVE_KEY_RE = re.compile(
    r"(password|passwd|secret|token|api[_-]?key|private[_-]?key|ssh[_-]?key|"
    r"database_url|redis_url|dsn|authorization|cookie|credential|raw_env)",
    re.IGNORECASE,
)

FORBIDDEN_FALLBACK_LOG_MARKERS = (
    "falling back to memory store",
    "falling back to local cache",
    "falling back to memory index",
    "pgvector schema init failed",
    "pgvector local sync failed",
)

VECTOR_READY_LOG_RE = re.compile(r"\[kirastream-api\] Vector index ready \(mode=([^\s)]+)")

REQUIRED_CONNECTED_LOG_MARKERS = (
    "[kirastream-api] PostgreSQL connected cleanly",
    "[kirastream-api] Redis connected cleanly",
)

IRREVERSIBLE_DDL_RE = re.compile(
    r"\b(?:DROP\s+(?:TABLE|COLUMN|INDEX|EXTENSION|SCHEMA)|TRUNCATE\s+TABLE|"
    r"ALTER\s+TABLE\s+\S+\s+(?:DROP\s+COLUMN|ALTER\s+COLUMN\s+\S+\s+(?:SET\s+DATA\s+)?TYPE))\b",
    re.IGNORECASE,
)

DANMAKU_PERSISTENT_FIELDS = (
    "episode_id",
    "time_ms",
    "mode",
    "color",
    "sender_name",
    "is_spoiler",
)

SNAPSHOT_FILENAMES = ("danmakus.json", "sync.json")


def redact_value(value: Any, key_hint: str = "") -> Any:
    """Recursively redact sensitive fields before logging or returning diagnostics."""
    if key_hint and SENSITIVE_KEY_RE.search(key_hint):
        return "<REDACTED>"
    if isinstance(value, dict):
        return {str(k): redact_value(v, str(k)) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [redact_value(item) for item in value]
    if isinstance(value, str):
        if "postgres://" in value or "postgresql://" in value or "redis://" in value:
            return "<REDACTED_URI>"
        return value
    return value


class RecoveryError(Exception):
    """Structured error categorized into material/permission/conflict/dependency/unknown."""

    def __init__(
        self,
        category: str,
        code: str,
        message: str,
        details: Optional[Dict[str, Any]] = None,
    ) -> None:
        if category not in VALID_CATEGORIES:
            raise ValueError(f"unsupported error category: {category}")
        self.category = category
        self.code = code
        self.message = message
        self.details = redact_value(details or {})
        super().__init__(f"[{category}:{code}] {message}")

    def to_dict(self) -> Dict[str, Any]:
        return {
            "ok": False,
            "category": self.category,
            "code": self.code,
            "message": self.message,
            "details": self.details,
        }


def _require(
    condition: bool,
    category: str,
    code: str,
    message: str,
    details: Optional[Dict[str, Any]] = None,
) -> None:
    if not condition:
        raise RecoveryError(category, code, message, details)


def _parse_iso8601(raw: Any, field: str) -> datetime:
    _require(
        isinstance(raw, str) and bool(raw.strip()),
        CATEGORY_MATERIAL,
        "INVALID_TIMESTAMP",
        f"missing or invalid ISO-8601 timestamp for {field}",
        {"field": field},
    )
    text = raw.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(text)
    except ValueError as exc:
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "INVALID_TIMESTAMP",
            f"unparseable timestamp for {field}",
            {"field": field},
        ) from exc
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


def _semver_tuple(raw: Any, field: str) -> Tuple[int, int, int]:
    _require(
        isinstance(raw, str) and bool(SEMVER_RE.fullmatch(raw.strip())),
        CATEGORY_MATERIAL,
        "INVALID_VERSION",
        f"invalid semantic version in {field}",
        {"field": field},
    )
    parts = raw.strip().split(".")
    return (int(parts[0]), int(parts[1]), int(parts[2]))


def parse_immutable_image_ref(ref: Any, field: str = "image_ref") -> Tuple[str, str]:
    """Validate and split an immutable `<repo>@sha256:<64hex>` image reference.

    Rejects floating tags (e.g. `:latest`, `:v1`), tag+digest ambiguity, whitespace,
    and malformed digests. Registry host ports (`host:5000/ns/img@sha256:...`) are allowed.
    """
    _require(
        isinstance(ref, str) and bool(ref) and ref == ref.strip() and not any(ch.isspace() for ch in ref),
        CATEGORY_MATERIAL,
        "INVALID_IMAGE_REF",
        f"{field} must be a non-empty immutable image reference without whitespace",
        {"field": field},
    )
    if "@" not in ref:
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "FLOATING_TAG_FORBIDDEN",
            f"{field} must pin an immutable @sha256 digest; floating tags are forbidden",
            {"field": field},
        )
    parts = ref.split("@")
    _require(
        len(parts) == 2,
        CATEGORY_MATERIAL,
        "INVALID_IMAGE_REF",
        f"{field} contains multiple '@' separators",
        {"field": field},
    )
    repo, digest = parts
    _require(
        bool(repo) and bool(DIGEST_RE.fullmatch(digest)),
        CATEGORY_MATERIAL,
        "INVALID_IMAGE_DIGEST",
        f"{field} digest must match sha256:<64 lowercase hex>",
        {"field": field},
    )
    segments = repo.split("/")
    _require(
        all(bool(seg) for seg in segments),
        CATEGORY_MATERIAL,
        "INVALID_IMAGE_REPO",
        f"{field} repository path contains empty segment",
        {"field": field},
    )
    if len(segments) == 1:
        _require(
            ":" not in segments[0] and bool(REPO_SEGMENT_RE.fullmatch(segments[0])),
            CATEGORY_MATERIAL,
            "FLOATING_TAG_FORBIDDEN",
            f"{field} must not include a mutable tag before @sha256",
            {"field": field},
        )
    else:
        _require(
            bool(PORT_HOST_RE.fullmatch(segments[0])),
            CATEGORY_MATERIAL,
            "INVALID_IMAGE_REPO",
            f"{field} has invalid registry/namespace prefix",
            {"field": field},
        )
        for seg in segments[1:]:
            _require(
                ":" not in seg and bool(REPO_SEGMENT_RE.fullmatch(seg)),
                CATEGORY_MATERIAL,
                "FLOATING_TAG_FORBIDDEN",
                f"{field} must not carry a tag in repository path",
                {"field": field},
            )
    return repo, digest


def validate_local_image_id(image_id: Any, field: str = "local_image_id") -> str:
    """Validate Docker local image ID (`sha256:<64 lowercase hex>`)."""
    _require(
        isinstance(image_id, str) and bool(DIGEST_RE.fullmatch(image_id)),
        CATEGORY_MATERIAL,
        "INVALID_LOCAL_IMAGE_ID",
        f"{field} must match sha256:<64 lowercase hex>",
        {"field": field},
    )
    return image_id


def _validate_fingerprint(value: Any, field: str) -> str:
    _require(
        isinstance(value, str) and (bool(DIGEST_RE.fullmatch(value)) or bool(HEX64_RE.fullmatch(value))),
        CATEGORY_MATERIAL,
        "INVALID_FINGERPRINT",
        f"{field} must be a SHA-256 hex digest",
        {"field": field},
    )
    return value


def sha256_bytes(data: bytes) -> str:
    return "sha256:" + hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return "sha256:" + h.hexdigest()


def compute_config_fingerprint(
    rendered_config: Dict[str, Any],
    env_file_hashes: Optional[Dict[str, str]] = None,
) -> str:
    """Compute a deterministic SHA-256 fingerprint over rendered Compose config and env file digests."""
    payload = {
        "rendered_compose": rendered_config,
        "env_file_hashes": env_file_hashes or {},
    }
    raw = json.dumps(payload, sort_keys=True, separators=(",", ":")).encode("utf-8")
    return sha256_bytes(raw)


# ---------------------------------------------------------------------------
# 1. Independent Recovery Authorization & Target Host / Instance Binding
# ---------------------------------------------------------------------------


def validate_recovery_permit(
    permit: Dict[str, Any],
    *,
    now: Optional[datetime] = None,
    revoked_operation_ids: Optional[Set[str]] = None,
    stopped_shas: Optional[Set[str]] = None,
    replaced_shas: Optional[Dict[str, str]] = None,
    expected_repository: Optional[str] = None,
    recovery_disabled: bool = False,
) -> Dict[str, Any]:
    """Validate an independent API single-service recovery authorization permit."""
    _require(
        not recovery_disabled,
        CATEGORY_PERMISSION,
        "RECOVERY_DISABLED",
        "API single-service recovery is disabled; read-only status queries remain available",
    )
    _require(
        isinstance(permit, dict),
        CATEGORY_MATERIAL,
        "INVALID_PERMIT",
        "recovery permit must be a JSON object",
    )

    permit_type = permit.get("permit_type")
    if permit_type != PERMIT_TYPE_API_RECOVERY:
        raise RecoveryError(
            CATEGORY_PERMISSION,
            "REGULAR_DEPLOY_PERMIT_FORBIDDEN",
            "regular deploy or non-recovery permit cannot substitute for an independent API recovery permit",
            {"permit_type": str(permit_type)},
        )

    _require(
        permit.get("secret_scope") != "repo" and not permit.get("repo_only_secret_fallback", False),
        CATEGORY_PERMISSION,
        "REPO_SECRET_FALLBACK_FORBIDDEN",
        "repo-only secret fallback is forbidden; recovery requires dedicated protected authorization",
    )

    if permit.get("targeting_mode") in ("host_alias", "container_name", "alias_only", "name_only"):
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "UNSAFE_TARGETING_MODE",
            "host-alias-only or container-name-only targeting is forbidden; bind immutable host_id and container_id",
            {"targeting_mode": str(permit.get("targeting_mode"))},
        )

    _require(
        permit.get("service") == REQUIRED_SERVICE,
        CATEGORY_PERMISSION,
        "INVALID_TARGET_SERVICE",
        "single-service recovery permit must strictly target service 'api'",
        {"service": str(permit.get("service"))},
    )

    for key in ("host_id", "docker_context", "compose_project", "origin_task", "operation_id"):
        val = permit.get(key)
        _require(
            isinstance(val, str) and bool(val.strip()),
            CATEGORY_MATERIAL,
            "MISSING_PERMIT_FIELD",
            f"recovery permit missing required binding field '{key}'",
            {"field": key},
        )

    origin_sha = permit.get("origin_sha")
    _require(
        isinstance(origin_sha, str) and bool(HEX40_RE.fullmatch(origin_sha)),
        CATEGORY_MATERIAL,
        "INVALID_ORIGIN_SHA",
        "origin_sha must be a 40-char lowercase Git commit SHA",
    )

    origin_attempt = permit.get("origin_attempt")
    _require(
        (isinstance(origin_attempt, int) and not isinstance(origin_attempt, bool) and origin_attempt > 0)
        or (isinstance(origin_attempt, str) and bool(origin_attempt.strip())),
        CATEGORY_MATERIAL,
        "INVALID_ORIGIN_ATTEMPT",
        "origin_attempt must be a non-empty identifier or positive integer",
    )

    if expected_repository is not None:
        permit_repo = permit.get("repository")
        _require(
            permit_repo == expected_repository,
            CATEGORY_PERMISSION,
            "REPOSITORY_MISMATCH",
            "permit repository does not match expected trusted repository",
            {"expected": expected_repository, "actual": str(permit_repo)},
        )

    container_id = permit.get("current_container_id")
    _require(
        isinstance(container_id, str) and bool(CONTAINER_ID_RE.fullmatch(container_id)),
        CATEGORY_MATERIAL,
        "INVALID_CONTAINER_ID",
        "current_container_id must be a concrete Docker container hex ID, not a container name",
    )

    current_repo, current_digest = parse_immutable_image_ref(
        permit.get("current_image_ref"), "current_image_ref"
    )
    target_repo, target_digest = parse_immutable_image_ref(
        permit.get("target_image_ref"), "target_image_ref"
    )
    current_local_id = validate_local_image_id(
        permit.get("current_local_image_id"), "current_local_image_id"
    )
    target_local_id = validate_local_image_id(
        permit.get("target_local_image_id"), "target_local_image_id"
    )

    target_platform = permit.get("target_platform", "")
    _require(
        isinstance(target_platform, str) and bool(PLATFORM_RE.fullmatch(target_platform)),
        CATEGORY_MATERIAL,
        "INVALID_PLATFORM",
        "target_platform must be a valid OCI platform such as linux/amd64",
    )

    config_fp = _validate_fingerprint(permit.get("config_fingerprint"), "config_fingerprint")

    data_scope = permit.get("data_scope")
    _require(
        isinstance(data_scope, dict) and bool(data_scope),
        CATEGORY_MATERIAL,
        "INVALID_DATA_SCOPE",
        "data_scope must explicitly declare acceptable data boundaries",
    )
    _require(
        not data_scope.get("allow_db_rollback", False),
        CATEGORY_PERMISSION,
        "DB_ROLLBACK_OUT_OF_SCOPE",
        "database rollback is out of scope for API single-service recovery",
    )
    _require(
        not data_scope.get("allow_schema_migration", False),
        CATEGORY_PERMISSION,
        "MIGRATION_OUT_OF_SCOPE",
        "schema migration is forbidden during API single-service recovery",
    )
    _require(
        not data_scope.get("allow_cache_flush", False),
        CATEGORY_PERMISSION,
        "CACHE_FLUSH_OUT_OF_SCOPE",
        "cache flush is forbidden during API single-service recovery",
    )

    allowed_rollback = permit.get("allowed_rollback")
    _require(
        isinstance(allowed_rollback, bool),
        CATEGORY_MATERIAL,
        "INVALID_ALLOWED_ROLLBACK",
        "allowed_rollback must be an explicit boolean",
    )

    op_id = permit["operation_id"]
    if permit.get("revoked", False) or (revoked_operation_ids and op_id in revoked_operation_ids):
        raise RecoveryError(
            CATEGORY_PERMISSION,
            "PERMIT_REVOKED",
            "recovery permit has been revoked",
            {"operation_id": op_id},
        )

    if stopped_shas and origin_sha in stopped_shas:
        raise RecoveryError(
            CATEGORY_PERMISSION,
            "ORIGIN_DELIVERY_STOPPED",
            "origin commit is marked stopped; recovery authorization denied",
            {"origin_sha": origin_sha},
        )

    if replaced_shas and origin_sha in replaced_shas:
        raise RecoveryError(
            CATEGORY_CONFLICT,
            "ORIGIN_DELIVERY_REPLACED",
            "origin commit has been superseded by a replacement task",
            {"origin_sha": origin_sha, "replacement": replaced_shas[origin_sha]},
        )

    check_now = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
    valid_until = _parse_iso8601(permit.get("valid_until"), "valid_until")
    if "valid_from" in permit and permit["valid_from"] is not None:
        valid_from = _parse_iso8601(permit["valid_from"], "valid_from")
        _require(
            valid_from <= valid_until,
            CATEGORY_MATERIAL,
            "INVALID_VALIDITY_WINDOW",
            "permit valid_from must be <= valid_until",
        )
        _require(
            check_now >= valid_from,
            CATEGORY_PERMISSION,
            "PERMIT_NOT_YET_VALID",
            "recovery permit validity window has not started",
            {"operation_id": op_id},
        )
    _require(
        check_now <= valid_until,
        CATEGORY_PERMISSION,
        "PERMIT_EXPIRED",
        "recovery permit has expired",
        {"operation_id": op_id},
    )

    return {
        "ok": True,
        "operation_id": op_id,
        "service": REQUIRED_SERVICE,
        "host_id": permit["host_id"],
        "docker_context": permit["docker_context"],
        "compose_project": permit["compose_project"],
        "current_container_id": container_id,
        "current_repo": current_repo,
        "current_digest": current_digest,
        "current_local_image_id": current_local_id,
        "target_repo": target_repo,
        "target_digest": target_digest,
        "target_local_image_id": target_local_id,
        "target_platform": target_platform,
        "config_fingerprint": config_fp,
        "allowed_rollback": allowed_rollback,
        "origin_task": permit["origin_task"],
        "origin_sha": origin_sha,
        "origin_attempt": str(origin_attempt),
    }


def verify_target_host_and_instance(
    permit: Dict[str, Any],
    observed_host: Dict[str, Any],
) -> Dict[str, Any]:
    """Verify live host identity, single api instance uniqueness, original config, and pre-pulled images."""
    _require(
        isinstance(observed_host, dict),
        CATEGORY_MATERIAL,
        "INVALID_HOST_OBSERVATION",
        "observed host state must be a JSON object",
    )

    if observed_host.get("targeting_mode") in ("host_alias", "container_name", "alias_only", "name_only"):
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "UNSAFE_TARGETING_MODE",
            "refusing to target host by alias or container name only",
        )

    _require(
        observed_host.get("host_id") == permit["host_id"],
        CATEGORY_CONFLICT,
        "HOST_IDENTITY_MISMATCH",
        "observed host_id does not match recovery permit",
        {"expected": permit["host_id"], "actual": observed_host.get("host_id")},
    )
    _require(
        observed_host.get("docker_context") == permit["docker_context"],
        CATEGORY_MATERIAL,
        "DOCKER_CONTEXT_MISMATCH",
        "observed docker_context does not match recovery permit",
        {"expected": permit["docker_context"], "actual": observed_host.get("docker_context")},
    )
    _require(
        observed_host.get("compose_project") == permit["compose_project"],
        CATEGORY_MATERIAL,
        "COMPOSE_PROJECT_MISMATCH",
        "observed compose_project does not match recovery permit",
        {"expected": permit["compose_project"], "actual": observed_host.get("compose_project")},
    )

    expected_operator = permit.get("operator_principal")
    if expected_operator:
        _require(
            observed_host.get("operator_principal") == expected_operator,
            CATEGORY_PERMISSION,
            "OPERATOR_PRINCIPAL_MISMATCH",
            "observed operator principal does not match recovery permit",
        )

    services = observed_host.get("services")
    _require(
        isinstance(services, list) and REQUIRED_SERVICE in services,
        CATEGORY_MATERIAL,
        "API_SERVICE_MISSING",
        "designated 'api' service is missing from observed Compose service list",
    )

    api_containers = observed_host.get("api_containers")
    _require(
        isinstance(api_containers, list) and len(api_containers) == 1,
        CATEGORY_CONFLICT,
        "API_INSTANCE_NOT_UNIQUE",
        "expected exactly one running 'api' container instance",
        {"count": len(api_containers) if isinstance(api_containers, list) else -1},
    )

    api_inst = api_containers[0]
    _require(
        isinstance(api_inst, dict) and api_inst.get("container_id") == permit["current_container_id"],
        CATEGORY_CONFLICT,
        "CURRENT_CONTAINER_MISMATCH",
        "running api container_id has drifted from recovery permit",
        {
            "expected": permit["current_container_id"],
            "actual": api_inst.get("container_id") if isinstance(api_inst, dict) else None,
        },
    )
    _require(
        api_inst.get("image_id") == permit["current_local_image_id"],
        CATEGORY_CONFLICT,
        "CURRENT_IMAGE_ID_MISMATCH",
        "running api container .Image does not match permitted current_local_image_id",
        {
            "expected": permit["current_local_image_id"],
            "actual": api_inst.get("image_id"),
        },
    )

    _require(
        bool(observed_host.get("original_config_present", False)),
        CATEGORY_MATERIAL,
        "MISSING_ORIGINAL_CONFIG",
        "original Compose/.env configuration files are missing or unreadable",
    )
    _require(
        observed_host.get("config_fingerprint") == permit["config_fingerprint"],
        CATEGORY_CONFLICT,
        "CONFIG_FINGERPRINT_DRIFT",
        "effective host configuration fingerprint does not match recovery permit",
        {
            "expected": permit["config_fingerprint"],
            "actual": observed_host.get("config_fingerprint"),
        },
    )

    prepulled = observed_host.get("prepulled_images")
    _require(
        isinstance(prepulled, dict),
        CATEGORY_MATERIAL,
        "MISSING_PREPULLED_IMAGES",
        "pre-pulled immutable image inventory is missing",
    )
    for label, ref_key, local_key in (
        ("current", "current_image_ref", "current_local_image_id"),
        ("target", "target_image_ref", "target_local_image_id"),
    ):
        expected_ref = permit[ref_key]
        expected_repo, expected_digest = parse_immutable_image_ref(expected_ref, ref_key)
        expected_local = permit[local_key]
        img = prepulled.get(expected_ref)
        _require(
            isinstance(img, dict) and bool(img.get("present", False)),
            CATEGORY_MATERIAL,
            "PREPULLED_IMAGE_MISSING",
            f"{label} immutable image is not pre-pulled locally; pull/build fallback is forbidden",
            {"role": label},
        )
        _require(
            img.get("local_image_id") == expected_local,
            CATEGORY_MATERIAL,
            "LOCAL_IMAGE_ID_MISMATCH",
            f"{label} local image ID does not match permit",
            {"role": label, "expected": expected_local, "actual": img.get("local_image_id")},
        )
        _require(
            img.get("platform") == permit["target_platform"],
            CATEGORY_MATERIAL,
            "PLATFORM_MISMATCH",
            f"{label} image platform does not match target_platform",
            {"role": label, "expected": permit["target_platform"], "actual": img.get("platform")},
        )
        repo_digests = img.get("repo_digests") or []
        expected_repo_digest = f"{expected_repo}@{expected_digest}"
        _require(
            expected_repo_digest in repo_digests,
            CATEGORY_MATERIAL,
            "REPO_DIGEST_MISMATCH",
            f"{label} image manifest repo digest not verified locally",
            {"role": label},
        )

    return {
        "ok": True,
        "host_id": observed_host["host_id"],
        "api_container_id": api_inst["container_id"],
        "api_image_id": api_inst["image_id"],
        "config_fingerprint": observed_host["config_fingerprint"],
        "baseline_other_containers": copy.deepcopy(observed_host.get("other_containers", {})),
        "baseline_volumes": copy.deepcopy(observed_host.get("volumes", {})),
        "baseline_mounts": copy.deepcopy(observed_host.get("mounts", {})),
        "baseline_networks": copy.deepcopy(observed_host.get("networks", {})),
    }


# ---------------------------------------------------------------------------
# 2. Compatibility, Startup Side-Effect, Fallback Snapshot, OTA & Mutex Audit
# ---------------------------------------------------------------------------


def _ota_identity(value):
    try:
        return ota_store.identity(value)
    except ValueError as exc:
        raise RecoveryError(CATEGORY_MATERIAL, "INVALID_OTA_IDENTITY", "invalid OTA identity") from exc


def _stable_ota_state(state):
    _require(isinstance(state, dict) and set(state) == {"confirmed", "format", "pending"}
             and type(state["format"]) is int and state["format"] == 1 and state["pending"] is None,
             CATEGORY_CONFLICT, "OTA_CHANGED", "invalid or pending OTA state")
    return _ota_identity(state["confirmed"])


def _confirmed_ota(ota):
    key = _ota_identity(ota.get("confirmed_ota"))
    _require(type(ota.get("confirmed_generation")) is int
             and key["generation"] == ota["confirmed_generation"]
             and key["version"] == ota.get("candidate_latest_version"),
             CATEGORY_CONFLICT, "OTA_CHANGED", "OTA audit generation or version mismatch")
    if "state_record" in ota:
        _require(_stable_ota_state(ota["state_record"]) == key,
                 CATEGORY_CONFLICT, "OTA_CHANGED", "OTA audit state mismatch")
    if "active_snapshot" in ota:
        _require(_ota_identity(ota["active_snapshot"]) == key,
                 CATEGORY_CONFLICT, "OTA_CHANGED", "OTA audit pointer mismatch")
    return key


def audit_compatibility_and_snapshots(audit_input: Dict[str, Any]) -> Dict[str, Any]:
    """Audit schema/pgvector/seed reversibility, fallback snapshots, OTA mode, and queue state."""
    _require(
        isinstance(audit_input, dict),
        CATEGORY_MATERIAL,
        "INVALID_AUDIT_INPUT",
        "compatibility audit input must be a JSON object",
    )

    # 2.1 Isolated rehearsal & schema/pgvector/seed reversibility
    rehearsal = audit_input.get("rehearsal")
    _require(
        isinstance(rehearsal, dict) and rehearsal.get("isolated_from_production") is True,
        CATEGORY_MATERIAL,
        "ISOLATED_REHEARSAL_REQUIRED",
        "isolated non-production rehearsal evidence is required before touching target",
    )
    _require(
        rehearsal.get("target_run_passed") is True,
        CATEGORY_MATERIAL,
        "TARGET_REHEARSAL_FAILED",
        "candidate image failed isolated rehearsal; refusing live switch",
    )
    _require(
        rehearsal.get("original_after_target_passed") is True
        and rehearsal.get("original_can_read_current_data") is True,
        CATEGORY_MATERIAL,
        "IRREVERSIBLE_COMPATIBILITY",
        "original image cannot safely read post-candidate data; switch blocked, use forward-fix",
    )

    schema = audit_input.get("schema", {})
    _require(isinstance(schema, dict), CATEGORY_MATERIAL, "INVALID_SCHEMA_AUDIT", "schema audit missing")
    _require(
        not schema.get("requires_migration", False),
        CATEGORY_MATERIAL,
        "MIGRATION_REQUIRED",
        "candidate requires database migration; single-service recovery does not run migrations",
    )
    _require(
        not schema.get("irreversible_ddl_detected", False),
        CATEGORY_MATERIAL,
        "IRREVERSIBLE_DDL",
        "irreversible DDL detected in startup or migration audit",
        {"statements_count": len(schema.get("startup_sql", []))},
    )
    for sql in schema.get("startup_sql", []):
        if isinstance(sql, str) and IRREVERSIBLE_DDL_RE.search(sql):
            raise RecoveryError(
                CATEGORY_MATERIAL,
                "IRREVERSIBLE_DDL",
                "destructive/irreversible DDL found in audited startup SQL",
            )

    _require(
        schema.get("pgvector_extension_present") is True,
        CATEGORY_DEPENDENCY,
        "PGVECTOR_EXTENSION_MISSING",
        "pgvector extension is missing in isolated/target database audit",
    )
    _require(
        schema.get("pgvector_index_present") is True,
        CATEGORY_DEPENDENCY,
        "PGVECTOR_INDEX_MISSING",
        "anime_embeddings HNSW index is missing or invalid",
    )
    _require(
        schema.get("vector_dimension_compatible") is True,
        CATEGORY_MATERIAL,
        "VECTOR_DIMENSION_INCOMPATIBLE",
        "embedding vector dimensions are incompatible between candidate and current store",
    )
    _require(
        not schema.get("seed_corpus_unapproved_change", False)
        and not schema.get("sync_corpus_unapproved_rewrite", False),
        CATEGORY_MATERIAL,
        "SEED_CORPUS_UNAPPROVED_CHANGE",
        "SyncCorpus or seed corpus introduced unapproved vector rewrites",
    )

    # 2.2 Fallback snapshot files (/data/danmakus.json, /data/sync.json)
    snapshots = audit_input.get("fallback_snapshots")
    _require(
        isinstance(snapshots, dict),
        CATEGORY_MATERIAL,
        "SNAPSHOT_AUDIT_MISSING",
        "fallback snapshot audit for danmakus.json and sync.json is required",
    )
    snapshot_summary: Dict[str, Any] = {}
    for filename in SNAPSHOT_FILENAMES:
        entry = snapshots.get(filename)
        _require(
            isinstance(entry, dict),
            CATEGORY_MATERIAL,
            "SNAPSHOT_ENTRY_MISSING",
            f"missing fallback snapshot audit record for /data/{filename}",
            {"file": filename},
        )
        # The recovery permit never authorizes fallback writes, even of identical bytes.
        _require(type(entry.get("rewrite_events")) is int and entry["rewrite_events"] == 0
                 and entry.get("inode_changed") is False
                 and entry.get("unapproved_rewrite_detected") is False,
                 CATEGORY_CONFLICT, "UNAPPROVED_SNAPSHOT_REWRITE",
                 f"cannot exclude a rewrite of /data/{filename}", {"file": filename})
        _require(type(entry.get("exists")) is bool
                 and "baseline_sha256" in entry and "after_sha256" in entry,
                 CATEGORY_MATERIAL, "SNAPSHOT_EVIDENCE_MISSING", f"incomplete audit for /data/{filename}")
        before, after = entry["baseline_sha256"], entry["after_sha256"]
        if entry["exists"]:
            _require(entry.get("verified_absent", False) is False
                     and all(isinstance(v, str) and DIGEST_RE.fullmatch(v) for v in (before, after))
                     and before == after,
                     CATEGORY_CONFLICT, "SNAPSHOT_DIGEST_CHANGED",
                     f"invalid or changed digest for /data/{filename}")
        else:
            _require(entry.get("verified_absent") is True and before is None and after is None,
                     CATEGORY_MATERIAL, "SNAPSHOT_ABSENCE_UNVERIFIED",
                     f"unverified absence of /data/{filename}")
        snapshot_summary[filename] = {
            "exists": entry["exists"],
            "baseline_sha256": before,
            "after_sha256": after,
            "rewrite_events": entry["rewrite_events"],
        }

    # 2.3 OTA mode & legacy client compatibility
    ota_info = audit_input.get("ota")
    _require(isinstance(ota_info, dict), CATEGORY_MATERIAL, "OTA_AUDIT_MISSING", "OTA compatibility audit missing")
    ota_mode = ota_info.get("active_host_mode")
    _require(
        ota_mode in ("legacy_env", "external_live_metadata"),
        CATEGORY_MATERIAL,
        "UNVERIFIED_OTA_MODE",
        "host OTA mode is unknown or unverified; cannot proceed",
        {"active_host_mode": str(ota_mode)},
    )
    _require(
        ota_info.get("inflight_ota_active") is False,
        CATEGORY_CONFLICT,
        "INFLIGHT_OTA_ACTIVE",
        "an in-flight OTA update is active; recovery must not bypass or overwrite it",
    )
    _require(
        ota_info.get("legacy_client_parse_ok") is True,
        CATEGORY_MATERIAL,
        "LEGACY_CLIENT_INCOMPATIBLE",
        "legacy client failed to parse candidate API version/metadata response",
    )

    if ota_mode == "external_live_metadata":
        _require(
            ota_info.get("mount_present") is True and ota_info.get("mount_read_only") is True,
            CATEGORY_MATERIAL,
            "EXTERNAL_OTA_MOUNT_MISSING",
            "external live-metadata mount is missing on candidate or host",
        )
        _require(
            ota_info.get("current_supports_external_metadata") is True
            and ota_info.get("target_supports_external_metadata") is True,
            CATEGORY_MATERIAL,
            "CANDIDATE_LEGACY_ENV_ONLY",
            "both current and candidate images must read external live-metadata; legacy-env-only fallback is forbidden",
        )
        _require(
            ota_info.get("fell_back_to_legacy_env") is False,
            CATEGORY_MATERIAL,
            "OTA_LEGACY_FALLBACK_FORBIDDEN",
            "candidate fell back to legacy env instead of reading external live-metadata",
        )
        confirmed_gen = ota_info.get("confirmed_generation")
        observed_gen = ota_info.get("candidate_generation")
        _require(
            type(confirmed_gen) is int and type(observed_gen) is int and confirmed_gen > 0 and observed_gen == confirmed_gen,
            CATEGORY_MATERIAL,
            "OTA_GENERATION_DOWNGRADE",
            "candidate OTA generation must equal the confirmed generation",
            {"confirmed_generation": confirmed_gen, "candidate_generation": observed_gen},
        )
        _confirmed_ota(ota_info)
        floor_ver = _semver_tuple(ota_info.get("version_floor"), "ota.version_floor")
        cand_ver = _semver_tuple(ota_info.get("candidate_latest_version"), "ota.candidate_latest_version")
        _require(
            cand_ver >= floor_ver,
            CATEGORY_MATERIAL,
            "OTA_VERSION_BELOW_FLOOR",
            "candidate OTA version is below confirmed version floor",
        )
    else:
        _require(
            not ota_info.get("host_upgraded_to_external_metadata", False),
            CATEGORY_CONFLICT,
            "OTA_MODE_REGRESSION",
            "host already uses external live-metadata; legacy_env recovery mode is forbidden",
        )

    # 2.4 Delivery queue isolation check (when enabled)
    queue = audit_input.get("queue", {})
    _require(isinstance(queue, dict) and type(queue.get("enabled")) is bool, CATEGORY_MATERIAL,
             "QUEUE_STATUS_MISSING", "verify whether queue isolation is enabled")
    if queue["enabled"]:
        _require(
            not queue.get("authorized_by_unrelated_merge", False),
            CATEGORY_PERMISSION,
            "UNRELATED_MERGE_CANNOT_AUTHORIZE",
            "unrelated merge on main cannot authorize API service recovery",
        )
        pending_related = queue.get("pending_related_tasks")
        _require(
            pending_related == [],
            CATEGORY_CONFLICT,
            "RELATED_QUEUE_TASK_PENDING",
            "related deploy/manual/Android dependency task is still pending in delivery queue",
            {"pending_count": len(pending_related) if isinstance(pending_related, list) else None},
        )
        _require(
            queue.get("realtime_authorization_valid") is True,
            CATEGORY_PERMISSION,
            "QUEUE_AUTH_INVALID",
            "real-time queue authorization is invalid or missing",
        )

    return {
        "ok": True,
        "ota_mode": ota_mode,
        "snapshots": snapshot_summary,
        "reversibly_compatible": True,
    }


def verify_shared_mutex_and_entrypoint(
    mutex_state: Dict[str, Any],
    *,
    operation_id: str,
) -> Dict[str, Any]:
    """Verify writer exclusion across deploy/OTA/manual/in-flight commands and trusted entrypoint capabilities."""
    _require(
        isinstance(mutex_state, dict),
        CATEGORY_CONFLICT,
        "MISSING_MUTEX_STATE",
        "mutex and writer state evidence is required",
    )
    _require(
        mutex_state.get("legacy_ota_lock_only") is False
        and mutex_state.get("lock_scope") == "shared_all_writers",
        CATEGORY_CONFLICT,
        "INCOMPLETE_MUTEX_COVERAGE",
        "legacy OTA-only lock or ad-hoc unshared lock cannot protect deploy/OTA/manual writers",
    )
    _require(
        mutex_state.get("lock_held_by") == operation_id,
        CATEGORY_CONFLICT,
        "SHARED_LOCK_NOT_HELD",
        "shared host mutex is not held by this recovery operation",
        {"expected": operation_id, "actual": mutex_state.get("lock_held_by")},
    )
    _require(
        not mutex_state.get("legacy_bypass_possible", False),
        CATEGORY_CONFLICT,
        "LEGACY_WRITER_BYPASS_OPEN",
        "legacy writer bypass path is still open; freeze all write entrypoints first",
    )

    active_writers = []
    for flag, label in (
        ("deploy_workflow_active", "deploy_workflow"),
        ("deploy_syncing_compose", "deploy_compose_sync"),
        ("ota_writer_active", "ota_writer"),
        ("manual_writer_active", "manual_writer"),
    ):
        if mutex_state.get(flag, False):
            active_writers.append(label)
    for key in ("inflight_remote_commands", "disconnected_remote_commands"):
        count = mutex_state.get(key)
        _require(type(count) is int and count >= 0, CATEGORY_MATERIAL,
                 "INVALID_WRITER_COUNT", "writer counts must be nonnegative integers")
        if count:
            active_writers.append(key)
    if active_writers:
        raise RecoveryError(
            CATEGORY_CONFLICT,
            "CONCURRENT_WRITER_ACTIVE",
            "concurrent writer or in-flight/disconnected remote command is not drained",
            {"active_writers": active_writers},
        )

    entrypoint_mode = mutex_state.get("entrypoint_mode")
    _require(entrypoint_mode in ("trusted_host_entrypoint", "direct_controlled_host"),
             CATEGORY_CONFLICT, "UNKNOWN_ENTRYPOINT", "unknown writer control mode")
    if entrypoint_mode == "trusted_host_entrypoint":
        kind = mutex_state.get("entrypoint_kind")
        if kind in ("regular_deploy", "old_snapshot_rollback"):
            raise RecoveryError(
                CATEGORY_PERMISSION,
                "ENTRYPOINT_MASQUERADE_FORBIDDEN",
                f"host entrypoint '{kind}' cannot be repurposed as API single-service recovery",
                {"entrypoint_kind": kind},
            )
        _require(
            kind == "single_service_recovery",
            CATEGORY_MATERIAL,
            "UNSUPPORTED_ENTRYPOINT_KIND",
            "trusted host entrypoint does not support API single-service recovery",
            {"entrypoint_kind": str(kind)},
        )
        caps = mutex_state.get("entrypoint_capabilities") or {}
        required_caps = (
            "supports_single_service_recovery",
            "requires_local_image_proof",
            "compose_unchanged_enforced",
            "env_only_image_var_mutable",
            "no_pull_or_build",
            "preserves_freeze_and_no_implicit_unfreeze",
            "preserves_conditional_compensation",
            "preserves_finish_identity_check",
        )
        missing_caps = [cap for cap in required_caps if not caps.get(cap, False)]
        _require(
            not missing_caps,
            CATEGORY_MATERIAL,
            "ENTRYPOINT_CAPABILITY_MISSING",
            "trusted host entrypoint lacks mandatory single-service recovery safeguards",
            {"missing_capabilities": missing_caps},
        )
        _require(
            mutex_state.get("freeze_active") is True,
            CATEGORY_CONFLICT,
            "DEPLOY_FREEZE_MISSING",
            "host deploy freeze must remain active across trusted entrypoint recovery",
        )
        _require(
            not mutex_state.get("old_snapshot_mismatch", False),
            CATEGORY_CONFLICT,
            "OLD_SNAPSHOT_MISMATCH",
            "trusted entrypoint snapshot identity does not match current host state",
        )
        _require(
            not mutex_state.get("compose_or_other_env_changed", False),
            CATEGORY_MATERIAL,
            "EXTRA_CONFIG_MUTATION_FORBIDDEN",
            "trusted entrypoint attempted to alter Compose or non-image env fields",
        )
        _require(
            not mutex_state.get("requires_pull", False),
            CATEGORY_MATERIAL,
            "PULL_FORBIDDEN_IN_RECOVERY",
            "trusted entrypoint requires image pull; recovery permits only pre-pulled local images",
        )
        _require(
            not mutex_state.get("instance_changed_before_finish", False),
            CATEGORY_CONFLICT,
            "INSTANCE_CHANGED_BEFORE_FINISH",
            "running instance identity changed before finish confirmation; keeping frozen without unfreeze or compensation",
        )

    return {
        "ok": True,
        "lock_held_by": operation_id,
        "entrypoint_mode": entrypoint_mode,
    }


# ---------------------------------------------------------------------------
# 3. Single-Service Override Compose, Rendered Config Diff & Atomic .env
# ---------------------------------------------------------------------------


def build_override_compose(target_image_ref: str) -> str:
    """Build a minimal single-service Compose override changing ONLY services.api.image."""
    parse_immutable_image_ref(target_image_ref, "target_image_ref")
    return f"services:\n  api:\n    image: {target_image_ref}\n"


def _diff_dicts(
    left: Any,
    right: Any,
    path: str = "",
) -> List[str]:
    """Return sorted dotted paths where two parsed JSON structures differ."""
    if type(left) is not type(right):
        return [path or "<root>"]
    if isinstance(left, dict):
        diffs: List[str] = []
        for key in sorted(set(left.keys()) | set(right.keys())):
            child = f"{path}.{key}" if path else str(key)
            if key not in left or key not in right:
                diffs.append(child)
            else:
                diffs.extend(_diff_dicts(left[key], right[key], child))
        return diffs
    if isinstance(left, list):
        if len(left) != len(right):
            return [path or "<root>"]
        diffs = []
        for idx, (l_item, r_item) in enumerate(zip(left, right)):
            diffs.extend(_diff_dicts(l_item, r_item, f"{path}[{idx}]"))
        return diffs
    if left != right:
        return [path or "<root>"]
    return []


def verify_rendered_compose_diff(
    baseline_config: Dict[str, Any],
    candidate_config: Dict[str, Any],
    expected_target_image: str,
    *,
    project_name: Optional[str] = None,
) -> Dict[str, Any]:
    """Verify full rendered `docker compose config` differs ONLY in `services.api.image`."""
    parse_immutable_image_ref(expected_target_image, "expected_target_image")
    _require(
        isinstance(baseline_config, dict) and isinstance(candidate_config, dict),
        CATEGORY_MATERIAL,
        "INVALID_COMPOSE_CONFIG",
        "rendered Compose configs must be JSON objects",
    )

    if project_name is not None:
        for label, cfg in (("baseline", baseline_config), ("candidate", candidate_config)):
            if "name" in cfg:
                _require(
                    cfg["name"] == project_name,
                    CATEGORY_MATERIAL,
                    "COMPOSE_PROJECT_MISMATCH",
                    f"{label} rendered Compose project name does not match '{project_name}'",
                    {"expected": project_name, "actual": cfg.get("name")},
                )

    base_services = baseline_config.get("services")
    cand_services = candidate_config.get("services")
    _require(
        isinstance(base_services, dict) and isinstance(cand_services, dict)
        and REQUIRED_SERVICE in base_services and REQUIRED_SERVICE in cand_services,
        CATEGORY_MATERIAL,
        "COMPOSE_API_SERVICE_MISSING",
        "rendered Compose configs must declare services.api",
    )

    cand_image = cand_services[REQUIRED_SERVICE].get("image")
    _require(
        cand_image == expected_target_image,
        CATEGORY_MATERIAL,
        "RENDERED_IMAGE_MISMATCH",
        "rendered services.api.image does not match immutable target_image_ref",
        {"expected": expected_target_image, "actual": cand_image},
    )

    all_diffs = _diff_dicts(baseline_config, candidate_config)
    unexpected_diffs = [p for p in all_diffs if p != "services.api.image"]
    _require(
        not unexpected_diffs,
        CATEGORY_MATERIAL,
        "COMPOSE_DIFF_REJECTED",
        "rendered Compose config contains forbidden changes outside services.api.image",
        {"unexpected_diff_paths": unexpected_diffs},
    )

    return {
        "ok": True,
        "changed_paths": all_diffs,
        "rendered_api_image": cand_image,
    }


def verify_clean_render_matches_preview(
    override_preview_config: Dict[str, Any],
    clean_post_update_config: Dict[str, Any],
    expected_target_image: str,
) -> Dict[str, Any]:
    """Verify clean-environment regular Compose render matches the approved override preview exactly."""
    parse_immutable_image_ref(expected_target_image, "expected_target_image")
    diffs = _diff_dicts(override_preview_config, clean_post_update_config)
    _require(
        not diffs,
        CATEGORY_MATERIAL,
        "CLEAN_RENDER_DRIFT",
        "clean-environment post-update Compose render differs from approved override preview",
        {"diff_paths": diffs},
    )
    actual_image = (
        clean_post_update_config.get("services", {})
        .get(REQUIRED_SERVICE, {})
        .get("image")
    )
    _require(
        actual_image == expected_target_image,
        CATEGORY_MATERIAL,
        "PERSISTENT_IMAGE_NOT_EFFECTIVE",
        "clean-environment render did not resolve persistent KIRASTREAM_IMAGE to target digest",
        {"expected": expected_target_image, "actual": actual_image},
    )
    return {"ok": True, "rendered_api_image": actual_image}


def build_single_service_up_command(
    compose_files: Sequence[str],
    *,
    project_name: str,
    env_file: Optional[str] = None,
    docker_context: Optional[str] = None,
) -> List[str]:
    """Build the exact non-destructive single-service Docker Compose recreate command."""
    _require(
        bool(compose_files) and all(isinstance(f, str) and bool(f.strip()) for f in compose_files),
        CATEGORY_MATERIAL,
        "INVALID_COMPOSE_FILES",
        "at least one Compose file path is required",
    )
    _require(
        isinstance(project_name, str) and bool(project_name.strip()),
        CATEGORY_MATERIAL,
        "INVALID_PROJECT_NAME",
        "compose project_name is required",
    )
    cmd = ["docker"]
    if docker_context:
        cmd.extend(["--context", docker_context])
    cmd.extend(["compose", "--project-name", project_name])
    if env_file:
        cmd.extend(["--env-file", env_file])
    for path in compose_files:
        cmd.extend(["-f", path])
    cmd.extend(["up", "-d", "--no-build", "--pull", "never", "--no-deps", REQUIRED_SERVICE])
    return cmd


def _compose_environment() -> Dict[str, str]:
    return {key: os.environ[key] for key in ("HOME", "PATH", "DOCKER_CONFIG") if key in os.environ}


def render_compose_config_cli(
    compose_files: Sequence[str],
    *,
    project_name: str,
    env_file: Optional[str] = None,
    docker_context: Optional[str] = None,
    clean_env: bool = False,
    runner: Optional[Callable[..., subprocess.CompletedProcess]] = None,
    timeout: int = 30,
) -> Dict[str, Any]:
    """Render full Compose config as JSON via `docker compose config --format json`."""
    run_fn = runner or subprocess.run
    cmd = ["docker"]
    if docker_context:
        cmd.extend(["--context", docker_context])
    cmd.extend(["compose", "--project-name", project_name])
    if env_file:
        cmd.extend(["--env-file", env_file])
    for path in compose_files:
        cmd.extend(["-f", path])
    cmd.extend(["config", "--format", "json"])

    proc_env = _compose_environment() if clean_env else os.environ.copy()

    proc = run_fn(cmd, capture_output=True, text=True, env=proc_env, timeout=timeout)
    if proc.returncode != 0:
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "COMPOSE_RENDER_FAILED",
            "docker compose config rendering failed",
            {"returncode": proc.returncode},
        )
    try:
        parsed = json.loads(proc.stdout)
    except ValueError as exc:
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "COMPOSE_RENDER_INVALID_JSON",
            "docker compose config returned invalid JSON",
        ) from exc
    _require(isinstance(parsed, dict), CATEGORY_MATERIAL, "COMPOSE_RENDER_INVALID_JSON", "config must be JSON object")
    return parsed


def render_updated_env_content(original_content: str, target_image_ref: str) -> str:
    """Replace ONLY `KIRASTREAM_IMAGE=...` in an env file, preserving all other lines."""
    parse_immutable_image_ref(target_image_ref, "target_image_ref")
    lines = original_content.splitlines(keepends=True)
    matches = [i for i, line in enumerate(lines) if line.startswith("KIRASTREAM_IMAGE=")]
    _require(
        len(matches) <= 1,
        CATEGORY_MATERIAL,
        "DUPLICATE_IMAGE_KEY",
        "env file contains duplicate KIRASTREAM_IMAGE entries",
        {"count": len(matches)},
    )
    new_line = f"KIRASTREAM_IMAGE={target_image_ref}\n"
    if matches:
        idx = matches[0]
        if lines[idx].endswith("\r\n"):
            new_line = f"KIRASTREAM_IMAGE={target_image_ref}\r\n"
        elif not lines[idx].endswith("\n") and idx == len(lines) - 1:
            new_line = f"KIRASTREAM_IMAGE={target_image_ref}"
        lines[idx] = new_line
    else:
        if lines and not lines[-1].endswith(("\n", "\r\n")):
            lines[-1] = lines[-1] + "\n"
        lines.append(new_line)
    return "".join(lines)


def _atomic_write_preserving_stat(
    target_path: Path,
    payload: bytes,
    *,
    mode: int,
    uid: int,
    gid: int,
) -> None:
    tmp_path: Optional[str] = None
    try:
        with tempfile.NamedTemporaryFile(
            dir=str(target_path.parent),
            prefix=f".{target_path.name}.",
            suffix=".tmp",
            delete=False,
        ) as fh:
            tmp_path = fh.name
            fh.write(payload)
            fh.flush()
            os.fsync(fh.fileno())
            os.fchmod(fh.fileno(), mode & 0o777)
            try:
                os.fchown(fh.fileno(), uid, gid)
            except PermissionError:
                # Non-root caller already owns newly created file with its effective uid/gid.
                if os.geteuid() != uid or os.getegid() != gid:
                    raise
        os.replace(tmp_path, str(target_path))
        tmp_path = None
    finally:
        if tmp_path and os.path.exists(tmp_path):
            try:
                os.unlink(tmp_path)
            except OSError:
                pass


def update_persistent_image_env(
    env_path: Path,
    target_image_ref: str,
    *,
    backup_dir: Optional[Path] = None,
    operation_id: str = "op",
) -> Dict[str, Any]:
    """Atomically update ONLY KIRASTREAM_IMAGE in env_path, preserving permissions & saving restricted backup."""
    parse_immutable_image_ref(target_image_ref, "target_image_ref")
    env_path = Path(env_path)
    _require(
        not env_path.is_symlink() and env_path.is_file(),
        CATEGORY_MATERIAL,
        "MISSING_ORIGINAL_CONFIG",
        "persistent env file does not exist or is a symlink",
    )

    stat_info = env_path.stat()
    orig_bytes = env_path.read_bytes()
    orig_text = orig_bytes.decode("utf-8")
    orig_sha = sha256_bytes(orig_bytes)

    updated_text = render_updated_env_content(orig_text, target_image_ref)
    updated_bytes = updated_text.encode("utf-8")
    updated_sha = sha256_bytes(updated_bytes)

    backup_path: Optional[Path] = None
    if backup_dir is not None:
        backup_dir = Path(backup_dir)
        backup_dir.mkdir(parents=True, exist_ok=True)
        os.chmod(str(backup_dir), 0o700)
        safe_op = re.sub(r"[^a-zA-Z0-9._-]", "_", operation_id or "op")
        backup_path = backup_dir / f"env-backup-{safe_op}.env"
        _require(not backup_path.exists() and not backup_path.is_symlink(), CATEGORY_CONFLICT,
                 "DUPLICATE_OPERATION", "original backup already exists, query this operation")
        _atomic_write_preserving_stat(
            backup_path,
            orig_bytes,
            mode=0o600,
            uid=os.geteuid(),
            gid=os.getegid(),
        )

    _atomic_write_preserving_stat(
        env_path,
        updated_bytes,
        mode=stat_info.st_mode & 0o777,
        uid=stat_info.st_uid,
        gid=stat_info.st_gid,
    )

    return {
        "ok": True,
        "env_path": str(env_path),
        "backup_path": str(backup_path) if backup_path else None,
        "original_sha256": orig_sha,
        "updated_sha256": updated_sha,
        "mode": oct(stat_info.st_mode & 0o777),
        "uid": stat_info.st_uid,
        "gid": stat_info.st_gid,
        "operation_id": operation_id,
    }


def restore_persistent_image_env(
    env_path: Path,
    backup_path: Path,
    *,
    expected_current_sha256: str,
    expected_original_sha256: str,
) -> Dict[str, Any]:
    """Restore original .env ONLY if current .env still belongs to this operation."""
    env_path = Path(env_path)
    backup_path = Path(backup_path)
    _require(
        not env_path.is_symlink() and env_path.is_file(),
        CATEGORY_MATERIAL,
        "MISSING_CURRENT_ENV",
        "target env file missing during restore",
    )
    _require(
        not backup_path.is_symlink() and backup_path.is_file(),
        CATEGORY_MATERIAL,
        "MISSING_ENV_BACKUP",
        "restricted env backup missing during restore",
    )

    current_sha = sha256_file(env_path)
    _require(
        current_sha == expected_current_sha256,
        CATEGORY_CONFLICT,
        "EXTERNAL_ENV_MODIFICATION",
        "current .env digest differs from this operation's write; refusing to overwrite external change",
        {"expected": expected_current_sha256, "actual": current_sha},
    )

    backup_bytes = backup_path.read_bytes()
    backup_sha = sha256_bytes(backup_bytes)
    _require(
        backup_sha == expected_original_sha256,
        CATEGORY_MATERIAL,
        "BACKUP_DIGEST_MISMATCH",
        "backup .env digest does not match recorded original digest",
    )

    stat_info = env_path.stat()
    _atomic_write_preserving_stat(
        env_path,
        backup_bytes,
        mode=stat_info.st_mode & 0o777,
        uid=stat_info.st_uid,
        gid=stat_info.st_gid,
    )
    restored_sha = sha256_file(env_path)
    _require(
        restored_sha == expected_original_sha256,
        CATEGORY_UNKNOWN,
        "ENV_RESTORE_VERIFY_FAILED",
        "restored .env digest verification failed",
    )
    return {
        "ok": True,
        "env_path": str(env_path),
        "restored_sha256": restored_sha,
    }


# ---------------------------------------------------------------------------
# 4. Pre-Switch Drain Verification (Danmaku Archival & Watch-Party Freeze)
# ---------------------------------------------------------------------------


def _same_danmaku_fields(expected, actual):
    return (type(expected.get("is_spoiler")) is bool
            and all(k in expected and k in actual and type(actual[k]) is type(expected[k]) and actual[k] == expected[k]
                    for k in DANMAKU_PERSISTENT_FIELDS))


def _room_time(value, field):
    # Go emits RFC3339Nano. Python 3.9 accepts only three or six fractional digits.
    match = isinstance(value, str) and re.fullmatch(
        r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.([0-9]{1,9}))?(?:Z|\+00:00)",
        value,
    )
    _require(bool(match), CATEGORY_MATERIAL, "INVALID_TIMESTAMP", f"expected UTC timestamp for {field}")
    fraction = (match[2] or "").ljust(6, "0")[:6]
    return _parse_iso8601(f"{match[1]}.{fraction}Z", field)


def verify_pre_switch_drain(
    drain_state: Dict[str, Any], *, now: Optional[datetime] = None
) -> Dict[str, Any]:
    """Verify inbound pause, in-flight drain, danmaku PG archival correlation, and watch-party freeze snapshots."""
    _require(
        isinstance(drain_state, dict),
        CATEGORY_CONFLICT,
        "DRAIN_STATE_MISSING",
        "pre-switch drain verification state is required",
    )
    _require(
        drain_state.get("inbound_writes_paused") is True,
        CATEGORY_CONFLICT,
        "INBOUND_WRITES_NOT_PAUSED",
        "inbound writes must be paused before modifying persistent config or stopping api",
    )
    _require(
        drain_state.get("new_ws_connections_paused") is True,
        CATEGORY_CONFLICT,
        "WS_INGRESS_NOT_PAUSED",
        "new WebSocket connections must be paused before switch",
    )
    _require(
        type(drain_state.get("inflight_requests")) is int and drain_state["inflight_requests"] == 0,
        CATEGORY_CONFLICT,
        "INFLIGHT_REQUESTS_REMAINING",
        "in-flight HTTP requests must drain to zero before switch",
        {"inflight_requests": drain_state.get("inflight_requests")},
    )
    _require(
        type(drain_state.get("active_ws_connections")) is int and drain_state["active_ws_connections"] == 0,
        CATEGORY_CONFLICT,
        "ACTIVE_WS_REMAINING",
        "existing WebSocket connections must drain to zero before switch",
        {"active_ws_connections": drain_state.get("active_ws_connections")},
    )

    # 4.1 Danmaku archival correlation (distinct receiver snowflake ID vs PG row ID)
    _require(
        drain_state.get("danmaku_evidence_available") is True
        and drain_state.get("danmaku_receipt_manifest_complete") is True,
        CATEGORY_UNKNOWN,
        "DANMAKU_DRAIN_EVIDENCE_UNAVAILABLE",
        "cannot verify danmaku archival drain; manifest incomplete or evidence unavailable (healthz/queue/cache cannot substitute)",
    )
    _require(
        not drain_state.get("manual_replay_or_backfill_used", False),
        CATEGORY_CONFLICT,
        "MANUAL_BACKFILL_FORBIDDEN",
        "manual replay or backfill is forbidden during danmaku drain verification",
    )

    received = drain_state.get("received_danmakus") or []
    pg_rows = drain_state.get("pg_danmaku_rows") or []
    correlations: List[Dict[str, Any]] = []

    _require(all(isinstance(drain_state.get(key), list)
                 for key in ("received_danmakus", "pg_danmaku_rows", "watch_party_rooms")),
             CATEGORY_UNKNOWN, "INCOMPLETE_MANIFEST", "explicit receipt, archive and room manifests required")
    for item in received:
        _require(
            isinstance(item, dict),
            CATEGORY_MATERIAL,
            "INVALID_DANMAKU_RECORD",
            "received danmaku record must be an object",
        )
        recv_id = item.get("receiver_snowflake_id")
        marker = item.get("content_marker")
        content = item.get("content")
        _require(
            type(recv_id) is int and recv_id > 0 and isinstance(marker, str) and bool(marker.strip()),
            CATEGORY_MATERIAL,
            "INVALID_DANMAKU_CORRELATION_KEY",
            "danmaku drain record requires positive receiver_snowflake_id and unique content_marker",
        )
        _require(
            isinstance(content, str) and marker in content,
            CATEGORY_MATERIAL,
            "DANMAKU_MARKER_MISSING_IN_CONTENT",
            "unique content_marker must be embedded in danmaku content",
        )
        _require(all(field in item for field in DANMAKU_PERSISTENT_FIELDS), CATEGORY_UNKNOWN,
                 "DANMAKU_FIELDS_MISSING", "receipt is missing a persistent field")
        archive_status = item.get("archive_status")
        if archive_status != "archived":
            raise RecoveryError(
                CATEGORY_CONFLICT,
                "DANMAKU_ARCHIVE_INCOMPLETE",
                "in-flight danmaku PG archival failed or timed out; refusing switch without assuming retry",
                {
                    "receiver_snowflake_id": recv_id,
                    "content_marker": marker,
                    "archive_status": archive_status,
                    "redis_visible": bool(item.get("redis_visible", False)),
                },
            )

        matched_rows = [
            row
            for row in pg_rows
            if isinstance(row, dict)
            and isinstance(row.get("content"), str)
            and marker in row["content"]
        ]
        if len(matched_rows) == 0:
            raise RecoveryError(
                CATEGORY_CONFLICT,
                "DANMAKU_NOT_ARCHIVED_IN_PG",
                "received danmaku has 0 matching rows in PostgreSQL (Redis visibility or healthz cannot pass drain gate)",
                {
                    "receiver_snowflake_id": recv_id,
                    "content_marker": marker,
                    "redis_visible": bool(item.get("redis_visible", False)),
                    "pg_match_count": 0,
                },
            )
        if len(matched_rows) > 1:
            raise RecoveryError(
                CATEGORY_CONFLICT,
                "DANMAKU_ARCHIVE_AMBIGUOUS",
                "multiple PG rows matched unique content marker; archival correlation is ambiguous or duplicated",
                {
                    "receiver_snowflake_id": recv_id,
                    "content_marker": marker,
                    "pg_match_count": len(matched_rows),
                },
            )
        row = matched_rows[0]
        _require(row["content"] == content and _same_danmaku_fields(item, row),
                 CATEGORY_CONFLICT, "DANMAKU_ROW_CHANGED", "persisted content or fields differ")
        _require(not any(c["content_marker"] == marker or c["pg_row_id"] == row.get("id")
                         or c["receiver_snowflake_id"] == recv_id for c in correlations),
                 CATEGORY_CONFLICT, "DANMAKU_ARCHIVE_AMBIGUOUS", "duplicate receipt or archive identity")
        pg_row_id = row.get("id")
        _require(
            type(pg_row_id) is int and pg_row_id > 0,
            CATEGORY_MATERIAL,
            "INVALID_PG_ROW_ID",
            "matched PostgreSQL danmaku row must carry positive primary key id",
        )
        # Explicitly keep receiver_snowflake_id and pg_row_id separate (never assume equality).
        correlations.append({
            "receiver_snowflake_id": recv_id,
            "pg_row_id": pg_row_id,
            "content_marker": marker,
            "episode_id": item.get("episode_id"),
            "ids_distinct": recv_id != pg_row_id,
        })

    # 4.2 Watch-party room freeze snapshot & grace TTL gate
    _require(
        drain_state.get("watch_party_evidence_available") is True,
        CATEGORY_UNKNOWN,
        "WATCH_PARTY_EVIDENCE_UNAVAILABLE",
        "cannot verify affected watch-party room freeze snapshots before switch",
    )
    budgets = [drain_state.get(name) for name in
               ("switch_budget_sec", "rollback_budget_sec", "reconnect_budget_sec")]
    _require(all(type(value) is int and value > 0 for value in budgets),
             CATEGORY_MATERIAL, "INVALID_GRACE_BUDGET",
             "switch, rollback and reconnect each require a positive integer budget")
    budget_sec = sum(budgets)
    current = now if now is not None else datetime.now(timezone.utc)
    observed_at = (_room_time(drain_state["observed_at"], "observed_at")
                   if "observed_at" in drain_state else current)
    age = (current - observed_at).total_seconds()
    _require(0 <= age < 300, CATEGORY_CONFLICT, "STALE_DRAIN_OBSERVATION",
             "drain evidence is from the future or older than the room grace window")

    frozen_rooms: List[Dict[str, Any]] = []
    for room in drain_state.get("watch_party_rooms") or []:
        _require(isinstance(room, dict), CATEGORY_MATERIAL, "INVALID_ROOM_RECORD", "room record must be an object")
        code = room.get("room_code", "")
        if room.get("ttl_extended_by_recovery", False) or room.get("manual_backfill", False):
            raise RecoveryError(
                CATEGORY_CONFLICT,
                "FORBIDDEN_ROOM_TTL_MUTATION",
                "recovery must not artificially extend watch-party TTL or backfill snapshots",
                {"room_code": code},
            )
        _require(all(type(room.get(k, False)) is bool for k in ("explicitly_left", "expired")),
                 CATEGORY_MATERIAL, "INVALID_ROOM_RECORD", "room disposition must be boolean")
        if room.get("explicitly_left", False) or room.get("expired", False):
            _require(
                not room.get("resurrected", False),
                CATEGORY_CONFLICT,
                "FORBIDDEN_ROOM_RESURRECTION",
                "explicitly left or expired watch-party room must never be resurrected",
                {"room_code": code},
            )
            continue

        _require(
            type(room.get("active_connections")) is int and room["active_connections"] == 0,
            CATEGORY_CONFLICT,
            "WATCH_PARTY_ACTIVE_CLIENTS",
            "watch-party room still has active WebSocket connections",
            {"room_code": code, "active_connections": room.get("active_connections")},
        )
        _require(
            room.get("freeze_snapshot_persisted_in_redis") is True,
            CATEGORY_CONFLICT,
            "WATCH_PARTY_SNAPSHOT_NOT_PERSISTED",
            "watch-party room freeze snapshot is not persisted in Redis (memory state alone is insufficient)",
            {"room_code": code},
        )
        snap = room.get("redis_snapshot")
        _require(
            isinstance(snap, dict) and snap.get("code") == code,
            CATEGORY_CONFLICT,
            "WATCH_PARTY_SNAPSHOT_MISMATCH",
            "persisted Redis snapshot missing or room code mismatch",
            {"room_code": code},
        )
        _require(
            snap.get("isPlaying") is False,
            CATEGORY_CONFLICT,
            "WATCH_PARTY_NOT_FROZEN",
            "persisted watch-party snapshot must be in paused/frozen state",
            {"room_code": code},
        )
        _require(
            type(snap.get("positionMs")) is int and snap["positionMs"] >= 0
            and type(room.get("expected_frozen_position_ms")) is int
            and room["expected_frozen_position_ms"] >= 0
            and snap["positionMs"] == room["expected_frozen_position_ms"],
            CATEGORY_CONFLICT,
            "WATCH_PARTY_POSITION_STALE",
            "persisted watch-party snapshot playback position is stale",
            {
                "room_code": code,
                "expected_position_ms": room.get("expected_frozen_position_ms"),
                "snapshot_position_ms": snap.get("positionMs"),
            },
        )
        elapsed = (observed_at - _room_time(snap.get("emptySince"), "emptySince")).total_seconds()
        remaining_ttl = room.get("remaining_ttl_sec")
        # The hub also expires rooms by emptySince, independently of Redis TTL.
        _require(
            type(remaining_ttl) is int and budget_sec + age <= remaining_ttl <= 300
            and -5 <= elapsed and elapsed + age + budget_sec <= 300 and elapsed + remaining_ttl <= 360,
            CATEGORY_CONFLICT,
            "WATCH_PARTY_TTL_INSUFFICIENT",
            "invalid freeze time or insufficient original room grace for recovery",
            {"room_code": code, "remaining_ttl_sec": remaining_ttl, "required_budget_sec": budget_sec},
        )
        frozen_rooms.append({
            "room_code": code,
            "position_ms": snap["positionMs"],
            "remaining_ttl_sec": int(remaining_ttl - age),
        })

    return {
        "ok": True,
        "danmaku_correlations": correlations,
        "frozen_rooms": frozen_rooms,
        "required_budget_sec": budget_sec,
    }


# ---------------------------------------------------------------------------
# 5. Post-Switch Deep Verification & Fake-Healthy Rejection
# ---------------------------------------------------------------------------


def verify_switched_api(
    expected: Dict[str, Any],
    observed: Dict[str, Any],
) -> Dict[str, Any]:
    """Deeply verify switched/rebuilt API instance, dependencies, clients, and reject fake-healthy states."""
    _require(
        isinstance(expected, dict) and isinstance(observed, dict),
        CATEGORY_MATERIAL,
        "INVALID_VERIFY_INPUT",
        "expected and observed verification payloads must be JSON objects",
    )

    expected_local_id = validate_local_image_id(
        expected.get("expected_local_image_id"), "expected_local_image_id"
    )

    # 5.1 Running container identity & untouched sibling services/volumes/mounts
    api_cid = observed.get("api_container_id")
    _require(
        isinstance(api_cid, str) and bool(CONTAINER_ID_RE.fullmatch(api_cid)),
        CATEGORY_DEPENDENCY,
        "API_CONTAINER_UNAVAILABLE",
        "switched api container_id is missing or invalid",
    )
    if expected.get("expect_container_changed", True) and expected.get("previous_container_id"):
        _require(
            api_cid != expected["previous_container_id"],
            CATEGORY_CONFLICT,
            "API_CONTAINER_NOT_REPLACED",
            "api container ID did not change after switch",
        )
    _require(
        observed.get("api_image_id") == expected_local_id,
        CATEGORY_DEPENDENCY,
        "SWITCHED_IMAGE_ID_MISMATCH",
        "running api container .Image does not match expected platform local image ID",
        {"expected": expected_local_id, "actual": observed.get("api_image_id")},
    )
    _require(
        bool(observed.get("persistent_render_matches", False)),
        CATEGORY_MATERIAL,
        "PERSISTENT_CONFIG_MISMATCH",
        "clean-environment persistent Compose render does not match target image",
    )

    if "baseline_other_containers" in expected:
        _require(
            observed.get("other_containers") == expected["baseline_other_containers"],
            CATEGORY_CONFLICT,
            "OTHER_CONTAINERS_MODIFIED",
            "non-api containers (e.g. postgres/redis) changed during single-service switch",
        )
    if "baseline_volumes" in expected:
        _require(
            observed.get("volumes") == expected["baseline_volumes"],
            CATEGORY_CONFLICT,
            "VOLUMES_MODIFIED",
            "Docker volumes changed during single-service switch",
        )
    if "baseline_mounts" in expected:
        _require(
            observed.get("mounts") == expected["baseline_mounts"],
            CATEGORY_CONFLICT,
            "MOUNTS_MODIFIED",
            "container mounts changed during single-service switch",
        )
    if "baseline_networks" in expected:
        _require(
            observed.get("networks") == expected["baseline_networks"],
            CATEGORY_CONFLICT,
            "NETWORKS_MODIFIED",
            "Docker networks changed during single-service switch",
        )

    # 5.2 /healthz verification
    healthz = observed.get("healthz") or {}
    healthz_ok = (
        isinstance(healthz, dict)
        and healthz.get("status") == "ok"
        and healthz.get("service") == "kirastream-api"
        and healthz.get("version") == expected.get("expected_service_version")
    )

    # 5.3 Startup logs & real PG / Redis / pgvector dependency check (reject fake-healthy!)
    logs_instance_id = observed.get("logs_instance_id", api_cid)
    _require(
        logs_instance_id == api_cid,
        CATEGORY_UNKNOWN,
        "STALE_INSTANCE_LOGS",
        "startup logs do not belong to the currently running api container instance",
    )
    startup_logs = observed.get("startup_logs", "")
    _require(
        isinstance(startup_logs, str) and bool(startup_logs.strip()),
        CATEGORY_DEPENDENCY,
        "MISSING_STARTUP_LOGS",
        "startup logs from running api container are required to rule out silent fallback",
    )

    degradation_hits = [m for m in FORBIDDEN_FALLBACK_LOG_MARKERS if m in startup_logs]
    missing_conn_markers = [m for m in REQUIRED_CONNECTED_LOG_MARKERS if m not in startup_logs]
    pg_redis_boot_ok = "(pg=true redis=true)" in startup_logs
    log_vector_match = VECTOR_READY_LOG_RE.search(startup_logs)
    boot_vector_mode = log_vector_match.group(1) if log_vector_match else ""
    vector_mode = str(observed.get("vector_index_mode", "") or boot_vector_mode)
    if vector_mode.startswith("bailian-") and boot_vector_mode:
        vector_pg_ok = "+pgvector" in boot_vector_mode
    else:
        vector_pg_ok = "+pgvector" in vector_mode

    if degradation_hits or missing_conn_markers or not pg_redis_boot_ok or not vector_pg_ok:
        raise RecoveryError(
            CATEGORY_DEPENDENCY,
            "FAKE_HEALTHY_DEGRADED_DEPENDENCY" if healthz_ok else "DEPENDENCY_UNHEALTHY",
            "API degraded to memory/local-cache/non-pgvector mode despite /healthz response",
            {
                "healthz_ok": healthz_ok,
                "degradation_markers": degradation_hits,
                "missing_connection_markers": missing_conn_markers,
                "pg_redis_boot_ok": pg_redis_boot_ok,
                "vector_index_mode": vector_mode,
            },
        )

    _require(
        healthz_ok,
        CATEGORY_DEPENDENCY,
        "HEALTHZ_MISMATCH",
        "/healthz status, service, or version did not match expected values",
        {"expected_version": expected.get("expected_service_version"), "healthz": healthz},
    )

    # 5.4 GET /api/v1/app/version 4-field contract vs independent release record
    release_rec = expected.get("release_record") or {}
    app_ver = observed.get("app_version") or {}
    for field in ("latestVersion", "minSupportedVersion", "downloadUrl", "changelog"):
        _require(
            field in release_rec and app_ver.get(field) == release_rec.get(field),
            CATEGORY_DEPENDENCY,
            "APP_VERSION_MISMATCH",
            f"GET /api/v1/app/version field '{field}' does not match independent release record",
            {"field": field},
        )

    # 5.5 Real PG sync progress readback (default: profileId=demo, episode=17, pos=42000, v=7)
    exp_sync = expected.get("sync_progress", {})
    obs_sync = observed.get("sync_progress") or {}
    _require(
        isinstance(obs_sync, dict)
        and obs_sync.get("profileId") == exp_sync.get("profileId", "demo")
        and obs_sync.get("episodeId") == exp_sync.get("episodeId", 17)
        and obs_sync.get("positionMs") == exp_sync.get("positionMs", 42000)
        and obs_sync.get("version") == exp_sync.get("version", 7),
        CATEGORY_DEPENDENCY,
        "PG_SYNC_READBACK_MISMATCH",
        "GET /api/v1/sync/progress readback failed to match expected PostgreSQL record",
        {
            "expected": {
                "profileId": exp_sync.get("profileId", "demo"),
                "episodeId": exp_sync.get("episodeId", 17),
                "positionMs": exp_sync.get("positionMs", 42000),
                "version": exp_sync.get("version", 7),
            },
            "actual": {
                "profileId": obs_sync.get("profileId"),
                "episodeId": obs_sync.get("episodeId"),
                "positionMs": obs_sync.get("positionMs"),
                "version": obs_sync.get("version"),
            },
        },
    )

    # 5.6 Optional PG danmaku archival readback continuity (V-10.j / V-10.k)
    if "expected_danmaku_pg" in expected:
        exp_dm = expected["expected_danmaku_pg"]
        obs_dm = observed.get("danmaku_pg_check") or {}
        _require(
            type(exp_dm.get("pg_row_id")) is int and exp_dm["pg_row_id"] > 0
            and type(obs_dm.get("pg_row_id")) is int and obs_dm["pg_row_id"] == exp_dm["pg_row_id"]
            and type(obs_dm.get("marker_row_count")) is int and obs_dm["marker_row_count"] == 1
            and _same_danmaku_fields(exp_dm, obs_dm),
            CATEGORY_DEPENDENCY,
            "PG_DANMAKU_CONTINUITY_FAILED",
            "post-switch/rollback PG danmaku row ID, count, or persistent fields mismatched",
        )

    # 5.7 Real Redis cache hit readback (V-10.h)
    cal = observed.get("calendar_probe") or {}
    exp_marker = expected.get("calendar_unique_marker")
    _require(
        isinstance(cal, dict) and cal.get("cached") is True,
        CATEGORY_DEPENDENCY,
        "REDIS_CALENDAR_CACHE_MISS",
        "GET /api/v1/catalog/calendar did not return cached=true from Redis",
    )
    if exp_marker:
        serialized_days = json.dumps(cal.get("days", []), ensure_ascii=False)
        _require(
            exp_marker in serialized_days,
            CATEGORY_DEPENDENCY,
            "REDIS_CALENDAR_MARKER_MISSING",
            "cached calendar payload did not contain the isolated pre-seeded Redis entry",
        )
    _require(
        bool(cal.get("redis_hit_verified_for_instance", False)),
        CATEGORY_DEPENDENCY,
        "REDIS_INSTANCE_CONNECTION_UNVERIFIED",
        "missing Redis connection hit proof tied to the running api container instance",
    )

    # 5.8 Admin read-only contract
    admin = observed.get("admin_probe") or {}
    _require(
        isinstance(admin, dict)
        and admin.get("status_code") == 200
        and admin.get("serverVersion") == expected.get("expected_service_version")
        and isinstance(admin.get("trackedProgressCount"), int),
        CATEGORY_DEPENDENCY,
        "ADMIN_CONTRACT_MISMATCH",
        "Admin read-only overview contract verification failed",
    )
    if expected.get("require_admin_auth", True):
        _require(
            admin.get("unauth_status_code") == 401,
            CATEGORY_PERMISSION,
            "ADMIN_AUTH_CONTRACT_BROKEN",
            "unauthenticated Admin overview probe did not return 401",
        )

    # 5.9 External entrypoint probe correlation (must match THIS instance!)
    ext_probe = observed.get("external_probe")
    if ext_probe is not None:
        _require(
            isinstance(ext_probe, dict) and ext_probe.get("target_instance_id") == api_cid,
            CATEGORY_UNKNOWN,
            "STALE_OR_WRONG_INSTANCE_PROBE",
            "external probe result belongs to a different container instance",
            {"expected_instance": api_cid, "probe_instance": ext_probe.get("target_instance_id") if isinstance(ext_probe, dict) else None},
        )
        _require(
            bool(ext_probe.get("ok", False)),
            CATEGORY_DEPENDENCY,
            "EXTERNAL_PROBE_FAILED",
            "external entrypoint read-only contract verification failed",
        )

    # 5.10 Fallback snapshot integrity check after switch/rollback
    if "snapshot_audit_clean" in observed:
        _require(
            bool(observed["snapshot_audit_clean"]),
            CATEGORY_CONFLICT,
            "POST_SWITCH_SNAPSHOT_REWRITE",
            "unexpected rewrite detected on /data/danmakus.json or /data/sync.json after switch",
        )

    return {
        "ok": True,
        "api_container_id": api_cid,
        "api_image_id": observed["api_image_id"],
        "service_version": healthz["version"],
        "vector_index_mode": vector_mode,
        "pg_verified": True,
        "redis_verified": True,
        "admin_verified": True,
    }


# ---------------------------------------------------------------------------
# 6. Conditional Inbound Restore, Rollback & Two-Phase Interruption Handling
# ---------------------------------------------------------------------------


def evaluate_inbound_restore(state: Dict[str, Any]) -> Dict[str, Any]:
    """Allow re-enabling inbound traffic ONLY when strictly authorized, owned, verified, and un-taken-over."""
    op_id = state.get("operation_id")
    if not state.get("originally_open", False):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_CONFLICT,
            "code": "ORIGINALLY_CLOSED",
            "reason": "inbound entrypoint was already closed before recovery; refusing to open",
        }
    if not state.get("paused_by_this_op", False) or state.get("pause_owner_operation_id") != op_id:
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_CONFLICT,
            "code": "PAUSE_NOT_OWNED",
            "reason": "inbound pause is not owned by this recovery operation",
        }
    if not state.get("permit_valid", False):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_PERMISSION,
            "code": "PERMIT_INVALID_OR_REVOKED",
            "reason": "recovery authorization is no longer valid; refusing to unfreeze inbound",
        }
    if state.get("external_takeover", False):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_CONFLICT,
            "code": "EXTERNAL_TAKEOVER",
            "reason": "another operation took over host/service; refusing to alter inbound state",
        }
    if state.get("result_unknown", False):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_UNKNOWN,
            "code": "OUTCOME_UNKNOWN",
            "reason": "switch or rollback outcome is unknown; refusing to restore inbound",
        }
    if not state.get("lock_held_by_this_op", False):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_CONFLICT,
            "code": "LOCK_NOT_HELD",
            "reason": "shared mutex must be held while evaluating inbound restore",
        }
    if not (state.get("current_instance_owned_by_this_op", False) and state.get("current_config_owned_by_this_op", False)):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_CONFLICT,
            "code": "OWNERSHIP_LOST",
            "reason": "current container or persistent config is no longer owned by this operation",
        }

    verified = bool(state.get("verification_passed", False))
    pre_switch_safe = bool(state.get("pre_switch_aborted_cleanly", False)) and bool(
        state.get("original_instance_and_data_safe", False)
    )
    if not (verified or pre_switch_safe):
        return {
            "allow_restore": False,
            "action": "keep_blocked",
            "category": CATEGORY_DEPENDENCY,
            "code": "VERIFICATION_NOT_PASSED",
            "reason": "target health/dependencies are not verified safe; keeping inbound paused",
        }

    return {
        "allow_restore": True,
        "action": "restore_inbound",
        "operation_id": op_id,
        "business_ingress_restored": True,
        "host_deploy_freeze_tracked_separately": bool(state.get("host_deploy_freeze_tracked_separately", True)),
    }


def verify_post_restore_write_and_reconnect(probe: Dict[str, Any]) -> Dict[str, Any]:
    """Verify isolated write-after-read progress (v7 -> v8, 43000ms) and grace-window room reconnect."""
    _require(
        not probe.get("is_production_target", False),
        CATEGORY_PERMISSION,
        "PRODUCTION_TEST_WRITE_FORBIDDEN",
        "must not execute synthetic test writes against production target",
    )
    put_res = probe.get("progress_put") or {}
    get_res = probe.get("progress_get") or {}
    pg_res = probe.get("progress_pg") or {}
    exp_pos = int(probe.get("expected_position_ms", 43000))
    exp_ver = int(probe.get("expected_new_version", 8))

    for label, rec in (("PUT", put_res), ("GET", get_res), ("PG", pg_res)):
        _require(
            isinstance(rec, dict)
            and rec.get("profileId") == probe.get("profile_id", "demo")
            and rec.get("episodeId") == probe.get("episode_id", 17)
            and rec.get("positionMs") == exp_pos
            and rec.get("version") == exp_ver,
            CATEGORY_DEPENDENCY,
            "POST_RESTORE_WRITE_VERIFY_FAILED",
            f"post-restore {label} progress verification failed",
            {"stage": label},
        )

    room_probe = probe.get("room_reconnect")
    if room_probe is not None:
        _require(
            isinstance(room_probe, dict)
            and bool(room_probe.get("reconnected_within_original_grace", False))
            and room_probe.get("room_code") == room_probe.get("expected_room_code")
            and room_probe.get("initial_position_ms") == room_probe.get("expected_frozen_position_ms")
            and room_probe.get("initial_is_playing") is False
            and bool(room_probe.get("playback_resumed_ok", False)),
            CATEGORY_DEPENDENCY,
            "WATCH_PARTY_RECONNECT_FAILED",
            "watch-party room reconnect or frozen state continuity failed",
        )
        _require(
            not room_probe.get("ttl_extended_by_recovery", False)
            and not room_probe.get("expired_room_resurrected", False),
            CATEGORY_CONFLICT,
            "FORBIDDEN_ROOM_TTL_OR_RESURRECTION",
            "room reconnect relied on forbidden TTL extension or expired-room resurrection",
        )

    new_writes = bool(probe.get("new_writes_observed_after_reopen", False))
    return {
        "ok": True,
        "verified_version": exp_ver,
        "verified_position_ms": exp_pos,
        "compensation_permit_invalidated": new_writes,
    }


def evaluate_conditional_rollback(state: Dict[str, Any]) -> Dict[str, Any]:
    """Decide whether single-service API rollback is safe & authorized, or freeze for forward-fix."""
    if state.get("allow_data_volume_restore") is not False:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_PERMISSION,
            "code": "DATA_VOLUME_RESTORE_FORBIDDEN",
            "reason": "single-service recovery must never restore data volumes or roll back database",
            "preserve_evidence": True,
        }
    if state.get("failure_confirmed") is not True:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_UNKNOWN,
            "code": "FAILURE_NOT_CONFIRMED",
            "reason": "cannot initiate rollback while failure state is unconfirmed; query first",
            "preserve_evidence": True,
        }
    if state.get("permit_valid") is not True or state.get("allowed_rollback") is not True:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_PERMISSION,
            "code": "ROLLBACK_NOT_AUTHORIZED",
            "reason": "recovery permit expired/revoked or does not authorize rollback",
            "preserve_evidence": True,
        }
    if state.get("lock_held_by_this_op") is not True:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_CONFLICT,
            "code": "LOCK_NOT_HELD",
            "reason": "shared mutex must be re-acquired before rollback",
            "preserve_evidence": True,
        }
    if state.get("external_takeover") is not False or state.get("newer_deployment_completed") is not False:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_CONFLICT,
            "code": "EXTERNAL_TAKEOVER",
            "reason": "external writer or newer deployment took over; refusing to overwrite newer state",
            "preserve_evidence": True,
        }
    if state.get("new_writes_after_reopen") is not False:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_CONFLICT,
            "code": "NEW_WRITES_AFTER_REOPEN",
            "reason": "new writes occurred after reopening ingress; old compensation permit cannot be applied",
            "preserve_evidence": True,
        }
    if not (
        state.get("current_instance_present") is True
        and state.get("current_instance_owned_by_this_op") is True
        and state.get("current_config_owned_by_this_op") is True
    ):
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_CONFLICT,
            "code": "OWNERSHIP_UNKNOWN",
            "reason": "current instance or persistent config missing or ownership unverified",
            "preserve_evidence": True,
        }
    if state.get("original_image_still_compatible") is not True:
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_MATERIAL,
            "code": "ORIGINAL_IMAGE_INCOMPATIBLE",
            "reason": "original image is no longer compatible with current data/OTA; freeze for forward-fix",
            "preserve_evidence": True,
        }
    if (type(state.get("rollback_attempts")) is not int or state["rollback_attempts"] != 0
            or state.get("previous_rollback_failed") is not False):
        return {
            "allow_rollback": False,
            "action": "freeze_for_forward_fix",
            "category": CATEGORY_DEPENDENCY,
            "code": "ROLLBACK_EXHAUSTED_NO_LOOP",
            "reason": "rollback already attempted or failed; freezing for forward-fix without retry loop",
            "preserve_evidence": True,
        }

    return {
        "allow_rollback": True,
        "action": "rollback_api_only",
        "repeat_full_verification": True,
        "preserve_other_services_and_volumes": True,
    }


def resolve_interrupted_operation(state: Dict[str, Any]) -> Dict[str, Any]:
    """Handle two-phase interruptions, post-switch disconnects, stale callbacks, and newer deploys."""
    op_id = state.get("operation_id")

    # 1. Late / duplicate / wrong-target callback filtering
    callback = state.get("callback")
    if isinstance(callback, dict):
        cb_id = callback.get("callback_id")
        seen = set(state.get("seen_callback_ids") or [])
        if cb_id in seen:
            return {
                "action": "ignore_callback",
                "reason": "duplicate callback ignored",
                "overwrite_count": 0,
                "replay_write": False,
            }
        if (
            callback.get("operation_id") != op_id
            or callback.get("service") != REQUIRED_SERVICE
            or callback.get("host_id") != state.get("host_id")
            or (
                state.get("current_container_id")
                and callback.get("target_instance_id") != state.get("current_container_id")
            )
        ):
            return {
                "action": "ignore_callback",
                "reason": "late or wrong-target callback ignored",
                "overwrite_count": 0,
                "replay_write": False,
            }

    # 2. Newer deployment already completed -> zero writes from old attempt
    if state.get("newer_deployment_completed", False) or state.get("external_takeover", False):
        return {
            "action": "freeze_preserve_newer_deploy",
            "reason": "newer deployment already completed; old attempt performs zero overwrites",
            "overwrite_count": 0,
            "replay_write": False,
            "restart_container": False,
        }

    # 3. Phase-1 interruption: persistent config written while container untouched
    if state.get("env_written", False) and state.get("container_unchanged", False):
        if (
            state.get("lock_held_by_this_op", False)
            and state.get("permit_valid", False)
            and state.get("current_config_matches_this_op", False)
        ):
            return {
                "action": "restore_original_config_only",
                "reason": "container untouched after config write; safely restoring original .env without restarting container",
                "overwrite_count": 0,
                "replay_write": False,
                "restart_container": False,
            }
        return {
            "action": "query_only_freeze",
            "reason": "cannot prove lock, authorization, or config ownership for phase-1 restore",
            "overwrite_count": 0,
            "replay_write": False,
            "restart_container": False,
        }

    # 4. Phase-2 interruption / post-switch disconnect
    if state.get("disconnected_after_switch", False) or state.get("remote_result_unknown", False):
        if (
            state.get("target_local_image_id") and state.get("expected_target_env_sha256")
            and state.get("observed_container_image_id") == state.get("target_local_image_id")
            and state.get("observed_env_sha256") == state.get("expected_target_env_sha256")
            and state.get("observed_container_owned_by_this_op", False)
        ):
            return {
                "action": "confirm_existing_switch_readonly",
                "reason": "read-only inspection proved switch already took effect; completing confirmation without replay",
                "overwrite_count": 0,
                "replay_write": False,
            }
        return {
            "action": "query_only_no_replay",
            "reason": "remote outcome unknown; read-only query only and zero write replay",
            "overwrite_count": 0,
            "replay_write": False,
        }

    # 5. Revocation / cancellation / force-stop while idle or waiting
    if state.get("revoked_or_cancelled", False):
        return {
            "action": "stop_new_ops_keep_record_queryable",
            "reason": "recovery revoked/cancelled; blocking new mutations while preserving original record and other platforms",
            "overwrite_count": 0,
            "replay_write": False,
            "record_queryable": True,
        }

    return {
        "action": "no_interruption_action",
        "reason": "no interruption state active",
        "overwrite_count": 0,
        "replay_write": False,
    }


class RecoveryResourceScope:
    """Scoped lifecycle tracker that cleans ONLY resources owned by this recovery operation."""

    def __init__(self, operation_id: str) -> None:
        self.operation_id = operation_id
        self._temp_paths: List[Path] = []
        self._closables: List[Any] = []
        self._processes: List[Any] = []
        self._lock_handles: List[Any] = []
        self._preserved_paths: List[Path] = []
        self.cleanup_receipt: Dict[str, Any] = {}

    def register_temp_path(self, path: Path) -> Path:
        p = Path(path)
        self._temp_paths.append(p)
        return p

    def register_preserved_path(self, path: Path) -> Path:
        p = Path(path)
        self._preserved_paths.append(p)
        return p

    def register_closable(self, obj: Any) -> Any:
        self._closables.append(obj)
        return obj

    def register_process(self, proc: Any) -> Any:
        self._processes.append(proc)
        return proc

    def register_lock(self, lock_obj: Any) -> Any:
        self._lock_handles.append(lock_obj)
        return lock_obj

    def cleanup(self) -> Dict[str, Any]:
        closed_handles = 0
        terminated_procs = 0
        removed_temps: List[str] = []
        locks_released = 0
        preserved_set = {p.resolve() for p in self._preserved_paths if p.exists()}

        for proc in self._processes:
            try:
                if proc.poll() is None:
                    proc.terminate()
                    try:
                        proc.wait(timeout=3)
                    except Exception:
                        proc.kill()
                    terminated_procs += 1
            except Exception:
                pass
        self._processes.clear()

        for obj in self._closables:
            try:
                obj.close()
                closed_handles += 1
            except Exception:
                pass
        self._closables.clear()

        for path in self._temp_paths:
            try:
                if path.exists() and path.resolve() in preserved_set:
                    continue
                if path.is_dir() and not path.is_symlink():
                    shutil.rmtree(path)
                    removed_temps.append(str(path))
                elif path.exists() or path.is_symlink():
                    path.unlink()
                    removed_temps.append(str(path))
            except OSError:
                pass
        self._temp_paths.clear()

        for lock_obj in self._lock_handles:
            try:
                if hasattr(lock_obj, "release"):
                    lock_obj.release()
                else:
                    try:
                        import fcntl
                        fcntl.flock(lock_obj.fileno(), fcntl.LOCK_UN)
                    except Exception:
                        pass
                    lock_obj.close()
                locks_released += 1
            except Exception:
                pass
        self._lock_handles.clear()

        self.cleanup_receipt = {
            "operation_id": self.operation_id,
            "closed_handles": closed_handles,
            "terminated_processes": terminated_procs,
            "removed_temp_paths": removed_temps,
            "locks_released": locks_released,
            "preserved_paths": [str(p) for p in self._preserved_paths],
        }
        return self.cleanup_receipt

    def __enter__(self) -> "RecoveryResourceScope":
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> bool:
        self.cleanup()
        return False


# ---------------------------------------------------------------------------
# 7. Existing Workflow Protection & Dependency Isolation Checks (V-1.a / V-2.a)
# ---------------------------------------------------------------------------


def verify_existing_workflow_boundaries(repo_root: Path) -> Dict[str, Any]:
    """Read-only check confirming existing main-branch ECS deploy and Android skip boundaries remain intact."""
    root = Path(repo_root)
    deploy_wf = (root / ".github/workflows/deploy-backend.yml").read_text(encoding="utf-8")
    compose_ecs = (root / "deploy/docker-compose.ecs.yml").read_text(encoding="utf-8")

    _require(
        "delivery_guard.py ecs" in deploy_wf,
        CATEGORY_MATERIAL,
        "ECS_PREFLIGHT_GUARD_MISSING",
        "deploy-backend.yml must retain delivery_guard.py ecs preflight",
    )
    _require(
        "environment: ecs-production" in deploy_wf and "needs: preflight" in deploy_wf,
        CATEGORY_MATERIAL,
        "ECS_ENVIRONMENT_GATE_MISSING",
        "deploy-backend.yml must retain protected ecs-production environment and preflight dependency",
    )
    _require(
        "group: deploy-backend-ecs" in deploy_wf,
        CATEGORY_MATERIAL,
        "ECS_CONCURRENCY_MISSING",
        "deploy-backend.yml must retain deploy-backend-ecs concurrency lock",
    )
    _require(
        "KIRASTREAM_IMAGE" in compose_ecs and "  api:" in compose_ecs,
        CATEGORY_MATERIAL,
        "ECS_COMPOSE_API_MISSING",
        "deploy/docker-compose.ecs.yml must retain KIRASTREAM_IMAGE-backed api service",
    )

    return {
        "ok": True,
        "ecs_preflight_guarded": True,
        "ecs_environment_protected": True,
        "cross_platform_dispatch_added": any(marker in deploy_wf for marker in (
            "gh workflow run", "/dispatches", "repository-dispatch@", "workflow-dispatch@",
        )),
    }


def check_dependency_isolation(env_availability: Dict[str, Any]) -> Dict[str, Any]:
    """Verify missing optional client envs do not block API recovery preflight, while missing API host/service fails early."""
    _require(
        isinstance(env_availability, dict),
        CATEGORY_MATERIAL,
        "INVALID_ENV_AVAILABILITY",
        "env_availability must be a JSON object",
    )
    missing_optional = [
        name
        for name in ("android", "ios", "macos", "windows", "web")
        if not env_availability.get(f"{name}_env_ready", True)
    ]
    if not env_availability.get("api_host_ready", False):
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "API_HOST_MISSING",
            "designated API host is unavailable; failing before any configuration change without implicit creation",
            {"config_writes": 0, "implicit_creates": 0, "missing_optional_client_envs": missing_optional},
        )
    if not env_availability.get("api_service_ready", False):
        raise RecoveryError(
            CATEGORY_MATERIAL,
            "API_SERVICE_MISSING",
            "designated API service is unavailable; failing before any configuration change without implicit creation",
            {"config_writes": 0, "implicit_creates": 0, "missing_optional_client_envs": missing_optional},
        )
    return {
        "ok": True,
        "preflight_allowed": True,
        "missing_optional_client_envs": missing_optional,
        "config_writes": 0,
        "implicit_creates": 0,
    }


# ---------------------------------------------------------------------------
# 8. Live Host Inspection & HTTP Probing Helpers (for Step 3 CLI Drills)
# ---------------------------------------------------------------------------


def audit_snapshot_files(data_dir: Path) -> Dict[str, Dict[str, Any]]:
    """Inspect /data/danmakus.json and /data/sync.json existence, inode, mtime_ns, and SHA-256."""
    base = Path(data_dir)
    result: Dict[str, Dict[str, Any]] = {}
    for name in SNAPSHOT_FILENAMES:
        fp = base / name
        if fp.is_file() and not fp.is_symlink():
            st = fp.stat()
            result[name] = {
                "exists": True,
                "size": st.st_size,
                "inode": st.st_ino,
                "mtime_ns": st.st_mtime_ns,
                "sha256": sha256_file(fp),
            }
        else:
            result[name] = {
                "exists": False,
                "size": 0,
                "inode": None,
                "mtime_ns": None,
                "sha256": None,
            }
    return result


class _NoProbeRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def _http_get_json(
    url: str,
    *,
    headers: Optional[Dict[str, str]] = None,
    timeout: int = 5,
) -> Tuple[int, Any]:
    req = Request(url, headers=headers or {}, method="GET")
    try:
        with closing(build_opener(ProxyHandler({}), _NoProbeRedirect()).open(req, timeout=timeout)) as resp:
            status = getattr(resp, "status", resp.getcode())
            raw = resp.read().decode("utf-8")
            return status, json.loads(raw)
    except HTTPError as exc:
        with closing(exc):
            body = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(body)
        except ValueError:
            parsed = {"raw_error": True}
        return exc.code, parsed
    except (URLError, OSError, ValueError) as exc:
        raise RecoveryError(
            CATEGORY_DEPENDENCY,
            "HTTP_PROBE_FAILED",
            f"HTTP probe failed for endpoint path",
            {"error_type": type(exc).__name__},
        ) from exc


def probe_live_api(
    base_url: str,
    *,
    admin_token: str = "",
    sync_profile_id: str = "demo",
    sync_episode_id: int = 17,
    timeout: int = 5,
) -> Dict[str, Any]:
    """Execute live read-only probes against a running KiraStream API container."""
    root = base_url.rstrip("/")
    hz_status, hz_body = _http_get_json(f"{root}/healthz", timeout=timeout)
    ver_status, ver_body = _http_get_json(f"{root}/api/v1/app/version", timeout=timeout)
    sync_status, sync_body = _http_get_json(
        f"{root}/api/v1/sync/progress/{sync_episode_id}?profileId={sync_profile_id}",
        timeout=timeout,
    )
    cal_status, cal_body = _http_get_json(f"{root}/api/v1/catalog/calendar", timeout=timeout)
    unauth_status, _ = _http_get_json(f"{root}/api/v1/admin/overview", timeout=timeout)
    auth_headers = {"X-Admin-Token": admin_token} if admin_token else {}
    admin_status, admin_body = _http_get_json(
        f"{root}/api/v1/admin/overview", headers=auth_headers, timeout=timeout
    )
    ai_status, ai_body = _http_get_json(
        f"{root}/api/v1/admin/ai/index-status", headers=auth_headers, timeout=timeout
    )
    return {
        "healthz_status": hz_status,
        "healthz": hz_body,
        "app_version_status": ver_status,
        "app_version": ver_body,
        "sync_progress_status": sync_status,
        "sync_progress": sync_body,
        "calendar_status": cal_status,
        "calendar_probe": cal_body,
        "admin_probe": {
            "status_code": admin_status,
            "unauth_status_code": unauth_status,
            "serverVersion": admin_body.get("serverVersion") if isinstance(admin_body, dict) else None,
            "trackedProgressCount": admin_body.get("trackedProgressCount") if isinstance(admin_body, dict) else None,
            "totalDanmakus": admin_body.get("totalDanmakus") if isinstance(admin_body, dict) else None,
        },
        "vector_index_mode": ai_body.get("mode", "") if ai_status == 200 and isinstance(ai_body, dict) else "",
    }


def _docker_cmd(docker_context: Optional[str], *args: str) -> List[str]:
    cmd = ["docker"]
    if docker_context:
        cmd.extend(["--context", docker_context])
    cmd.extend(args)
    return cmd


def _inspect_compose_containers(
    compose_files: Sequence[str],
    *,
    project_name: str,
    env_file: Optional[str] = None,
    docker_context: Optional[str] = None,
    runner: Optional[Callable[..., subprocess.CompletedProcess]] = None,
) -> Dict[str, Any]:
    """Inspect running container IDs, image IDs, and mounts in a Compose project."""
    run_fn = runner or subprocess.run
    ps_cmd = _docker_cmd(docker_context, "compose", "--project-name", project_name)
    if env_file:
        ps_cmd.extend(["--env-file", env_file])
    for f in compose_files:
        ps_cmd.extend(["-f", f])
    ps_cmd.extend(["ps", "-q"])

    proc = run_fn(ps_cmd, capture_output=True, text=True, timeout=20)
    if proc.returncode != 0:
        raise RecoveryError(
            CATEGORY_DEPENDENCY,
            "DOCKER_COMPOSE_PS_FAILED",
            "failed to query containers in Compose project",
            {"returncode": proc.returncode},
        )
    cids = [line.strip() for line in proc.stdout.splitlines() if line.strip()]
    if not cids:
        return {"api_containers": [], "other_containers": {}, "mounts": {}, "volumes": {}, "networks": {}}

    insp = run_fn(
        _docker_cmd(docker_context, "inspect", *cids),
        capture_output=True,
        text=True,
        timeout=20,
    )
    if insp.returncode != 0:
        raise RecoveryError(
            CATEGORY_DEPENDENCY,
            "DOCKER_INSPECT_FAILED",
            "docker inspect failed for Compose containers",
            {"returncode": insp.returncode},
        )
    items = json.loads(insp.stdout)
    api_containers: List[Dict[str, Any]] = []
    other_containers: Dict[str, Dict[str, Any]] = {}
    mounts: Dict[str, Any] = {}
    volumes: Dict[str, Any] = {}
    networks: Dict[str, Any] = {}

    for item in items:
        labels = (item.get("Config") or {}).get("Labels") or {}
        service = labels.get("com.docker.compose.service", "")
        cid = item.get("Id", "")
        image_id = item.get("Image", "")
        net_map = sorted(((item.get("NetworkSettings") or {}).get("Networks") or {}).keys())
        mount_list = sorted(
            [
                {
                    "Type": m.get("Type"),
                    "Name": m.get("Name"),
                    "Source": m.get("Source"),
                    "Destination": m.get("Destination"),
                    "RW": m.get("RW"),
                }
                for m in (item.get("Mounts") or [])
            ],
            key=lambda x: str(x.get("Destination")),
        )
        vol_names = sorted(m.get("Name") for m in (item.get("Mounts") or []) if m.get("Type") == "volume" and m.get("Name"))
        if service == REQUIRED_SERVICE:
            api_containers.append({"container_id": cid, "image_id": image_id})
        elif service:
            other_containers[service] = {"container_id": cid, "image_id": image_id}
        if service:
            mounts[service] = mount_list
            volumes[service] = vol_names
            networks[service] = net_map

    return {
        "api_containers": api_containers,
        "other_containers": other_containers,
        "mounts": mounts,
        "volumes": volumes,
        "networks": networks,
    }


def _inspect_local_image(
    image_ref: str,
    *,
    docker_context: Optional[str] = None,
    runner: Optional[Callable[..., subprocess.CompletedProcess]] = None,
) -> Dict[str, Any]:
    """Inspect a pre-pulled local Docker image without pulling or building."""
    run_fn = runner or subprocess.run
    proc = run_fn(
        _docker_cmd(docker_context, "image", "inspect", "--format", "{{json .}}", image_ref),
        capture_output=True,
        text=True,
        timeout=15,
    )
    if proc.returncode != 0 or not proc.stdout.strip():
        return {"present": False}
    try:
        info = json.loads(proc.stdout.splitlines()[0])
    except ValueError:
        return {"present": False}
    os_name = info.get("Os") or ""
    arch = info.get("Architecture") or ""
    variant = info.get("Variant") or ""
    platform = f"{os_name}/{arch}/{variant}" if variant else f"{os_name}/{arch}"
    return {
        "present": True,
        "local_image_id": info.get("Id", ""),
        "platform": platform,
        "repo_digests": info.get("RepoDigests") or [],
    }


def _collect_live_host_observation(
    permit: Dict[str, Any],
    compose_files: Sequence[str],
    *,
    project_name: str,
    env_file: str,
    docker_context: Optional[str] = None,
    host_id: Optional[str] = None,
    operator_principal: Optional[str] = None,
    runner: Optional[Callable[..., subprocess.CompletedProcess]] = None,
) -> Tuple[Dict[str, Any], Dict[str, Any]]:
    """Inspect live Docker Compose host state and pre-pulled images for permit binding verification."""
    env_path = Path(env_file)
    all_compose_present = all(Path(f).is_file() and not Path(f).is_symlink() for f in compose_files)
    orig_config_present = all_compose_present and env_path.is_file() and not env_path.is_symlink()
    baseline_render = render_compose_config_cli(
        compose_files,
        project_name=project_name,
        env_file=env_file,
        docker_context=docker_context,
        clean_env=True,
        runner=runner,
    )
    env_hashes = {env_path.name: sha256_file(env_path)} if env_path.is_file() else {}
    config_fp = compute_config_fingerprint(baseline_render, env_hashes)
    inspected = _inspect_compose_containers(
        compose_files,
        project_name=project_name,
        env_file=env_file,
        docker_context=docker_context,
        runner=runner,
    )
    services = sorted((baseline_render.get("services") or {}).keys())
    prepulled = {
        permit["current_image_ref"]: _inspect_local_image(
            permit["current_image_ref"], docker_context=docker_context, runner=runner
        ),
        permit["target_image_ref"]: _inspect_local_image(
            permit["target_image_ref"], docker_context=docker_context, runner=runner
        ),
    }
    identity = (runner or subprocess.run)(
        _docker_cmd(docker_context, "info", "--format", "{{.ID}}"),
        text=True, capture_output=True, timeout=10,
    )
    _require(identity.returncode == 0 and identity.stdout.strip() == host_id, CATEGORY_CONFLICT,
             "HOST_IDENTITY_MISMATCH", "Docker engine identity could not be confirmed")
    observed = {
        "host_id": host_id,
        "docker_context": docker_context,
        "compose_project": project_name,
        "operator_principal": operator_principal or str(os.geteuid()),
        "services": services,
        "api_containers": inspected["api_containers"],
        "other_containers": inspected["other_containers"],
        "mounts": inspected["mounts"],
        "volumes": inspected["volumes"],
        "networks": inspected["networks"],
        "original_config_present": orig_config_present,
        "config_fingerprint": config_fp,
        "prepulled_images": prepulled,
    }
    return observed, baseline_render


def _acquire_posix_lock(lock_file: Path, scope: RecoveryResourceScope) -> Any:
    import fcntl

    # Never create a private fallback lock when the shared writer lock is absent.
    fd = os.open(lock_file, os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK)
    fh = os.fdopen(fd, "r+")
    try:
        fcntl.flock(fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError as exc:
        fh.close()
        raise RecoveryError(
            CATEGORY_CONFLICT,
            "SHARED_LOCK_BUSY",
            "shared recovery mutex is currently held by another writer",
        ) from exc
    scope.register_lock(fh)
    return fh


# ---------------------------------------------------------------------------
# 9. CLI Entrypoints
# ---------------------------------------------------------------------------


def _emit(payload: Dict[str, Any], exit_code: int = 0) -> int:
    print(json.dumps(redact_value(payload), ensure_ascii=False, indent=2))
    return exit_code


def _cli_preflight(args: argparse.Namespace) -> int:
    permit = _read_evidence(args.permit_file)
    validated = validate_recovery_permit(permit, recovery_disabled=args.disabled, expected_repository="red060324/kirastream")
    observed, baseline_render = _collect_live_host_observation(
        permit,
        args.compose_file,
        project_name=args.project_name,
        env_file=args.env_file,
        docker_context=args.docker_context,
        host_id=args.host_id,
    )
    host_res = verify_target_host_and_instance(permit, observed)
    audit = _read_evidence(args.compat_file)
    mutex = _read_evidence(args.mutex_file)
    _require(audit.get("operation_id") == mutex.get("operation_id") == validated["operation_id"],
             CATEGORY_CONFLICT, "OPERATION_DRIFT", "preflight materials belong to another operation")
    compat_res = audit_compatibility_and_snapshots(audit)
    mutex_res = verify_shared_mutex_and_entrypoint(mutex, operation_id=validated["operation_id"])
    return _emit({
        "ok": True,
        "permit": validated,
        "host": host_res,
        "compatibility": compat_res,
        "mutex": mutex_res,
        "services": sorted((baseline_render.get("services") or {}).keys()),
    })


def _cli_drain_check(args: argparse.Namespace) -> int:
    drain_state = _read_evidence(args.drain_file)
    return _emit(verify_pre_switch_drain(drain_state))


def _cli_render_check(args: argparse.Namespace) -> int:
    with RecoveryResourceScope("render-check") as scope:
        baseline = render_compose_config_cli(
            args.compose_file,
            project_name=args.project_name,
            env_file=args.env_file,
            docker_context=args.docker_context,
            clean_env=True,
        )
        override_yaml = build_override_compose(args.target_image)
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            prefix="kirastream-api-override-",
            suffix=".yml",
            delete=False,
        ) as tf:
            tf.write(override_yaml)
            override_path = Path(tf.name)
        scope.register_temp_path(override_path)

        preview = render_compose_config_cli(
            [*args.compose_file, str(override_path)],
            project_name=args.project_name,
            env_file=args.env_file,
            docker_context=args.docker_context,
            clean_env=True,
        )
        diff_res = verify_rendered_compose_diff(
            baseline,
            preview,
            args.target_image,
            project_name=args.project_name,
        )
    return _emit({"ok": True, "diff": diff_res, "cleanup": scope.cleanup_receipt})


def _read_evidence(path: str) -> Dict[str, Any]:
    return ota_protocol.parse(Path(path).read_text(encoding="utf-8"))


def _locked_evidence(args: argparse.Namespace, scope: RecoveryResourceScope) -> Dict[str, Any]:
    """Only disconnected rehearsals. Never impersonate the restricted ECS host entrypoint."""
    lock = Path(args.lock_file)
    _require(lock.is_file() and not lock.is_symlink(), CATEGORY_CONFLICT,
             "SHARED_LOCK_MISSING", "pre-existing shared lock required")
    _acquire_posix_lock(lock, scope)
    permit = _read_evidence(args.permit_file)
    validate_recovery_permit(permit, expected_repository="red060324/kirastream")
    _require(permit.get("isolated_drill") is True and permit.get("active") is True
             and permit.get("shared_lock") == str(lock.resolve())
             and permit.get("operator_principal") == str(os.geteuid())
             and permit.get("secret_scope") == "protected_recovery_env"
             and permit["data_scope"].get("preserve_volumes") is True,
             CATEGORY_PERMISSION, "DRILL_ONLY", "requires an active isolated-host permit and its shared lock")
    mutex = _read_evidence(args.mutex_file)
    audit = _read_evidence(args.compat_file)
    # Missing observation times are anchored once, never refreshed by a re-read.
    args.drain_read_at = datetime.now(timezone.utc).isoformat()
    drain = _read_evidence(args.drain_file)
    _require(all(e.get("operation_id") == permit["operation_id"] for e in (audit, mutex, drain))
             and mutex.get("entrypoint_mode") == "direct_controlled_host"
             and mutex.get("freeze_active") is True
             and mutex.get("legacy_bypass_possible") is False
             and all(mutex.get(k) is False for k in ("deploy_workflow_active", "deploy_syncing_compose",
                                                       "ota_writer_active", "manual_writer_active")),
             CATEGORY_CONFLICT, "WRITERS_NOT_FROZEN", "recheck operation, freeze and writer drain")
    verify_shared_mutex_and_entrypoint(mutex, operation_id=permit["operation_id"])
    audit_compatibility_and_snapshots(audit)
    verify_pre_switch_drain({"observed_at": args.drain_read_at, **drain})
    args.evidence = (mutex, audit, drain)
    return permit


def _check_drill_target(args, permit, observed, rendered):
    networks = rendered.get("networks", {})
    _require(networks and all(n.get("internal") is True and not n.get("external") for n in networks.values())
             and not rendered["services"]["api"].get("network_mode"),
             CATEGORY_PERMISSION, "ISOLATION_REQUIRED", "only internal rehearsal networks are supported")
    ota = args.evidence[1]["ota"]
    service = rendered["services"]["api"]
    mode = service.get("environment", {}).get("KIRASTREAM_OTA_MODE", "env")
    if mode == "env" and ota["active_host_mode"] == "legacy_env":
        return
    _require(mode == "live" and ota["active_host_mode"] == "external_live_metadata",
             CATEGORY_CONFLICT, "OTA_MODE_REGRESSION", "effective OTA mode differs from rehearsal")
    mounts = {m["Destination"] for m in observed["mounts"]["api"]
              if m["Type"] == "bind" and m["RW"] is False}
    _require({"/run/kirastream-ota/state", "/run/kirastream-ota/snapshots"} <= mounts,
             CATEGORY_CONFLICT, "EXTERNAL_OTA_MOUNT_MISSING", "both protected directories must be read-only")
    cid = observed["api_containers"][0]["container_id"]

    def read_live(relative):
        proc = subprocess.run(_docker_cmd(args.docker_context, "exec", cid, "head", "-c",
                                          str(ota_protocol.MAX_BYTES + 1), "/run/kirastream-ota/" + relative),
                              capture_output=True, timeout=10)
        if proc.returncode == 0 and len(proc.stdout) <= ota_protocol.MAX_BYTES:
            return proc.stdout
        return None

    def record(relative):
        raw = read_live(relative)
        _require(bool(raw), CATEGORY_CONFLICT, "OTA_READ_FAILED", "protected OTA read failed")
        item = ota_protocol.parse(raw)
        _require(ota_store.encoded(item) == raw, CATEGORY_CONFLICT, "OTA_CHANGED", "noncanonical OTA record")
        return item

    try:
        confirmed = _stable_ota_state(record("state/state.json"))
        active = _ota_identity(record("snapshots/active.json"))
        allowed = _ota_identity(permit.get("confirmed_ota"))
        _require(confirmed == active == allowed == _confirmed_ota(ota),
                 CATEGORY_CONFLICT, "OTA_CHANGED", "divergent or stale OTA evidence")
        for suffix in (".json", ".recovery.json"):
            raw = read_live(f"snapshots/{confirmed['generation']}{suffix}")
            if raw is None or ota_store.digest(raw) != confirmed["digest"]:
                continue
            # Rebuild the canonical #89 snapshot, including all release fields and identity.
            body = ota_protocol.parse(raw)
            expected = ota_store.matches(dict(confirmed, text=body["changelog"]), confirmed)
            if expected == raw:
                return
    except (ValueError, KeyError, TypeError, RecursionError) as exc:
        raise RecoveryError(CATEGORY_CONFLICT, "OTA_CHANGED", "invalid protected OTA record") from exc
    raise RecoveryError(CATEGORY_CONFLICT, "OTA_CHANGED", "no verified copy of confirmed OTA snapshot")


def _check_replacement(inspected, before, image_id):
    instances = inspected["api_containers"]
    _require(len(instances) == 1 and instances[0]["image_id"] == image_id
             and instances[0]["container_id"] != before["api_containers"][0]["container_id"]
             and all(inspected[k] == before[k] for k in ("other_containers", "mounts", "volumes", "networks")),
             CATEGORY_UNKNOWN, "UNVERIFIED_REPLACEMENT", "freeze and inspect the operation before continuing")


def _replace_api(args, permit, before, config_fp, image_id, rollback=None):
    # Phase two is independently interruptible. A changed permit, identity or
    # drain record leaves the original container alone for read-only resolution.
    _recheck_before_write(args, permit, dict(before, config_fingerprint=config_fp))
    if rollback is not None:
        _require(ota_store.encoded(_read_evidence(args.state_file)) == ota_store.encoded(rollback), CATEGORY_CONFLICT,
                 "OPERATION_DRIFT", "rollback authorization changed before restart")
    options = dict(project_name=args.project_name, env_file=args.env_file, docker_context=args.docker_context)
    command = build_single_service_up_command(args.compose_file, **options)
    result = subprocess.run(command, capture_output=True, text=True, env=_compose_environment(), timeout=120)
    _require(result.returncode == 0, CATEGORY_UNKNOWN, "COMPOSE_UP_FAILED",
             "freeze and inspect the running instance, do not replay the write")
    inspected = _inspect_compose_containers(args.compose_file, **options)
    _check_replacement(inspected, before, image_id)
    return command, inspected


def _cli_switch(args: argparse.Namespace) -> int:
    with RecoveryResourceScope("switch") as scope:
        permit = _locked_evidence(args, scope)
        op_id = permit["operation_id"]
        observed, baseline = _collect_live_host_observation(
            permit, args.compose_file, project_name=args.project_name, env_file=args.env_file,
            docker_context=args.docker_context, host_id=args.host_id,
        )
        host_res = verify_target_host_and_instance(permit, observed)
        _require(baseline["services"]["api"]["image"] == permit["current_image_ref"],
                 CATEGORY_CONFLICT, "ORIGINAL_IMAGE_DRIFT", "persistent image differs from original")
        _check_drill_target(args, permit, observed, baseline)

        override_yaml = build_override_compose(permit["target_image_ref"])
        with tempfile.NamedTemporaryFile(
            mode="w",
            encoding="utf-8",
            prefix="kirastream-api-override-",
            suffix=".yml",
            delete=False,
        ) as tf:
            tf.write(override_yaml)
            override_path = Path(tf.name)
        scope.register_temp_path(override_path)

        preview = render_compose_config_cli(
            [*args.compose_file, str(override_path)],
            project_name=args.project_name,
            env_file=args.env_file,
            docker_context=args.docker_context,
            clean_env=True,
        )
        verify_rendered_compose_diff(
            baseline,
            preview,
            permit["target_image_ref"],
            project_name=args.project_name,
        )

        _recheck_before_write(args, permit, observed)
        env_receipt = update_persistent_image_env(
            Path(args.env_file),
            permit["target_image_ref"],
            backup_dir=Path(args.backup_dir) if args.backup_dir else None,
            operation_id=op_id,
        )
        if env_receipt.get("backup_path"):
            scope.register_preserved_path(Path(env_receipt["backup_path"]))

        clean_post = render_compose_config_cli(
            args.compose_file,
            project_name=args.project_name,
            env_file=args.env_file,
            docker_context=args.docker_context,
            clean_env=True,
        )
        verify_clean_render_matches_preview(preview, clean_post, permit["target_image_ref"])

        switched_fp = compute_config_fingerprint(preview, {Path(args.env_file).name: env_receipt["updated_sha256"]})
        up_cmd, inspected = _replace_api(args, permit, observed, switched_fp, permit["target_local_image_id"])
    return _emit({
        "ok": True,
        "operation_id": op_id,
        "previous_container_id": host_res["api_container_id"],
        "command": up_cmd,
        "env_update": env_receipt,
        "switched_config_fingerprint": switched_fp,
        "containers": inspected,
        "cleanup": scope.cleanup_receipt,
    })


def _cli_verify(args: argparse.Namespace) -> int:
    expected = _read_evidence(args.expected_file)
    parse_immutable_image_ref(expected.get("expected_image_ref"))
    _require(all(expected.get(key) for key in ("previous_container_id", "baseline_other_containers",
                 "baseline_mounts", "baseline_volumes", "baseline_networks", "calendar_unique_marker",
                 "sync_progress", "release_record")) and expected.get("require_admin_auth") is True,
             CATEGORY_MATERIAL, "INCOMPLETE_BASELINE", "verification needs an independent baseline")
    inspected = _inspect_compose_containers(
        args.compose_file,
        project_name=args.project_name,
        env_file=args.env_file,
        docker_context=args.docker_context,
    )
    _require(
        len(inspected["api_containers"]) == 1,
        CATEGORY_DEPENDENCY,
        "API_INSTANCE_NOT_UNIQUE",
        "expected exactly one api container during verification",
    )
    api_info = inspected["api_containers"][0]
    logs_proc = subprocess.run(
        _docker_cmd(args.docker_context, "logs", api_info["container_id"]),
        capture_output=True,
        text=True,
        timeout=20,
    )
    startup_logs = (logs_proc.stdout or "") + "\n" + (logs_proc.stderr or "")
    clean_render = render_compose_config_cli(
        args.compose_file,
        project_name=args.project_name,
        env_file=args.env_file,
        docker_context=args.docker_context,
        clean_env=True,
    )
    rendered_img = clean_render.get("services", {}).get(REQUIRED_SERVICE, {}).get("image")
    live_probes = probe_live_api(
        args.base_url,
        admin_token=os.environ.get(args.admin_token_env, "") if args.admin_token_env else "",
        sync_profile_id=expected.get("sync_progress", {}).get("profileId", "demo"),
        sync_episode_id=int(expected.get("sync_progress", {}).get("episodeId", 17)),
    )
    _require(all(live_probes[key] == 200 for key in ("healthz_status", "app_version_status",
                 "sync_progress_status", "calendar_status")), CATEGORY_DEPENDENCY,
             "PROBE_STATUS_FAILED", "successful status required on each probe")
    cal = live_probes["calendar_probe"]
    if isinstance(cal, dict):
        cal["redis_hit_verified_for_instance"] = bool(args.redis_hit_verified)

    observed = {
        "api_container_id": api_info["container_id"],
        "api_image_id": api_info["image_id"],
        "other_containers": inspected["other_containers"],
        "volumes": inspected["volumes"],
        "mounts": inspected["mounts"],
        "networks": inspected["networks"],
        "persistent_render_matches": rendered_img == expected.get("expected_image_ref"),
        "logs_instance_id": api_info["container_id"],
        "startup_logs": startup_logs,
        "healthz": live_probes["healthz"],
        "app_version": live_probes["app_version"],
        "sync_progress": live_probes["sync_progress"],
        "calendar_probe": cal,
        "admin_probe": live_probes["admin_probe"],
        "vector_index_mode": live_probes["vector_index_mode"],
    }
    res = verify_switched_api(expected, observed)
    final = _inspect_compose_containers(
        args.compose_file, project_name=args.project_name, env_file=args.env_file, docker_context=args.docker_context,
    )
    _require(final == inspected, CATEGORY_UNKNOWN, "STALE_INSTANCE_LOGS", "instance changed during probes")
    return _emit(res)


def _recheck_before_write(args, permit, observed):
    current = _read_evidence(args.permit_file)
    validate_recovery_permit(current, expected_repository="red060324/kirastream")
    latest, rendered = _collect_live_host_observation(
        permit, args.compose_file, project_name=args.project_name, env_file=args.env_file,
        docker_context=args.docker_context, host_id=args.host_id,
    )
    inputs = tuple(_read_evidence(path) for path in (args.mutex_file, args.compat_file, args.drain_file))
    # Dict equality alone conflates booleans, ints and floats in fresh evidence.
    _require(ota_store.encoded((current, latest, inputs)) == ota_store.encoded((permit, observed, args.evidence)),
             CATEGORY_CONFLICT,
             "OPERATION_DRIFT", "permit or running state changed while preparing write")
    _check_drill_target(args, permit, latest, rendered)
    verify_pre_switch_drain({"observed_at": args.drain_read_at, **inputs[2]})


def _cli_rollback(args: argparse.Namespace) -> int:
    with RecoveryResourceScope("rollback") as scope:
        permit = _locked_evidence(args, scope)
        state = _read_evidence(args.state_file)
        decision = evaluate_conditional_rollback(state)
        if not decision["allow_rollback"]:
            return _emit(decision, exit_code=2)
        _require(all(state.get(key) is True for key in (
                     "failure_confirmed", "permit_valid", "allowed_rollback", "lock_held_by_this_op",
                     "current_instance_present", "current_instance_owned_by_this_op",
                     "current_config_owned_by_this_op", "original_image_still_compatible"))
                 and all(state.get(key) is False for key in (
                     "external_takeover", "newer_deployment_completed", "new_writes_after_reopen",
                     "previous_rollback_failed", "allow_data_volume_restore"))
                 and permit["allowed_rollback"] and state["operation_id"] == permit["operation_id"]
                 and type(state.get("rollback_attempts")) is int and state["rollback_attempts"] == 0,
                 CATEGORY_PERMISSION,
                 "ROLLBACK_NOT_AUTHORIZED", "rollback must belong to this operation")
        observed, baseline = _collect_live_host_observation(
            permit, args.compose_file, project_name=args.project_name, env_file=args.env_file,
            docker_context=args.docker_context, host_id=args.host_id,
        )
        original = render_compose_config_cli(args.compose_file, project_name=args.project_name,
                                             env_file=args.backup_file, docker_context=args.docker_context,
                                             clean_env=True)
        verify_rendered_compose_diff(original, baseline, permit["target_image_ref"], project_name=args.project_name)
        original_fp = compute_config_fingerprint(original, {Path(args.env_file).name: sha256_file(Path(args.backup_file))})
        _require(original_fp == permit["config_fingerprint"]
                 and original["services"]["api"]["image"] == permit["current_image_ref"],
                 CATEGORY_CONFLICT, "ORIGINAL_CONFIG_DRIFT", "backup or Compose differs from original")
        switched = dict(permit, current_container_id=state["switched_container_id"],
                        current_local_image_id=permit["target_local_image_id"],
                        current_image_ref=permit["target_image_ref"],
                        target_local_image_id=permit["current_local_image_id"],
                        target_image_ref=permit["current_image_ref"],
                        config_fingerprint=state["switched_config_fingerprint"])
        verify_target_host_and_instance(switched, observed)
        _recheck_before_write(args, permit, observed)
        _require(ota_store.encoded(_read_evidence(args.state_file)) == ota_store.encoded(state), CATEGORY_CONFLICT,
                 "OPERATION_DRIFT", "rollback authorization changed during verification")
        restore_res = restore_persistent_image_env(
            Path(args.env_file),
            Path(args.backup_file),
            expected_current_sha256=state["expected_current_env_sha256"],
            expected_original_sha256=state["expected_original_env_sha256"],
        )
        up_cmd, inspected = _replace_api(args, permit, observed, original_fp,
                                         permit["current_local_image_id"], state)
    return _emit({
        "ok": True,
        "decision": decision,
        "env_restore": restore_res,
        "command": up_cmd,
        "cleanup": scope.cleanup_receipt,
    })


def _cli_audit_snapshots(args: argparse.Namespace) -> int:
    return _emit({"ok": True, "snapshots": audit_snapshot_files(Path(args.data_dir))})


def _cli_validate_permit(args: argparse.Namespace) -> int:
    permit = _read_evidence(args.permit_file)
    return _emit(validate_recovery_permit(permit, recovery_disabled=args.disabled))


def _cli_query_op(args: argparse.Namespace) -> int:
    state = _read_evidence(args.state_file)
    return _emit({
        "ok": True,
        "read_only": True,
        "operation_id": state.get("operation_id"),
        "resolution": resolve_interrupted_operation(state),
    })


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="api_recovery.py",
        description="KiraStream API single-service recovery verifier and controlled execution CLI.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_permit = sub.add_parser("validate-permit", help="Validate an independent API recovery permit JSON")
    p_permit.add_argument("--permit-file", required=True)
    p_permit.add_argument("--disabled", action="store_true")
    p_permit.set_defaults(func=_cli_validate_permit)

    p_pre = sub.add_parser("preflight", help="Validate permit and live Docker Compose host/image bindings")
    p_pre.add_argument("--permit-file", required=True)
    p_pre.add_argument("-f", "--compose-file", action="append", required=True)
    p_pre.add_argument("--project-name", required=True)
    p_pre.add_argument("--env-file", required=True)
    p_pre.add_argument("--host-id", required=True)
    p_pre.add_argument("--docker-context", required=True)
    p_pre.add_argument("--compat-file", required=True)
    p_pre.add_argument("--mutex-file", required=True)
    p_pre.add_argument("--disabled", action="store_true")
    p_pre.set_defaults(func=_cli_preflight)

    p_drain = sub.add_parser("drain-check", help="Verify pre-switch danmaku archival and watch-party room freeze drain")
    p_drain.add_argument("--drain-file", required=True)
    p_drain.set_defaults(func=_cli_drain_check)

    p_render = sub.add_parser("render-check", help="Preview single-service override Compose diff")
    p_render.add_argument("-f", "--compose-file", action="append", required=True)
    p_render.add_argument("--project-name", required=True)
    p_render.add_argument("--env-file", required=True)
    p_render.add_argument("--target-image", required=True)
    p_render.add_argument("--docker-context", default=None)
    p_render.set_defaults(func=_cli_render_check)

    p_switch = sub.add_parser("switch", help="Atomically update .env and switch only services.api")
    p_switch.add_argument("--permit-file", required=True)
    p_switch.add_argument("-f", "--compose-file", action="append", required=True)
    p_switch.add_argument("--project-name", required=True)
    p_switch.add_argument("--env-file", required=True)
    p_switch.add_argument("--backup-dir", required=True)
    p_switch.set_defaults(func=_cli_switch)

    p_verify = sub.add_parser("verify", help="Deeply verify running api container, dependencies, and read-only contracts")
    p_verify.add_argument("-f", "--compose-file", action="append", required=True)
    p_verify.add_argument("--project-name", required=True)
    p_verify.add_argument("--env-file", required=True)
    p_verify.add_argument("--expected-file", required=True)
    p_verify.add_argument("--base-url", required=True)
    p_verify.add_argument("--admin-token-env", default="KIRASTREAM_ADMIN_TOKEN")
    p_verify.add_argument("--redis-hit-verified", action="store_true")
    p_verify.add_argument("--docker-context", default=None)
    p_verify.set_defaults(func=_cli_verify)

    p_rb = sub.add_parser("rollback", help="Conditionally roll back only services.api and .env if safe")
    p_rb.add_argument("--state-file", required=True)
    p_rb.add_argument("-f", "--compose-file", action="append", required=True)
    p_rb.add_argument("--project-name", required=True)
    p_rb.add_argument("--env-file", required=True)
    p_rb.add_argument("--backup-file", required=True)
    p_rb.add_argument("--permit-file", required=True)
    for writer in (p_switch, p_rb):
        for option in ("host-id", "drain-file", "lock-file", "docker-context", "compat-file", "mutex-file"):
            writer.add_argument("--" + option, required=True)
    p_rb.set_defaults(func=_cli_rollback)

    p_snap = sub.add_parser("audit-snapshots", help="Inspect /data/danmakus.json and /data/sync.json digests")
    p_snap.add_argument("--data-dir", required=True)
    p_snap.set_defaults(func=_cli_audit_snapshots)

    p_query = sub.add_parser("query-op", help="Read-only query and resolution for an interrupted recovery operation")
    p_query.add_argument("--state-file", required=True)
    p_query.set_defaults(func=_cli_query_op)

    return parser


def main(argv: Optional[Sequence[str]] = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return args.func(args)
    except RecoveryError as exc:
        return _emit(exc.to_dict(), exit_code=1)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, subprocess.SubprocessError):
        return _emit({"ok": False, "code": "UNVERIFIED_OPERATION", "action": "query_only_no_replay"}, 1)


if __name__ == "__main__":
    raise SystemExit(main())
