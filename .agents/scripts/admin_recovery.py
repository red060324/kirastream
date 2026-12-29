"""Admin single-service manual recovery verifier, static asset & overview prober, and controlled replacement engine.

Pure Python 3.9+ stdlib implementation for KiraStream delivery unit `20261228-admin-service-recovery`.
Supports both offline/localhost verification tests and real isolated Docker Compose host drills.
"""
from __future__ import annotations

import argparse
import copy
from datetime import datetime, timezone
import gzip
import hashlib
from html.parser import HTMLParser
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zlib


ADMIN_SERVICE_NAME = "admin"
OVERVIEW_PATH = "/api/v1/admin/overview"
ADMIN_OVERVIEW_NUMERIC_FIELDS = (
    "activeRooms",
    "onlineConnections",
    "totalDanmakus",
    "filterWordCount",
    "trackedProgressCount",
    "fingerprintCount",
)
ADMIN_OVERVIEW_VERSION_FIELD = "serverVersion"
ADMIN_AUTH_POLICIES = ("token", "tokenless", "login_layer")
PERMIT_TYPE_ADMIN_RECOVERY = "admin_recovery"
FORBIDDEN_SUBSTITUTE_PERMIT_TYPES = frozenset(
    {
        "api_deploy",
        "ecs_deploy",
        "backend_deploy",
        "web_deploy",
        "android_release",
        "ios_release",
        "macos_release",
        "windows_release",
        "ota_live_metadata",
        "delivery_queue_isolation",
    }
)
REQUIRED_PERMIT_FIELDS = (
    "host_id",
    "docker_context",
    "compose_project",
    "service",
    "current_container_id",
    "admin_origin",
    "proxy_mapping",
    "expected_api_origin",
    "current_image_ref",
    "current_local_image_id",
    "target_image_ref",
    "target_local_image_id",
    "config_fingerprints",
    "trusted_static_manifest",
    "auth_policy",
    "data_scope",
    "valid_until",
    "rollback_allowed",
    "origin_sha",
    "origin_attempt",
    "operation_id",
)
ADMIN_EXTRA_AUTO_FETCH_PATHS = frozenset(
    {
        "/api/v1/admin/filter/words",
        "/api/v1/sync/history",
        "/api/v1/admin/ai/index-status",
    }
)
ADMIN_WRITE_ENDPOINTS = frozenset(
    {
        ("POST", "/api/v1/admin/filter/words"),
        ("DELETE", "/api/v1/admin/filter/words"),
        ("POST", "/api/v1/catalog/sync"),
        ("POST", "/api/v1/admin/ai/reindex"),
    }
)
WRITE_HTTP_METHODS = frozenset({"POST", "PUT", "PATCH", "DELETE"})
IGNORED_BUNDLE_ORIGINS = frozenset(
    {
        "http://www.w3.org",
        "https://www.w3.org",
        "https://react.dev",
        "https://reactjs.org",
        "https://fb.me",
    }
)
LOOPBACK_HOSTS = frozenset({"localhost", "127.0.0.1", "::1", "0.0.0.0"})
SHA256_HEX_RE = re.compile(r"^[a-f0-9]{64}$")
SHA256_PREF_RE = re.compile(r"^sha256:[a-f0-9]{64}$")
COMMIT_SHA_RE = re.compile(r"^[a-f0-9]{40}$")
REPO_SEGMENT_RE = re.compile(r"^[a-z0-9]+(?:[._-][a-z0-9]+)*$")
REGISTRY_PORT_RE = re.compile(r"^[a-z0-9.-]+(?::[0-9]{1,5})?$")
SENSITIVE_KEY_NAMES = frozenset(
    {
        "authorization",
        "x-admin-token",
        "admin_token",
        "cookie",
        "set-cookie",
        "login_session_cookie",
        "session_cookie",
        "token",
        "secret",
        "password",
        "raw_body",
        "response_body",
        "request_headers",
        "response_headers",
        "headers",
        "query_string",
        "user_data",
        "watch_history",
        "profileid",
        "screenshot_raw",
        "har",
    }
)
SENSITIVE_TEXT_PATTERNS = (
    re.compile(r"(?i)x-admin-token\s*[:=]"),
    re.compile(r"(?i)authorization\s*[:=]\s*bearer\b"),
    re.compile(r"(?i)(?:^|[\s&?;])cookie\s*[:=]"),
    re.compile(r"(?i)(?:[?&])(?:token|password|secret|profileid)="),
)


class AdminRecoveryError(RuntimeError):
    """Structured error separating identity, permission, compatibility, visibility, and unknown failures."""

    category = "unknown"

    def __init__(self, code: str, message: str, details: dict | None = None):
        super().__init__(message)
        self.code = code
        self.message = message
        self.details = sanitize_probe_report(details or {})

    def to_dict(self) -> dict:
        return {
            "ok": False,
            "category": self.category,
            "code": self.code,
            "message": self.message,
            "details": self.details,
        }


class IdentityError(AdminRecoveryError):
    category = "identity"


class AuthorizationError(AdminRecoveryError):
    category = "permission"


class CompatibilityError(AdminRecoveryError):
    category = "compatibility"


class ExternalVisibilityError(AdminRecoveryError):
    category = "external_visibility"


class UnknownStateError(AdminRecoveryError):
    category = "unknown"


class LockError(AdminRecoveryError):
    category = "permission"


class ConfigDiffError(AdminRecoveryError):
    category = "identity"


class RollbackError(AdminRecoveryError):
    category = "unknown"


def _utc_now(now: datetime | str | None = None) -> datetime:
    if now is None:
        return datetime.now(timezone.utc)
    if isinstance(now, datetime):
        return now.astimezone(timezone.utc) if now.tzinfo else now.replace(tzinfo=timezone.utc)
    if isinstance(now, str):
        return _parse_iso_utc(now)
    raise ValueError("invalid now timestamp")


def _parse_iso_utc(value: str) -> datetime:
    if not isinstance(value, str) or not value.strip():
        raise ValueError("timestamp must be a non-empty ISO-8601 string")
    raw = value.strip()
    if raw.endswith("Z"):
        raw = raw[:-1] + "+00:00"
    dt = datetime.fromisoformat(raw)
    if dt.tzinfo is None:
        raise ValueError("timestamp must include timezone offset or trailing Z")
    return dt.astimezone(timezone.utc)


def normalize_origin(url: str) -> str:
    """Validate and normalize an http(s) origin (scheme://host[:non-default-port]) with no path/query/fragment."""
    if not isinstance(url, str) or not url.strip():
        raise IdentityError("invalid_origin", "origin must be a non-empty URL string")
    parsed = urllib.parse.urlsplit(url.strip())
    if parsed.scheme not in ("http", "https"):
        raise IdentityError("invalid_origin_scheme", f"unsupported origin scheme: {parsed.scheme!r}")
    if not parsed.hostname:
        raise IdentityError("invalid_origin_host", f"origin missing hostname: {url!r}")
    if parsed.username or parsed.password:
        raise IdentityError("origin_userinfo_forbidden", "origin must not contain embedded credentials")
    if parsed.path not in ("", "/") or parsed.query or parsed.fragment:
        raise IdentityError("origin_extra_components", f"origin must not include path, query, or fragment: {url!r}")
    port = parsed.port
    default_port = 80 if parsed.scheme == "http" else 443
    host = parsed.hostname.lower()
    if ":" in host:
        host = f"[{host}]"
    if port is not None and port != default_port:
        return f"{parsed.scheme}://{host}:{port}"
    return f"{parsed.scheme}://{host}"


def _origin_tuple(url: str) -> tuple[str, str, int]:
    norm = normalize_origin(url)
    parsed = urllib.parse.urlsplit(norm)
    port = parsed.port or (80 if parsed.scheme == "http" else 443)
    return parsed.scheme, (parsed.hostname or "").lower(), port


def _is_loopback_origin(url: str) -> bool:
    try:
        _, host, _ = _origin_tuple(url)
    except AdminRecoveryError:
        return False
    return host in LOOPBACK_HOSTS or host.startswith("127.")


def parse_pinned_image_ref(ref: str) -> dict:
    """Validate an immutable image reference of the form `<repo>@sha256:<64-hex>` with no floating tag."""
    if not isinstance(ref, str) or not ref.strip() or ref != ref.strip():
        raise IdentityError("invalid_image_ref", "image reference must be a trimmed non-empty string")
    if "@sha256:" not in ref:
        raise IdentityError("floating_or_unpinned_image", f"image reference must pin @sha256 digest: {ref!r}")
    parts = ref.split("@")
    if len(parts) != 2 or not parts[1].startswith("sha256:"):
        raise IdentityError("invalid_image_ref", f"malformed pinned image reference: {ref!r}")
    repo_part, digest_part = parts[0], parts[1]
    if not SHA256_PREF_RE.fullmatch(digest_part):
        raise IdentityError("invalid_image_digest", f"invalid sha256 digest in image reference: {ref!r}")
    if not repo_part or "://" in repo_part or any(c.isspace() for c in repo_part):
        raise IdentityError("invalid_image_repo", f"invalid image repository: {repo_part!r}")
    segments = repo_part.split("/")
    if any(not seg for seg in segments):
        raise IdentityError("invalid_image_repo", f"empty segment in image repository: {repo_part!r}")
    if ":" in segments[-1]:
        raise IdentityError("floating_tag_forbidden", f"tag syntax is forbidden in pinned image ref: {ref!r}")
    for idx, seg in enumerate(segments):
        if idx == 0 and len(segments) > 1 and ("." in seg or ":" in seg or seg == "localhost"):
            if not REGISTRY_PORT_RE.fullmatch(seg):
                raise IdentityError("invalid_image_registry", f"invalid registry host segment: {seg!r}")
            if ":" in seg:
                port_str = seg.rsplit(":", 1)[1]
                if not port_str.isdigit():
                    raise IdentityError("floating_tag_forbidden", f"invalid registry port or tag: {seg!r}")
        else:
            if ":" in seg or not REPO_SEGMENT_RE.fullmatch(seg):
                raise IdentityError("invalid_image_repo", f"invalid repository segment {seg!r} in {ref!r}")
    return {"repo": repo_part, "digest": digest_part, "ref": ref}


def _validate_sha256_id(value: str, field_name: str) -> str:
    if not isinstance(value, str) or not SHA256_PREF_RE.fullmatch(value):
        raise IdentityError(f"invalid_{field_name}", f"{field_name} must be sha256:<64-lowercase-hex>")
    return value


def _validate_fingerprint(value: str, field_name: str) -> str:
    if not isinstance(value, str) or not (SHA256_PREF_RE.fullmatch(value) or SHA256_HEX_RE.fullmatch(value)):
        raise IdentityError(f"invalid_{field_name}", f"{field_name} must be a sha256 fingerprint")
    return value


def _validate_trusted_manifest(manifest: dict, label: str) -> dict:
    if not isinstance(manifest, dict):
        raise IdentityError("missing_trusted_static_manifest", f"trusted static manifest {label!r} must be a dict")
    source = str(manifest.get("source", "")).strip().lower()
    if manifest.get("generated_from_target") is True or source in (
        "live_probe",
        "target_page",
        "runtime_capture",
        "untrusted",
        "",
    ):
        raise IdentityError(
            "untrusted_static_manifest_source",
            f"static manifest {label!r} must originate from trusted history, not the page under test",
        )
    assets = manifest.get("assets")
    if not isinstance(assets, dict) or not assets:
        raise IdentityError("empty_static_manifest", f"static manifest {label!r} has no assets")
    entry_path = manifest.get("entry_path", "/")
    if not isinstance(entry_path, str) or not entry_path.startswith("/"):
        raise IdentityError("invalid_manifest_entry_path", f"invalid entry_path in manifest {label!r}")
    if entry_path not in assets:
        raise IdentityError("manifest_missing_entry", f"manifest {label!r} missing entry asset {entry_path!r}")
    has_js = False
    for asset_path, meta in assets.items():
        if (not isinstance(asset_path, str) or not re.fullmatch(r"/[a-zA-Z0-9_./-]*", asset_path)
                or "//" in asset_path or ".." in asset_path.split("/") or asset_path.startswith("/api/")):
            raise IdentityError("invalid_manifest_asset_path", f"invalid asset path {asset_path!r}")
        if not isinstance(meta, dict):
            raise IdentityError("invalid_manifest_asset_meta", f"invalid metadata for {asset_path!r}")
        digest = meta.get("sha256", "")
        if not isinstance(digest, str) or not SHA256_HEX_RE.fullmatch(digest):
            raise IdentityError("invalid_manifest_asset_digest", f"invalid sha256 for {asset_path!r}")
        ctype = meta.get("content_type", "")
        if not isinstance(ctype, str) or "/" not in ctype:
            raise IdentityError("invalid_manifest_content_type", f"invalid content_type for {asset_path!r}")
        if asset_path.endswith(".js") or "javascript" in ctype.lower():
            has_js = True
    if not has_js:
        raise IdentityError("manifest_missing_js_asset", f"manifest {label!r} must include at least one JS asset")
    return manifest


def parse_compose_document(doc: dict | str | Path) -> dict:
    """Load a Compose config from a Python dict, JSON text/file, or Compose YAML text/file (stdlib only)."""
    if isinstance(doc, dict):
        return copy.deepcopy(doc)
    if isinstance(doc, Path):
        text = doc.read_text(encoding="utf-8")
    elif isinstance(doc, str):
        p = Path(doc)
        if not doc.lstrip().startswith("{") and "\n" not in doc and p.is_file():
            text = p.read_text(encoding="utf-8")
        else:
            text = doc
    else:
        raise ConfigDiffError("invalid_compose_input", "compose input must be dict, path, or string")
    stripped = text.strip()
    if stripped.startswith("{"):
        parsed = json.loads(stripped)
        if not isinstance(parsed, dict):
            raise ConfigDiffError("invalid_compose_json", "compose JSON must be an object")
        return parsed
    return _parse_simple_yaml(text)


def _strip_yaml_comment(line: str) -> str:
    in_single = False
    in_double = False
    for idx, ch in enumerate(line):
        if ch == "'" and not in_double:
            in_single = not in_single
        elif ch == '"' and not in_single:
            in_double = not in_double
        elif ch == "#" and not in_single and not in_double:
            if idx == 0 or line[idx - 1].isspace():
                return line[:idx].rstrip()
    return line.rstrip()


def _parse_yaml_scalar(raw: str):
    val = raw.strip()
    if val in ("", "null", "~", "!reset null", "!reset"):
        return None
    if val == "true":
        return True
    if val == "false":
        return False
    if val.startswith("[") and val.endswith("]"):
        try:
            return json.loads(val)
        except json.JSONDecodeError:
            inner = val[1:-1].strip()
            return [_parse_yaml_scalar(item) for item in inner.split(",")] if inner else []
    if (val.startswith('"') and val.endswith('"')) or (val.startswith("'") and val.endswith("'")):
        return val[1:-1]
    if re.fullmatch(r"-?[0-9]+", val):
        return int(val)
    return val


def _parse_simple_yaml(text: str) -> dict:
    """Minimal indentation-based YAML parser sufficient for Docker Compose files without PyYAML."""
    tokens: list[tuple[int, str]] = []
    for raw_line in text.splitlines():
        cleaned = _strip_yaml_comment(raw_line)
        if not cleaned.strip():
            continue
        indent = len(cleaned) - len(cleaned.lstrip(" "))
        tokens.append((indent, cleaned.strip()))

    def parse_block(index: int, min_indent: int):
        if index >= len(tokens):
            return {}, index
        first_indent, first_content = tokens[index]
        if first_content.startswith("- "):
            items = []
            while index < len(tokens):
                ind, content = tokens[index]
                if ind < min_indent or ind != first_indent or not content.startswith("- "):
                    break
                rest = content[2:].strip()
                index += 1
                if ":" in rest and not (rest.startswith('"') or rest.startswith("'") or rest.startswith("[")):
                    k, _, v = rest.partition(":")
                    entry = {k.strip(): _parse_yaml_scalar(v)}
                    if index < len(tokens) and tokens[index][0] > ind:
                        sub, index = parse_block(index, tokens[index][0])
                        if isinstance(sub, dict):
                            entry.update(sub)
                    items.append(entry)
                elif not rest and index < len(tokens) and tokens[index][0] > ind:
                    sub, index = parse_block(index, tokens[index][0])
                    items.append(sub)
                else:
                    items.append(_parse_yaml_scalar(rest))
            return items, index

        mapping = {}
        while index < len(tokens):
            ind, content = tokens[index]
            if ind < min_indent or ind != first_indent:
                break
            if content.startswith("- "):
                break
            key, sep, rest = content.partition(":")
            if not sep:
                index += 1
                continue
            key = key.strip().strip('"').strip("'")
            rest = rest.strip()
            index += 1
            if rest == "" or rest in ("|", ">"):
                if index < len(tokens) and tokens[index][0] > ind:
                    sub, index = parse_block(index, tokens[index][0])
                    mapping[key] = sub
                else:
                    mapping[key] = None
            else:
                mapping[key] = _parse_yaml_scalar(rest)
        return mapping, index

    root, _ = parse_block(0, 0)
    if not isinstance(root, dict):
        raise ConfigDiffError("invalid_compose_yaml", "top-level compose YAML must be a mapping")
    return root


def validate_admin_recovery_permit(
    permit: dict,
    *,
    now: datetime | str | None = None,
    revoked_permits: set[str] | list[str] | None = None,
    active_conflicts: list[dict] | None = None,
    expected_repo: str = "red060324/kirastream",
    allowed_image_repos: set[str] | list[str] | None = None,
    require_distinct_images: bool = True,
) -> dict:
    """Validate an independent Admin single-service recovery permit with strict target and scope binding."""
    if not isinstance(permit, dict):
        raise AuthorizationError("invalid_permit", "permit must be a dictionary")

    permit_type = str(permit.get("permit_type", "")).strip()
    if permit_type != PERMIT_TYPE_ADMIN_RECOVERY or permit_type in FORBIDDEN_SUBSTITUTE_PERMIT_TYPES:
        raise AuthorizationError(
            "wrong_permit_type",
            f"permit type {permit_type!r} cannot substitute for an independent admin_recovery permit",
        )
    grant_source = str(permit.get("grant_source", "")).strip().lower()
    if grant_source in (
        "api_deploy",
        "ecs_deploy",
        "deploy-backend",
        "release-web",
        "release-android",
        "ota-live-metadata",
        "20261228-ota-live-metadata",
        "delivery-queue-isolation",
        "20261228-delivery-queue-isolation",
    ):
        raise AuthorizationError(
            "forbidden_grant_source",
            f"grant_source {grant_source!r} does not grant Admin recovery authority",
        )

    if permit.get("revoked") is True:
        raise AuthorizationError("permit_revoked", "Admin recovery permit has been revoked")

    revoked_set = set(revoked_permits or ())
    op_id = str(permit.get("operation_id", "")).strip()
    permit_id = str(permit.get("permit_id", "")).strip()
    if (op_id and op_id in revoked_set) or (permit_id and permit_id in revoked_set):
        raise AuthorizationError("permit_revoked", "Admin recovery permit or operation is in the revocation list")

    missing = [field for field in REQUIRED_PERMIT_FIELDS if field not in permit or permit[field] is None]
    if missing:
        raise AuthorizationError(
            "incomplete_permit",
            f"missing required Admin recovery permit fields: {', '.join(missing)}",
            {"missing_fields": missing},
        )

    for str_field in (
        "host_id",
        "docker_context",
        "compose_project",
        "service",
        "current_container_id",
        "data_scope",
        "origin_attempt",
        "operation_id",
    ):
        val = permit[str_field]
        if not isinstance(val, str) or not val.strip():
            raise AuthorizationError(f"invalid_{str_field}", f"permit field {str_field!r} must be a non-empty string")

    if permit["service"] != ADMIN_SERVICE_NAME:
        raise IdentityError(
            "wrong_service_target",
            f"Admin recovery only permits service 'admin', got {permit['service']!r}",
        )

    if not isinstance(permit["rollback_allowed"], bool):
        raise AuthorizationError("invalid_rollback_allowed", "rollback_allowed must be a boolean")

    if not isinstance(permit["origin_sha"], str) or not COMMIT_SHA_RE.fullmatch(permit["origin_sha"]):
        raise IdentityError("invalid_origin_sha", "origin_sha must be a 40-character lowercase git commit SHA")

    if expected_repo is not None:
        permit_repo = str(permit.get("repository", "")).strip()
        if permit_repo != expected_repo:
            raise AuthorizationError(
                "repository_mismatch",
                f"permit repository {permit_repo!r} does not match expected repository {expected_repo!r}",
            )

    admin_origin = normalize_origin(permit["admin_origin"])
    expected_api_origin = normalize_origin(permit["expected_api_origin"])

    proxy_mapping = permit["proxy_mapping"]
    if not isinstance(proxy_mapping, dict):
        raise IdentityError("invalid_proxy_mapping", "proxy_mapping must be a mapping")
    upstream_service = str(proxy_mapping.get("upstream_service", "")).strip()
    if upstream_service == "web" or str(proxy_mapping.get("site_kind", "")).strip().lower() == "web":
        raise IdentityError("web_site_cannot_substitute_admin", "Web client site cannot substitute for Admin target")
    if upstream_service != ADMIN_SERVICE_NAME:
        raise IdentityError(
            "invalid_proxy_upstream",
            f"proxy_mapping upstream_service must be 'admin', got {upstream_service!r}",
        )
    port = proxy_mapping.get("upstream_port")
    if type(port) is not int or not 1 <= port <= 65535:
        raise IdentityError("invalid_proxy_port", "proxy_mapping requires an integer port from 1 through 65535")
    if normalize_origin(proxy_mapping.get("external_origin")) != admin_origin:
        raise IdentityError("proxy_origin_mismatch", "proxy_mapping external_origin disagrees with admin_origin")

    current_img = parse_pinned_image_ref(permit["current_image_ref"])
    target_img = parse_pinned_image_ref(permit["target_image_ref"])
    if require_distinct_images and current_img["ref"] == target_img["ref"]:
        raise IdentityError("identical_current_and_target_image", "target_image_ref must differ from current_image_ref")
    if allowed_image_repos is not None:
        allowed_set = set(allowed_image_repos)
        if current_img["repo"] not in allowed_set or target_img["repo"] not in allowed_set:
            raise AuthorizationError("untrusted_image_repository", "image repository is outside allowed_image_repos")

    current_local_id = _validate_sha256_id(permit["current_local_image_id"], "current_local_image_id")
    target_local_id = _validate_sha256_id(permit["target_local_image_id"], "target_local_image_id")
    if require_distinct_images and current_local_id == target_local_id:
        raise IdentityError("identical_local_image_ids", "target_local_image_id must differ from current_local_image_id")

    cfg_fps = permit["config_fingerprints"]
    if not isinstance(cfg_fps, dict) or "current" not in cfg_fps or "target" not in cfg_fps:
        raise IdentityError(
            "missing_historical_config",
            "config_fingerprints must contain both 'current' and 'target' sha256 fingerprints",
        )
    _validate_fingerprint(cfg_fps["current"], "config_fingerprints.current")
    _validate_fingerprint(cfg_fps["target"], "config_fingerprints.target")

    manifests = permit["trusted_static_manifest"]
    if not isinstance(manifests, dict) or "target" not in manifests or "current" not in manifests:
        raise IdentityError(
            "missing_trusted_static_manifest",
            "trusted_static_manifest must provide both 'current' and 'target' historical manifests",
        )
    _validate_trusted_manifest(manifests["current"], "current")
    _validate_trusted_manifest(manifests["target"], "target")

    auth_policy = permit["auth_policy"]
    if auth_policy not in ADMIN_AUTH_POLICIES:
        raise CompatibilityError(
            "invalid_auth_policy",
            f"auth_policy must be one of {ADMIN_AUTH_POLICIES}, got {auth_policy!r}",
        )

    data_scope = permit["data_scope"].strip().lower()
    if data_scope != "isolated_overview_read_only":
        raise AuthorizationError("forbidden_data_scope", f"data_scope {data_scope!r} violates read-only boundary")

    try:
        valid_until_dt = _parse_iso_utc(permit["valid_until"])
    except ValueError as exc:
        raise AuthorizationError("invalid_valid_until", f"invalid valid_until timestamp: {exc}") from exc
    now_dt = _utc_now(now)
    if now_dt >= valid_until_dt:
        raise AuthorizationError("permit_expired", "Admin recovery permit has expired")

    conflicts = []
    for task in active_conflicts or ():
        if not isinstance(task, dict):
            continue
        status = str(task.get("status", "")).lower()
        if status not in ("running", "in_progress", "pending", "active"):
            continue
        affects = set(task.get("affects", ()))
        if (
            task.get("host_id") == permit["host_id"]
            or bool(affects & {"host_write", "compose_config", "api_compatibility", "api_rebuild", "admin"})
        ):
            conflicts.append({"id": str(task.get("id", "unknown")), "status": status})
    if conflicts:
        raise LockError(
            "conflicting_task_active",
            "conflicting host write, config, or API rebuild task is still active",
            {"conflicts": conflicts},
        )

    return {
        "ok": True,
        "operation_id": op_id,
        "host_id": permit["host_id"],
        "docker_context": permit["docker_context"],
        "compose_project": permit["compose_project"],
        "service": ADMIN_SERVICE_NAME,
        "admin_origin": admin_origin,
        "expected_api_origin": expected_api_origin,
        "current_image": current_img,
        "target_image": target_img,
        "auth_policy": auth_policy,
        "rollback_allowed": permit["rollback_allowed"],
        "valid_until": valid_until_dt.isoformat(),
    }


def verify_admin_live_target(
    permit: dict,
    live_state: dict | None,
    *,
    compose_config: dict | str | Path | None = None,
    pre_pulled_images: dict | None = None,
    lock_state: dict | None = None,
    web_site_identity: dict | None = None,
    expected_platform: str | None = None,
    now: datetime | str | None = None,
    revoked_permits: set[str] | list[str] | None = None,
    active_conflicts: list[dict] | None = None,
    expected_repo: str = "red060324/kirastream",
) -> dict:
    """Verify the live target instance, compose template, pre-pulled immutable images, and mutex ownership."""
    validated = validate_admin_recovery_permit(
        permit,
        now=now,
        revoked_permits=revoked_permits,
        active_conflicts=active_conflicts,
        expected_repo=expected_repo,
    )

    if lock_state is not None:
        if not isinstance(lock_state, dict):
            raise LockError("invalid_lock_state", "lock_state must be a dictionary")
        if not lock_state.get("held"):
            raise LockError("lock_not_held", "bounded mutex lock is not held")
        if lock_state.get("owner_operation_id") != permit["operation_id"]:
            raise LockError("lock_held_by_other", "mutex lock is owned by another operation")
        if lock_state.get("timed_out") is True:
            raise LockError("lock_timeout", "mutex lock has timed out")
        if lock_state.get("expires_at"):
            if _utc_now(now) >= _parse_iso_utc(lock_state["expires_at"]):
                raise LockError("lock_expired", "mutex lock lease has expired")
        if lock_state.get("bypass_writers") or lock_state.get("manual_concurrent_edit") is True:
            raise LockError("bypass_writer_detected", "bypass or manual concurrent writer detected; refusing mutation")

    if compose_config is not None:
        parsed_compose = parse_compose_document(compose_config)
        services = parsed_compose.get("services")
        if not isinstance(services, dict) or ADMIN_SERVICE_NAME not in services:
            raise IdentityError(
                "ecs_compose_missing_admin_service",
                "Compose configuration does not declare an 'admin' service (ECS-only or API-only file)",
            )
        admin_svc = services[ADMIN_SERVICE_NAME] or {}
        is_build_only = isinstance(admin_svc, dict) and bool(admin_svc.get("build")) and not admin_svc.get("image")
        if is_build_only and (not live_state or not live_state.get("running") or not live_state.get("container_id")):
            raise IdentityError(
                "build_only_template_without_running_instance",
                "build-only sample Compose template cannot substitute for a verified running Admin instance",
            )

        if parsed_compose.get("name") != permit["compose_project"]:
            raise IdentityError("compose_project_mismatch", "require a named rendered Compose project")
        for role in ("current", "target"):
            if compose_fingerprint(parsed_compose, permit[role + "_image_ref"]) != permit["config_fingerprints"][role]:
                raise IdentityError("config_fingerprint_mismatch", "rendered project differs from approved configuration")

    if not isinstance(live_state, dict) or not live_state.get("running") or not live_state.get("container_id"):
        raise IdentityError("missing_running_admin_instance", "no verified running Admin container instance found")

    if str(live_state.get("site_kind", "")).strip().lower() == "web":
        raise IdentityError("web_site_cannot_substitute_admin", "Web client site cannot masquerade as Admin")
    if web_site_identity and isinstance(web_site_identity, dict):
        if web_site_identity.get("container_id") and live_state.get("container_id") == web_site_identity.get("container_id"):
            raise IdentityError("web_site_cannot_substitute_admin", "target container matches Web client site")
        if web_site_identity.get("origin"):
            if normalize_origin(web_site_identity["origin"]) == validated["admin_origin"]:
                raise IdentityError("web_site_cannot_substitute_admin", "admin_origin matches Web client site origin")

    checks = (
        ("host_id", "host_mismatch"),
        ("docker_context", "docker_context_mismatch"),
        ("compose_project", "compose_project_mismatch"),
    )
    for field, code in checks:
        if live_state.get(field) != permit[field]:
            raise IdentityError(code, f"live {field} does not match permit binding")

    if live_state.get("service") != ADMIN_SERVICE_NAME:
        raise IdentityError("wrong_live_service", f"live service {live_state.get('service')!r} is not 'admin'")

    if live_state.get("container_id") != permit["current_container_id"]:
        raise IdentityError(
            "container_id_mismatch",
            "live container ID does not match permit current_container_id (container replaced or same-name decoy)",
        )

    if live_state.get("image_id") != permit["current_local_image_id"]:
        raise IdentityError(
            "live_image_id_mismatch",
            "live container .Image ID does not match permit current_local_image_id",
        )

    if live_state.get("config_fingerprint") != permit["config_fingerprints"]["current"]:
        raise IdentityError(
            "config_fingerprint_mismatch",
            "live configuration fingerprint does not match permit current config fingerprint",
        )

    if "origin_attempt" in live_state and live_state["origin_attempt"] != permit["origin_attempt"]:
        raise IdentityError("origin_attempt_mismatch", "live instance origin_attempt does not match permit")

    if "proxy_mapping" in live_state and live_state["proxy_mapping"] != permit["proxy_mapping"]:
        raise IdentityError("proxy_mapping_drift", "live proxy mapping drifted from permit binding")

    if pre_pulled_images is not None:
        if not isinstance(pre_pulled_images, dict):
            raise IdentityError("invalid_prepulled_images", "pre_pulled_images must be a dictionary")
        host_platform = expected_platform or live_state.get("platform")
        for role, ref_key, id_key in (
            ("current", "current_image_ref", "current_local_image_id"),
            ("target", "target_image_ref", "target_local_image_id"),
        ):
            ref = permit[ref_key]
            expected_id = permit[id_key]
            meta = pre_pulled_images.get(ref)
            if not isinstance(meta, dict):
                raise IdentityError("missing_prepulled_image", f"pre-pulled {role} immutable image not found locally")
            if meta.get("locally_built") is True:
                raise IdentityError(
                    "untrusted_locally_rebuilt_image",
                    f"locally rebuilt untrusted {role} image is forbidden",
                )
            repo_digests = meta.get("repo_digests") or []
            if ref not in repo_digests:
                raise IdentityError(
                    "repo_digest_mismatch",
                    f"pre-pulled {role} image repo_digests do not include pinned ref",
                )
            if meta.get("local_image_id") != expected_id:
                raise IdentityError(
                    "prepulled_local_id_mismatch",
                    f"pre-pulled {role} local image ID does not match permit",
                )
            if host_platform and meta.get("platform") != host_platform:
                raise IdentityError(
                    "image_platform_mismatch",
                    f"pre-pulled {role} image platform {meta.get('platform')!r} != host platform {host_platform!r}",
                )

    return {
        "ok": True,
        "operation_id": permit["operation_id"],
        "verified_container_id": live_state["container_id"],
        "verified_image_id": live_state["image_id"],
        "compose_project": live_state["compose_project"],
        "non_admin_baseline": copy.deepcopy(live_state.get("other_services", {})),
    }


def _extract_bundle_texts(bundle_dir_or_files: str | Path | list[str | Path] | dict[str, str]) -> dict[str, str]:
    texts: dict[str, str] = {}
    if isinstance(bundle_dir_or_files, dict):
        for k, v in bundle_dir_or_files.items():
            texts[str(k)] = str(v)
        return texts
    if isinstance(bundle_dir_or_files, (str, Path)):
        p = Path(bundle_dir_or_files)
        if p.is_dir():
            for js_file in sorted(p.rglob("*.js")):
                texts[str(js_file.relative_to(p))] = js_file.read_text(encoding="utf-8", errors="replace")
        elif p.is_file():
            texts[p.name] = p.read_text(encoding="utf-8", errors="replace")
        else:
            raise IdentityError("bundle_not_found", f"bundle path does not exist: {p}")
        return texts
    if isinstance(bundle_dir_or_files, (list, tuple)):
        for item in bundle_dir_or_files:
            p = Path(item)
            texts[p.name] = p.read_text(encoding="utf-8", errors="replace")
        return texts
    raise IdentityError("invalid_bundle_input", "unsupported bundle input type")


def _discover_api_origins_in_js(js_text: str) -> tuple[list[str], bool]:
    """Extract compiled API base origins from Vite-built Admin JS and check overview path presence."""
    origins: list[str] = []
    seen: set[str] = set()
    has_overview = OVERVIEW_PATH in js_text

    def add_url(raw_url: str) -> None:
        cleaned = raw_url.rstrip("/")
        parsed = urllib.parse.urlsplit(cleaned)
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            return
        try:
            origin = normalize_origin(f"{parsed.scheme}://{parsed.netloc}")
        except AdminRecoveryError:
            return
        if origin in IGNORED_BUNDLE_ORIGINS:
            return
        if origin not in seen:
            seen.add(origin)
            origins.append(origin)

    # 1. Trace fetch(`${VAR}${path}`) variable assignment (exact Vite output for adminApi.ts)
    for match in re.finditer(r"fetch\(\s*`\$\{([A-Za-z_$][A-Za-z0-9_$]*)\}\$\{", js_text):
        var_name = match.group(1)
        assign_re = re.compile(
            r"(?:^|[,;\s(])(?:const|let|var)?\s*"
            + re.escape(var_name)
            + r'\s*=\s*(["\'])(https?://[^"\']+)\1'
        )
        for assign in assign_re.finditer(js_text):
            add_url(assign.group(2))

    # 2. Direct literal URLs pointing to /api/v1/
    for match in re.finditer(r'(["\'`])(https?://[^"\'`\s]+)/api/v1/', js_text):
        add_url(match.group(2))

    # 3. Direct fetch("https://...") calls
    for match in re.finditer(r'fetch\(\s*(["\'])(https?://[^"\'\s]+)\1', js_text):
        add_url(match.group(2))

    # 4. General non-ignored http(s) origin literals assigned near API_BASE or VITE_API_BASE_URL
    for match in re.finditer(r'(?:API_BASE|VITE_API_BASE_URL)\s*[:=]\s*(["\'])(https?://[^"\'\s]+)\1', js_text):
        add_url(match.group(2))

    return origins, has_overview


def audit_admin_bundle_api_target(
    bundle_dir_or_files: str | Path | list[str | Path] | dict[str, str],
    expected_api_origin: str,
    *,
    admin_origin: str | None = None,
    browser_requests: list[dict] | None = None,
    cors_preflight: dict | None = None,
    web_origin: str | None = None,
    restricted_probe_ok: bool | None = None,
    allow_loopback_origin: bool = False,
) -> dict:
    """Audit built Admin JS bundle and observed browser metadata for build-time VITE_API_BASE_URL correctness."""
    expected_origin = normalize_origin(expected_api_origin)
    norm_admin_origin = normalize_origin(admin_origin) if admin_origin else None
    norm_web_origin = normalize_origin(web_origin) if web_origin else None

    texts = _extract_bundle_texts(bundle_dir_or_files)
    if not texts:
        raise IdentityError("empty_bundle", "no JS files found in Admin bundle")

    discovered_origins: list[str] = []
    has_overview = False
    for text in texts.values():
        found, ov = _discover_api_origins_in_js(text)
        has_overview = has_overview or ov
        for origin in found:
            if origin not in discovered_origins:
                discovered_origins.append(origin)

    reasons: list[str] = []
    if not has_overview:
        reasons.append("bundle_missing_overview_endpoint")
    if not discovered_origins:
        reasons.append("bundle_missing_api_base_url")

    for origin in discovered_origins:
        if _is_loopback_origin(origin) and (not allow_loopback_origin or origin != expected_origin):
            reasons.append("loopback_api_target")
        if norm_web_origin and origin == norm_web_origin:
            reasons.append("web_origin_as_api_target")
        if origin != expected_origin:
            reasons.append("api_origin_mismatch")

    cors_ok = True
    if cors_preflight is not None:
        allow_origin = str(cors_preflight.get("allow_origin", "")).strip()
        preflight_ok = bool(cors_preflight.get("ok")) and int(cors_preflight.get("status", 0)) in (200, 204)
        origin_allowed = allow_origin == "*" or (norm_admin_origin is not None and allow_origin == norm_admin_origin)
        if not preflight_ok or not origin_allowed:
            cors_ok = False
            reasons.append("cors_preflight_failed")

    browser_request_count = 0
    browser_overview_hits = 0
    if browser_requests is not None:
        for req in browser_requests:
            browser_request_count += 1
            raw_url = str(req.get("url", ""))
            parsed = urllib.parse.urlsplit(raw_url)
            if not parsed.scheme or not parsed.hostname:
                reasons.append("invalid_browser_request_url")
                continue
            req_origin = normalize_origin(f"{parsed.scheme}://{parsed.netloc}")
            req_method = str(req.get("method", "GET")).upper()
            if req_method in WRITE_HTTP_METHODS:
                reasons.append("browser_admin_write_forbidden")
            is_api_req = parsed.path.startswith("/api/")
            if is_api_req:
                if _is_loopback_origin(req_origin) and (not allow_loopback_origin or req_origin != expected_origin):
                    reasons.append("browser_loopback_api_request")
                if norm_web_origin and req_origin == norm_web_origin:
                    reasons.append("browser_web_host_api_request")
                if req_origin != expected_origin:
                    reasons.append("browser_wrong_api_origin")
                if req.get("has_auth_header") is True:
                    if req_origin != expected_origin:
                        reasons.append("browser_token_leak_to_wrong_target")
                    else:
                        reasons.append("browser_token_injected")
                if parsed.path == OVERVIEW_PATH:
                    browser_overview_hits += 1
                    ctype = str(req.get("content_type", "")).lower()
                    if ctype and "application/json" not in ctype:
                        reasons.append("browser_overview_wrong_content_type")
                else:
                    reasons.append("browser_unapproved_api_endpoint")
            elif norm_admin_origin and req_origin != norm_admin_origin:
                reasons.append("browser_unapproved_origin")

    dedup_reasons = list(dict.fromkeys(reasons))
    browser_connection_ok = len(dedup_reasons) == 0
    masked_prevented = bool(restricted_probe_ok is True and not browser_connection_ok)

    return {
        "ok": browser_connection_ok,
        "browser_connection_ok": browser_connection_ok,
        "expected_api_origin_matched": discovered_origins == [expected_origin],
        "discovered_api_origins_count": len(discovered_origins),
        "has_overview_path": has_overview,
        "cors_ok": cors_ok,
        "browser_request_count": browser_request_count,
        "browser_overview_hits": browser_overview_hits,
        "restricted_probe_ok": restricted_probe_ok,
        "restricted_probe_masked_prevented": masked_prevented,
        "reasons": dedup_reasons,
    }


def check_api_compatibility(
    api_snapshot: dict,
    *,
    required_overview_fields: tuple[str, ...] | list[str] | None = None,
    expected_auth_policy: str | None = None,
    expected_api_version: str | None = None,
    previous_api_instance_id: str | None = None,
    mutate_api_requested: bool = False,
) -> dict:
    """Verify current API schema, auth policy, and stability without mutating API, auth, or data."""
    if mutate_api_requested:
        raise CompatibilityError(
            "api_mutation_forbidden",
            "refusing to mutate API, auth policy, database, cache, OTA, or old clients for an old Admin bundle",
        )
    if not isinstance(api_snapshot, dict):
        raise CompatibilityError("invalid_api_snapshot", "api_snapshot must be a dictionary")

    current_instance_id = api_snapshot.get("instance_id")
    if previous_api_instance_id is not None and current_instance_id != previous_api_instance_id:
        return {
            "ok": False,
            "needs_recheck": True,
            "reason": "api_instance_changed",
            "api_mutated": False,
        }

    if expected_auth_policy is not None:
        if expected_auth_policy not in ADMIN_AUTH_POLICIES:
            raise CompatibilityError("invalid_auth_policy", f"unknown auth policy {expected_auth_policy!r}")
        live_policy = api_snapshot.get("auth_policy")
        if live_policy != expected_auth_policy:
            return {
                "ok": False,
                "needs_recheck": False,
                "reason": "auth_policy_mismatch",
                "expected_auth_policy": expected_auth_policy,
                "actual_auth_policy": live_policy,
                "api_mutated": False,
            }

    payload = api_snapshot.get("overview_payload")
    if not isinstance(payload, dict):
        return {
            "ok": False,
            "needs_recheck": False,
            "reason": "missing_overview_payload",
            "api_mutated": False,
        }

    version = payload.get(ADMIN_OVERVIEW_VERSION_FIELD)
    if not isinstance(version, str) or not version.strip():
        return {
            "ok": False,
            "needs_recheck": False,
            "reason": "missing_server_version",
            "api_mutated": False,
        }
    if expected_api_version is not None and version != expected_api_version:
        return {
            "ok": False,
            "needs_recheck": False,
            "reason": "server_version_mismatch",
            "api_mutated": False,
        }

    numeric_fields = tuple(required_overview_fields) if required_overview_fields is not None else ADMIN_OVERVIEW_NUMERIC_FIELDS
    missing_fields = []
    invalid_fields = []
    for field in numeric_fields:
        if field not in payload:
            missing_fields.append(field)
        else:
            val = payload[field]
            if isinstance(val, bool) or not isinstance(val, int) or val < 0:
                invalid_fields.append(field)

    if missing_fields or invalid_fields:
        return {
            "ok": False,
            "needs_recheck": False,
            "reason": "overview_schema_incompatible",
            "missing_fields": missing_fields,
            "invalid_fields": invalid_fields,
            "api_mutated": False,
        }

    return {
        "ok": True,
        "needs_recheck": False,
        "server_version": version,
        "auth_policy": api_snapshot.get("auth_policy"),
        "checked_numeric_fields": list(numeric_fields),
        "api_mutated": False,
    }


def build_admin_override_compose(target_image_ref: str) -> dict:
    """Build a temporary single-service Compose override setting ONLY services.admin.image and clearing build."""
    parsed = parse_pinned_image_ref(target_image_ref)
    yaml_text = (
        "# Temporary single-service override for Admin manual recovery.\n"
        "# Scope: applies ONLY to this targeted recreation; does NOT permanently modify the build template.\n"
        "services:\n"
        "  admin:\n"
        "    build: !reset null\n"
        f"    image: {parsed['ref']}\n"
    )
    return {
        "yaml": yaml_text,
        "dict": {
            "services": {
                ADMIN_SERVICE_NAME: {
                    "build": None,
                    "image": parsed["ref"],
                }
            }
        },
        "target_image_ref": parsed["ref"],
        "temporary_override_only": True,
        "persistent_template_modified": False,
        "scope_note": (
            "Temporary override applies only to this targeted single-service recreation; "
            "future plain build-based compose invocations will not retain this historical image."
        ),
    }


def build_admin_replace_command(
    project_name: str,
    compose_files: list[str | Path],
    override_file: str | Path,
    *,
    docker_context: str | None = None,
    env_file: str | Path | None = None,
) -> dict:
    """Construct the exact single-service non-building Docker Compose replacement argv."""
    if not isinstance(project_name, str) or not project_name.strip():
        raise IdentityError("invalid_project_name", "project_name must be a non-empty string")
    if not compose_files:
        raise ConfigDiffError("missing_compose_files", "at least one base compose file is required")
    argv = ["docker"]
    if docker_context:
        argv.extend(["--context", str(docker_context)])
    argv.extend(["compose", "--project-name", project_name.strip()])
    if env_file:
        argv.extend(["--env-file", str(env_file)])
    for path in compose_files:
        argv.extend(["-f", str(path)])
    override = argv + ["-f", str(override_file)]
    return {
        "base": argv,
        "override": override,
        "argv": override + ["up", "-d", "--no-build", "--pull", "never", "--no-deps", ADMIN_SERVICE_NAME],
        "project_name": project_name.strip(),
        "target_service": ADMIN_SERVICE_NAME,
        "temporary_override_only": True,
        "persistent_template_modified": False,
    }


def verify_admin_compose_diff(
    base_rendered_config: dict | str | Path,
    override_rendered_config: dict | str | Path,
    expected_target_image_ref: str,
    *,
    expected_project_name: str | None = None,
) -> dict:
    """Verify full rendered Compose config differs ONLY in services.admin.image (with build disabled)."""
    parsed_ref = parse_pinned_image_ref(expected_target_image_ref)
    base = parse_compose_document(base_rendered_config)
    override = parse_compose_document(override_rendered_config)

    if expected_project_name is not None:
        base_proj = base.get("name")
        over_proj = override.get("name")
        if base_proj != expected_project_name or over_proj != expected_project_name:
            raise ConfigDiffError(
                "compose_project_mismatch",
                f"rendered compose project mismatch: expected {expected_project_name!r}, got base={base_proj!r}, override={over_proj!r}",
            )

    forbidden_diffs: list[str] = []

    top_keys = sorted(set(base.keys()) | set(override.keys()))
    for key in top_keys:
        if key == "services":
            continue
        if base.get(key) != override.get(key):
            forbidden_diffs.append(f"top.{key}")

    base_services = base.get("services")
    over_services = override.get("services")
    if not isinstance(base_services, dict) or not isinstance(over_services, dict):
        raise ConfigDiffError("missing_services", "rendered compose configs must contain services mappings")
    if ADMIN_SERVICE_NAME not in base_services or ADMIN_SERVICE_NAME not in over_services:
        raise ConfigDiffError("missing_admin_service", "rendered compose configs must include services.admin")

    all_services = sorted(set(base_services.keys()) | set(over_services.keys()))
    for svc in all_services:
        if svc == ADMIN_SERVICE_NAME:
            continue
        if base_services.get(svc) != over_services.get(svc):
            forbidden_diffs.append(f"services.{svc}")

    base_admin = copy.deepcopy(base_services[ADMIN_SERVICE_NAME] or {})
    over_admin = copy.deepcopy(over_services[ADMIN_SERVICE_NAME] or {})

    if over_admin.get("build") is not None:
        raise ConfigDiffError(
            "build_not_disabled_in_override",
            "override rendered config still contains services.admin.build; cannot prove build will not execute",
        )
    if over_admin.get("image") != parsed_ref["ref"]:
        raise ConfigDiffError(
            "target_image_not_applied",
            f"override services.admin.image {over_admin.get('image')!r} != {parsed_ref['ref']!r}",
        )

    base_admin.pop("build", None)
    base_admin.pop("image", None)
    over_admin.pop("build", None)
    over_admin.pop("image", None)

    for key in sorted(set(base_admin.keys()) | set(over_admin.keys())):
        if base_admin.get(key) != over_admin.get(key):
            forbidden_diffs.append(f"services.admin.{key}")

    if forbidden_diffs:
        raise ConfigDiffError(
            "forbidden_compose_diff",
            f"Compose diff touched forbidden paths outside services.admin.image: {', '.join(forbidden_diffs)}",
            {"forbidden_diffs": forbidden_diffs},
        )

    return {
        "ok": True,
        "project_name": override.get("name"),
        "changed_paths": ["services.admin.image"],
        "build_disabled": True,
        "target_image_ref": parsed_ref["ref"],
        "temporary_override_only": True,
        "persistent_template_modified": False,
    }


class _RedirectBlockedError(Exception):
    def __init__(self, status_code: int, location: str):
        super().__init__(f"HTTP redirect {status_code} blocked")
        self.status_code = status_code
        self.location = location


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Strict urllib redirect handler that refuses ALL 30x redirects before any second-hop contact."""

    def http_error_301(self, req, fp, code, msg, headers):
        fp.close()
        raise _RedirectBlockedError(int(code), "")

    http_error_302 = http_error_303 = http_error_307 = http_error_308 = http_error_301


def _decode_http_body(raw_bytes: bytes, content_encoding: str) -> bytes:
    enc = (content_encoding or "").strip().lower()
    if not enc or enc == "identity":
        return raw_bytes
    if enc == "gzip":
        return gzip.decompress(raw_bytes)
    if enc == "deflate":
        try:
            return zlib.decompress(raw_bytes)
        except zlib.error:
            return zlib.decompress(raw_bytes, -zlib.MAX_WBITS)
    raise ExternalVisibilityError("unsupported_content_encoding", f"unsupported Content-Encoding {enc!r}")


def _http_get_no_redirect(url: str, *, headers: dict[str, str] | None = None, timeout_seconds: float = 10.0) -> dict:
    """Perform a single HTTP GET with redirects unconditionally disabled."""
    req_headers = {"Accept-Encoding": "gzip, deflate", "User-Agent": "kirastream-admin-recovery-probe/1.0"}
    if headers:
        req_headers.update(headers)
    req = urllib.request.Request(url, headers=req_headers, method="GET")
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirectHandler())
    try:
        with opener.open(req, timeout=timeout_seconds) as resp:
            raw = resp.read()
            ctype = resp.headers.get("Content-Type", "")
            cenc = resp.headers.get("Content-Encoding", "")
            body = _decode_http_body(raw, cenc)
            return {
                "status": int(resp.status),
                "content_type": ctype,
                "content_encoding": cenc,
                "body": body,
                "redirect_blocked": False,
            }
    except _RedirectBlockedError as exc:
        return {
            "status": exc.status_code,
            "content_type": "",
            "content_encoding": "",
            "body": b"",
            "redirect_blocked": True,
        }
    except urllib.error.HTTPError as exc:
        with exc:
            raw = exc.read() if not 300 <= exc.code < 400 else b""
        ctype = exc.headers.get("Content-Type", "") if exc.headers else ""
        cenc = exc.headers.get("Content-Encoding", "") if exc.headers else ""
        try:
            body = _decode_http_body(raw, cenc)
        except Exception:
            body = raw
        return {
            "status": int(exc.code),
            "content_type": ctype,
            "content_encoding": cenc,
            "body": body,
            "redirect_blocked": 300 <= exc.code < 400,
        }


class _HtmlAssetExtractor(HTMLParser):
    def __init__(self):
        super().__init__()
        self.assets: list[tuple[str, str]] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        attr_map = {k.lower(): (v or "") for k, v in attrs}
        t = tag.lower()
        if t == "script" and attr_map.get("src"):
            self.assets.append(("js", attr_map["src"]))
        elif t == "link":
            rel = attr_map.get("rel", "").lower().split()
            if "stylesheet" in rel and attr_map.get("href"):
                self.assets.append(("css", attr_map["href"]))


def _content_type_matches(actual_header: str, expected_type: str) -> bool:
    actual_media = (actual_header or "").split(";", 1)[0].strip().lower()
    expected_media = expected_type.split(";", 1)[0].strip().lower()
    if actual_media == expected_media:
        return True
    js_types = {"application/javascript", "text/javascript", "application/x-javascript"}
    if expected_media in js_types and actual_media in js_types:
        return True
    return False


def _looks_like_html_document(body: bytes, content_type: str) -> bool:
    media = (content_type or "").split(";", 1)[0].strip().lower()
    if media == "text/html":
        return True
    head = body[:256].lstrip().lower()
    return head.startswith(b"<!doctype html") or head.startswith(b"<html")


def build_static_manifest_from_dir(dist_dir: str | Path, *, source: str = "trusted_history") -> dict:
    """Compute a trusted static asset manifest (HTML + referenced JS/CSS) from a verified historical dist directory."""
    root = Path(dist_dir)
    index_path = root / "index.html"
    if not index_path.is_file():
        raise IdentityError("missing_index_html", f"index.html not found in {root}")
    html_bytes = index_path.read_bytes()
    parser = _HtmlAssetExtractor()
    parser.feed(html_bytes.decode("utf-8", errors="replace"))
    assets = {
        "/": {
            "sha256": hashlib.sha256(html_bytes).hexdigest(),
            "content_type": "text/html",
        }
    }
    for kind, ref in parser.assets:
        resolved = urllib.parse.urljoin("/", ref)
        rel_path = resolved.lstrip("/")
        target_file = (root / rel_path).resolve()
        if root.resolve() not in target_file.parents or not target_file.is_file():
            raise IdentityError("missing_referenced_asset", f"referenced asset {resolved!r} missing in {root}")
        data = target_file.read_bytes()
        assets[resolved] = {
            "sha256": hashlib.sha256(data).hexdigest(),
            "content_type": "application/javascript" if kind == "js" else "text/css",
        }
    return {
        "source": source,
        "entry_path": "/",
        "assets": assets,
    }


def probe_static_assets(
    origin_base_url: str,
    external_base_url: str,
    trusted_manifest: dict,
    *,
    timeout_seconds: float = 10.0,
    expected_origin_host_header: str | None = None,
) -> dict:
    """Non-executing static asset verifier comparing origin & external entry against a trusted manifest."""
    _validate_trusted_manifest(trusted_manifest, "target")
    origin_base = normalize_origin(origin_base_url)
    external_base = normalize_origin(external_base_url)
    entry_path = trusted_manifest.get("entry_path", "/")
    manifest_assets = trusted_manifest["assets"]

    origin_headers = {"Host": expected_origin_host_header} if expected_origin_host_header else None
    failures: list[dict] = []
    asset_reports: dict[str, dict] = {}
    request_counts = {"origin": 0, "external": 0}

    def fetch_one(side: str, base: str, path: str) -> dict:
        request_counts[side] += 1
        hdrs = origin_headers if side == "origin" else None
        return _http_get_no_redirect(base + path, headers=hdrs, timeout_seconds=timeout_seconds)

    # 1. Fetch HTML entry from both origin and external
    entry_origin = fetch_one("origin", origin_base, entry_path)
    entry_external = fetch_one("external", external_base, entry_path)

    for side, resp, base in (
        ("origin", entry_origin, origin_base),
        ("external", entry_external, external_base),
    ):
        if resp["redirect_blocked"]:
            failures.append({"side": side, "path": entry_path, "reason": "unexpected_redirect", "status": resp["status"]})
            continue
        if resp["status"] != 200:
            failures.append({"side": side, "path": entry_path, "reason": "asset_http_error", "status": resp["status"]})
            continue
        parser = _HtmlAssetExtractor()
        parser.feed(resp["body"].decode("utf-8", errors="replace"))
        side_refs: set[str] = set()
        for _, raw_ref in parser.assets:
            joined = urllib.parse.urljoin(base + entry_path, raw_ref)
            parsed_ref = urllib.parse.urlsplit(joined)
            ref_origin = normalize_origin(f"{parsed_ref.scheme}://{parsed_ref.netloc}")
            if ref_origin != base or parsed_ref.query or parsed_ref.fragment:
                failures.append({"side": side, "path": entry_path, "reason": "external_asset_origin_forbidden"})
                continue
            side_refs.add(parsed_ref.path)
        expected_non_entry = set(manifest_assets.keys()) - {entry_path}
        if side_refs != expected_non_entry:
            failures.append(
                {
                    "side": side,
                    "path": entry_path,
                    "reason": "html_asset_reference_mismatch",
                    "missing_refs": sorted(expected_non_entry - side_refs),
                    "unexpected_count": len(side_refs - expected_non_entry),
                }
            )

    all_paths = [entry_path] + sorted(set(manifest_assets) - {entry_path})
    for path in all_paths:
        expected = manifest_assets.get(path)
        if path == entry_path:
            o_resp, e_resp = entry_origin, entry_external
        else:
            o_resp = fetch_one("origin", origin_base, path)
            e_resp = fetch_one("external", external_base, path)

        o_digest = hashlib.sha256(o_resp["body"]).hexdigest() if o_resp["status"] == 200 else None
        e_digest = hashlib.sha256(e_resp["body"]).hexdigest() if e_resp["status"] == 200 else None
        expected_digest = expected["sha256"] if expected else None
        expected_ctype = expected["content_type"] if expected else None
        is_code_asset = path.endswith(".js") or path.endswith(".css") or (
            expected_ctype is not None and ("javascript" in expected_ctype.lower() or "text/css" in expected_ctype.lower())
        )

        for side, resp, digest in (("origin", o_resp, o_digest), ("external", e_resp, e_digest)):
            if resp["redirect_blocked"]:
                failures.append({"side": side, "path": path, "reason": "unexpected_redirect", "status": resp["status"]})
                continue
            if resp["status"] != 200:
                failures.append({"side": side, "path": path, "reason": "asset_http_error", "status": resp["status"]})
                continue
            if is_code_asset and _looks_like_html_document(resp["body"], resp["content_type"]):
                failures.append(
                    {
                        "side": side,
                        "path": path,
                        "reason": "spa_html_fallback_for_asset",
                        "status": resp["status"],
                        "content_type": resp["content_type"],
                    }
                )
                continue
            if expected_ctype and not _content_type_matches(resp["content_type"], expected_ctype):
                failures.append(
                    {
                        "side": side,
                        "path": path,
                        "reason": "wrong_content_type",
                        "expected": expected_ctype,
                        "actual": resp["content_type"],
                    }
                )
            if expected_digest and digest != expected_digest:
                if side == "external" and o_digest == expected_digest:
                    failures.append({"side": side, "path": path, "reason": "stale_external_cache_or_proxy_mismatch"})
                else:
                    failures.append({"side": side, "path": path, "reason": f"{side}_digest_mismatch"})

        if o_digest and e_digest and o_digest != e_digest:
            if not any(f["path"] == path and f["reason"] == "stale_external_cache_or_proxy_mismatch" for f in failures):
                failures.append({"side": "external", "path": path, "reason": "origin_external_mismatch"})

        asset_reports[path] = {
            "origin_status": o_resp["status"],
            "external_status": e_resp["status"],
            "origin_content_type": o_resp["content_type"],
            "external_content_type": e_resp["content_type"],
            "origin_sha256": o_digest,
            "external_sha256": e_digest,
            "expected_sha256": expected_digest,
            "matched": bool(
                expected_digest
                and o_resp["status"] == 200
                and e_resp["status"] == 200
                and o_digest == expected_digest
                and e_digest == expected_digest
                and (not expected_ctype or (
                    _content_type_matches(o_resp["content_type"], expected_ctype)
                    and _content_type_matches(e_resp["content_type"], expected_ctype)
                ))
            ),
        }

    return {
        "ok": len(failures) == 0,
        "target_alias": "admin_static_entry",
        "executed_js": False,
        "request_counts": request_counts,
        "assets": asset_reports,
        "failures": failures,
    }


def _verify_exact_overview_target(api_base_url: str, allowed_api_origin: str | None) -> str:
    """Verify exact (scheme, host, port, path == /api/v1/admin/overview) BEFORE attaching any auth header."""
    if not isinstance(api_base_url, str) or not api_base_url.strip():
        raise AuthorizationError("invalid_api_url", "api_base_url must be a non-empty string")
    parsed = urllib.parse.urlsplit(api_base_url.strip())
    if parsed.scheme not in ("http", "https") or not parsed.hostname:
        raise AuthorizationError("invalid_api_url", "api_base_url must be a valid http(s) URL")
    if parsed.username or parsed.password:
        raise AuthorizationError("api_url_userinfo_forbidden", "api_base_url must not contain credentials")
    if parsed.query or parsed.fragment:
        raise AuthorizationError("api_url_query_forbidden", "overview URL must not include query string or fragment")
    if parsed.path not in ("", "/", OVERVIEW_PATH):
        raise AuthorizationError(
            "invalid_overview_path",
            f"overview probe path must be {OVERVIEW_PATH!r}, got {parsed.path!r}",
        )
    origin = normalize_origin(f"{parsed.scheme}://{parsed.netloc}")
    if not allowed_api_origin:
        raise AuthorizationError("missing_allowed_origin", "explicit authorized origin required")
    if parsed.scheme != "https" and parsed.hostname not in ("127.0.0.1", "::1"):
        raise AuthorizationError("insecure_api_origin", "use HTTPS outside the isolated loopback drill")
    if origin != normalize_origin(allowed_api_origin):
        raise AuthorizationError("target_origin_mismatch", "overview API origin differs from permission")
    return origin + OVERVIEW_PATH


def _validate_overview_json(body: bytes, expected_server_version: str, expected_baseline_counts: dict) -> tuple[bool, list[str]]:
    try:
        payload = json.loads(body.decode("utf-8"))
    except Exception:
        return False, ["invalid_json_response"]
    if not isinstance(payload, dict):
        return False, ["overview_not_json_object"]
    errors: list[str] = []
    if payload.get(ADMIN_OVERVIEW_VERSION_FIELD) != expected_server_version:
        errors.append("server_version_mismatch")
    for field in ADMIN_OVERVIEW_NUMERIC_FIELDS:
        val = payload.get(field)
        if isinstance(val, bool) or not isinstance(val, int):
            errors.append(f"invalid_type:{field}")
        elif field in expected_baseline_counts and val != expected_baseline_counts[field]:
            errors.append(f"baseline_mismatch:{field}")
    return len(errors) == 0, errors


def probe_admin_overview(
    api_base_url: str,
    auth_policy: str,
    expected_server_version: str,
    expected_baseline_counts: dict,
    *,
    admin_token: str | None = None,
    login_session_cookie: str | None = None,
    timeout_seconds: float = 10.0,
    browser_capability: dict | None = None,
    previous_browser_readable: bool | None = None,
    allowed_api_origin: str | None = None,
    target_alias: str = "admin_api_overview",
) -> dict:
    """Strictly read-only GET /api/v1/admin/overview prober with redirects disabled and secret-free output."""
    if auth_policy not in ADMIN_AUTH_POLICIES:
        raise CompatibilityError("invalid_auth_policy", f"unsupported auth_policy: {auth_policy!r}")
    overview_url = _verify_exact_overview_target(api_base_url, allowed_api_origin)

    if (not expected_server_version or not isinstance(expected_baseline_counts, dict)
            or set(expected_baseline_counts) != set(ADMIN_OVERVIEW_NUMERIC_FIELDS)
            or any(type(v) is not int or v < 0 for v in expected_baseline_counts.values())):
        raise CompatibilityError("invalid_baseline", "version and six nonnegative integer counts required")
    checks: dict[str, dict] = {}
    request_count = 0
    redirect_blocked = False
    failure_reasons: list[str] = []
    restricted_client_readable = False

    def do_get(headers: dict[str, str] | None = None) -> dict:
        nonlocal request_count, redirect_blocked
        # Re-verify exact target immediately prior to any authenticated call.
        if headers and ("X-Admin-Token" in headers or "Cookie" in headers):
            _verify_exact_overview_target(overview_url, allowed_api_origin)
        request_count += 1
        resp = _http_get_no_redirect(overview_url, headers=headers, timeout_seconds=timeout_seconds)
        if resp["redirect_blocked"]:
            redirect_blocked = True
        return resp

    if auth_policy == "token":
        unauth = do_get()
        if unauth["redirect_blocked"]:
            checks["unauthenticated"] = {"status": unauth["status"], "redirect_blocked": True, "ok": False}
            failure_reasons.append("redirect_rejected")
        else:
            code = ""
            try:
                code = str(json.loads(unauth["body"].decode("utf-8")).get("code", ""))
            except Exception:
                code = ""
            unauth_ok = unauth["status"] == 401 and code == "UNAUTHORIZED"
            checks["unauthenticated"] = {"status": unauth["status"], "error_code": "UNAUTHORIZED" if unauth_ok else None, "ok": unauth_ok}
            if not unauth_ok:
                failure_reasons.append("unauthenticated_not_401_unauthorized")

            wrong_token = "invalid-probe-token-never-authorized"
            if admin_token and wrong_token == admin_token:
                wrong_token = "invalid-probe-token-alt"
            wrong = do_get(headers={"X-Admin-Token": wrong_token})
            if wrong["redirect_blocked"]:
                checks["wrong_token"] = {"status": wrong["status"], "redirect_blocked": True, "ok": False}
                failure_reasons.append("redirect_rejected")
            else:
                wrong_code = ""
                try:
                    wrong_code = str(json.loads(wrong["body"].decode("utf-8")).get("code", ""))
                except Exception:
                    wrong_code = ""
                wrong_ok = wrong["status"] == 401 and wrong_code == "UNAUTHORIZED"
                checks["wrong_token"] = {"status": wrong["status"], "error_code": "UNAUTHORIZED" if wrong_ok else None, "ok": wrong_ok}
                if not wrong_ok:
                    failure_reasons.append("wrong_token_not_401_unauthorized")

                if not admin_token or not (unauth_ok and wrong_ok):
                    checks["authorized_restricted"] = {"status": None, "ok": False}
                    failure_reasons.append("missing_restricted_probe_token" if not admin_token else "policy_mismatch")
                else:
                    auth_resp = do_get(headers={"X-Admin-Token": admin_token})
                    if auth_resp["redirect_blocked"]:
                        checks["authorized_restricted"] = {
                            "status": auth_resp["status"],
                            "redirect_blocked": True,
                            "ok": False,
                        }
                        failure_reasons.append("redirect_rejected")
                    else:
                        valid_body, body_errs = (
                            _validate_overview_json(auth_resp["body"], expected_server_version, expected_baseline_counts)
                            if auth_resp["status"] == 200
                            else (False, ["http_status_not_200"])
                        )
                        auth_ok = auth_resp["status"] == 200 and valid_body
                        restricted_client_readable = auth_ok
                        checks["authorized_restricted"] = {
                            "status": auth_resp["status"],
                            "schema_and_baseline_ok": valid_body,
                            "field_errors": body_errs,
                            "ok": auth_ok,
                        }
                        if not auth_ok:
                            failure_reasons.append("authorized_overview_failed")

    elif auth_policy == "tokenless":
        resp = do_get()
        if resp["redirect_blocked"]:
            checks["tokenless_read"] = {"status": resp["status"], "redirect_blocked": True, "ok": False}
            failure_reasons.append("redirect_rejected")
        else:
            valid_body, body_errs = (
                _validate_overview_json(resp["body"], expected_server_version, expected_baseline_counts)
                if resp["status"] == 200
                else (False, ["http_status_not_200"])
            )
            ok_read = resp["status"] == 200 and valid_body
            restricted_client_readable = ok_read
            checks["tokenless_read"] = {
                "status": resp["status"],
                "schema_and_baseline_ok": valid_body,
                "field_errors": body_errs,
                "ok": ok_read,
            }
            if not ok_read:
                failure_reasons.append("tokenless_overview_failed")

    elif auth_policy == "login_layer":
        unauth = do_get()
        if unauth["redirect_blocked"]:
            checks["unauthenticated"] = {"status": unauth["status"], "redirect_blocked": True, "ok": False}
            failure_reasons.append("redirect_rejected")
        else:
            denied_ok = unauth["status"] in (401, 403)
            checks["unauthenticated"] = {"status": unauth["status"], "ok": denied_ok}
            if not denied_ok:
                failure_reasons.append("login_layer_unauthenticated_not_denied")

            if not login_session_cookie or not denied_ok:
                checks["valid_session"] = {"status": None, "ok": False}
                failure_reasons.append("missing_login_session_cookie" if not login_session_cookie else "policy_mismatch")
            else:
                sess = do_get(headers={"Cookie": login_session_cookie})
                if sess["redirect_blocked"]:
                    checks["valid_session"] = {"status": sess["status"], "redirect_blocked": True, "ok": False}
                    failure_reasons.append("redirect_rejected")
                else:
                    valid_body, body_errs = (
                        _validate_overview_json(sess["body"], expected_server_version, expected_baseline_counts)
                        if sess["status"] == 200
                        else (False, ["http_status_not_200"])
                    )
                    sess_ok = sess["status"] == 200 and valid_body
                    restricted_client_readable = sess_ok
                    checks["valid_session"] = {
                        "status": sess["status"],
                        "schema_and_baseline_ok": valid_body,
                        "field_errors": body_errs,
                        "ok": sess_ok,
                    }
                    if not sess_ok:
                        failure_reasons.append("login_layer_session_read_failed")

    # Separate browser readability from restricted-client readability; never fabricate browser login.
    if browser_capability is not None:
        browser_readable = bool(browser_capability.get("readable"))
        browser_session_verified = bool(browser_capability.get("login_session_verified", False))
    elif auth_policy == "token":
        browser_readable = False
        browser_session_verified = False
    else:
        browser_readable = None
        browser_session_verified = False

    if browser_readable is None:
        browser_status = "not_observed"
    elif auth_policy == "token":
        browser_status = "restricted_by_policy" if not browser_readable else "readable"
    elif auth_policy == "tokenless":
        browser_status = "readable_without_login" if browser_readable else "unreadable"
    else:
        browser_status = "authenticated_session_verified" if browser_session_verified else "unauthenticated_or_blocked"

    browser_degraded = bool(previous_browser_readable is True and not browser_readable)
    if browser_degraded:
        failure_reasons.append("browser_readability_degraded")

    browser_login_claimed = bool(auth_policy == "login_layer" and browser_session_verified)

    report = {
        "ok": len(failure_reasons) == 0,
        "target_alias": target_alias,
        "auth_policy": auth_policy,
        "redirect_blocked": redirect_blocked,
        "request_count": request_count,
        "restricted_client_readable": restricted_client_readable,
        "browser_readable": browser_readable,
        "browser_status": browser_status,
        "browser_degraded": browser_degraded,
        "browser_token_injected": False,
        "browser_login_claimed": browser_login_claimed,
        "checks": checks,
        "failure_reasons": list(dict.fromkeys(failure_reasons)),
    }
    return sanitize_probe_report(report)


class BrowserNetworkPolicy:
    """Network-layer allowlist enforced BEFORE opening the auto-fetching Admin page."""

    def __init__(
        self,
        admin_origin: str,
        expected_api_origin: str,
        approved_static_paths: set[str] | list[str],
        *,
        allow_overview: bool = True,
        network_restriction_available: bool = True,
        target_has_real_user_data: bool = False,
        auth_policy: str = "token",
    ):
        self.admin_origin = normalize_origin(admin_origin)
        self.expected_api_origin = normalize_origin(expected_api_origin)
        self.approved_static_paths = set(approved_static_paths)
        self.allow_overview = allow_overview
        self.network_restriction_available = network_restriction_available
        self.target_has_real_user_data = target_has_real_user_data
        self.auth_policy = auth_policy

    def can_open_page(self) -> tuple[bool, str | None]:
        if self.target_has_real_user_data:
            return False, "browser_probe_forbidden_on_real_user_data"
        if not self.network_restriction_available:
            return False, "browser_network_restriction_unavailable"
        return True, None

    def evaluate_request(self, method: str, url: str, headers: dict[str, str] | None = None) -> dict:
        upper_method = str(method or "").upper()
        parsed = urllib.parse.urlsplit(str(url or ""))
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            return {"action": "block", "reason": "invalid_request_url", "never_mock_200": True}
        req_origin = normalize_origin(f"{parsed.scheme}://{parsed.netloc}")
        path = parsed.path or "/"
        hdrs = {str(k).lower(): str(v) for k, v in (headers or {}).items()}

        if {"cookie", "authorization", "x-admin-token", "proxy-authorization"} & hdrs.keys():
            return {"action": "block", "reason": "browser_token_forbidden", "never_mock_200": True}

        if upper_method in WRITE_HTTP_METHODS or (upper_method, path) in ADMIN_WRITE_ENDPOINTS:
            return {"action": "block", "reason": "admin_write_forbidden", "never_mock_200": True}

        if upper_method == "OPTIONS":
            if self.allow_overview and req_origin == self.expected_api_origin and path == OVERVIEW_PATH and not parsed.query:
                return {"action": "allow", "reason": "cors_preflight", "never_mock_200": True}
            return {"action": "block", "reason": "unapproved_preflight", "never_mock_200": True}

        if upper_method != "GET":
            return {"action": "block", "reason": "unsupported_method", "never_mock_200": True}

        if req_origin == self.admin_origin and path in self.approved_static_paths and not parsed.query:
            return {"action": "allow", "reason": "approved_static_asset", "never_mock_200": True}

        if req_origin == self.expected_api_origin:
            if path == OVERVIEW_PATH and not parsed.query:
                if self.allow_overview:
                    return {"action": "allow", "reason": "approved_overview", "never_mock_200": True}
                return {"action": "block", "reason": "overview_not_allowed_for_browser", "never_mock_200": True}
            if path in ADMIN_EXTRA_AUTO_FETCH_PATHS:
                return {"action": "block", "reason": "non_overview_endpoint_blocked", "never_mock_200": True}
            if path.startswith("/api/"):
                return {"action": "block", "reason": "unapproved_api_endpoint", "never_mock_200": True}

        if req_origin == self.admin_origin:
            return {"action": "block", "reason": "unapproved_static_path", "never_mock_200": True}

        return {"action": "block", "reason": "unapproved_origin", "never_mock_200": True}


def audit_browser_requests(
    policy: BrowserNetworkPolicy,
    server_observed_requests: list[dict],
    *,
    intercepted_requests: list[dict] | None = None,
    mock_responses_used: bool = False,
) -> dict:
    """Audit observed server hits and browser-interception decisions for strict read-only overview isolation."""
    can_open, gap_reason = policy.can_open_page()
    if not can_open:
        return {
            "ok": False,
            "page_opened": False,
            "browser_verification_gap": gap_reason,
            "disallowed_server_hits": 0,
            "write_hits": 0,
        }

    counts = {
        "static_hits": 0,
        "overview_hits": 0,
        "preflight_hits": 0,
        "history_hits": 0,
        "filter_words_hits": 0,
        "ai_index_hits": 0,
        "write_hits": 0,
        "disallowed_server_hits": 0,
        "blocked_by_browser": 0,
        "token_header_hits": 0,
    }
    violations: list[str] = []

    if mock_responses_used:
        violations.append("mock_200_responses_forbidden")

    for req in intercepted_requests or ():
        if req.get("action") == "block":
            counts["blocked_by_browser"] += 1
        if req.get("mocked_200") is True:
            violations.append("mock_200_responses_forbidden")

    for req in server_observed_requests:
        method = str(req.get("method", "GET")).upper()
        url = str(req.get("url", ""))
        headers = req.get("headers") or {}
        lower_headers = {str(k).lower(): str(v) for k, v in headers.items()}
        if "x-admin-token" in lower_headers or "authorization" in lower_headers:
            counts["token_header_hits"] += 1
            violations.append("browser_sent_token_header")

        parsed = urllib.parse.urlsplit(url)
        path = parsed.path or "/"
        if method in WRITE_HTTP_METHODS or (method, path) in ADMIN_WRITE_ENDPOINTS:
            counts["write_hits"] += 1
        if path == "/api/v1/sync/history":
            counts["history_hits"] += 1
        elif path == "/api/v1/admin/filter/words":
            counts["filter_words_hits"] += 1
        elif path == "/api/v1/admin/ai/index-status":
            counts["ai_index_hits"] += 1

        decision = policy.evaluate_request(method, url, headers)
        if decision["action"] == "allow":
            if decision["reason"] == "approved_static_asset":
                counts["static_hits"] += 1
            elif decision["reason"] == "approved_overview":
                counts["overview_hits"] += 1
            elif decision["reason"] == "cors_preflight":
                counts["preflight_hits"] += 1
        else:
            counts["disallowed_server_hits"] += 1
            violations.append(f"disallowed_server_hit:{decision['reason']}")

    return sanitize_probe_report(
        {
            "ok": len(violations) == 0,
            "page_opened": True,
            "browser_verification_gap": None,
            "counts": counts,
            "violations": list(dict.fromkeys(violations)),
        }
    )


def sanitize_probe_report(report_obj, *, secret_values: list[str] | set[str] | None = None):
    """Recursively strip forbidden sensitive keys, query strings, and secret values from any report object."""
    secrets = [s for s in (secret_values or ()) if isinstance(s, str) and s]

    def clean(obj):
        if isinstance(obj, dict):
            out = {}
            for k, v in obj.items():
                key_lower = str(k).lower()
                if key_lower in SENSITIVE_KEY_NAMES:
                    continue
                out[k] = clean(v)
            return out
        if isinstance(obj, list):
            return [clean(item) for item in obj]
        if isinstance(obj, tuple):
            return [clean(item) for item in obj]
        if isinstance(obj, str):
            text = obj
            for secret in secrets:
                if secret in text:
                    text = text.replace(secret, "[REDACTED]")
            if "?" in text and (text.startswith("http://") or text.startswith("https://") or text.startswith("/api/")):
                text = text.split("?", 1)[0]
            return text
        return obj

    return clean(report_obj)


def assert_no_secrets_leaked(text_or_obj, secret_values: list[str] | set[str] | None = None) -> tuple[bool, list[str]]:
    """Verify zero secret values, auth headers, query strings, or raw sensitive keys exist in logs/reports."""
    serialized = (
        text_or_obj
        if isinstance(text_or_obj, str)
        else json.dumps(text_or_obj, ensure_ascii=False, sort_keys=True)
    )
    findings: list[str] = []
    for idx, secret in enumerate(secret_values or ()):
        if isinstance(secret, str) and secret and secret in serialized:
            findings.append(f"secret_value_leaked:{idx}")
    for pat in SENSITIVE_TEXT_PATTERNS:
        if pat.search(serialized):
            findings.append(f"sensitive_pattern:{pat.pattern}")
    if isinstance(text_or_obj, (dict, list)):
        def walk_keys(node):
            if isinstance(node, dict):
                for k, v in node.items():
                    if str(k).lower() in SENSITIVE_KEY_NAMES:
                        findings.append(f"forbidden_key:{k}")
                    walk_keys(v)
            elif isinstance(node, list):
                for item in node:
                    walk_keys(item)
        walk_keys(text_or_obj)
    return len(findings) == 0, list(dict.fromkeys(findings))


def evaluate_admin_rollback(
    operation_state: dict,
    live_state: dict | None,
    permit: dict,
    original_api_compat: dict | None,
    lock_state: dict | None,
    *,
    now: datetime | str | None = None,
    revoked_permits: set[str] | list[str] | None = None,
) -> dict:
    """Decide whether conditional single-service rollback is safe or whether to freeze for forward-fix."""
    base = {
        "operation_id": operation_state.get("operation_id"),
        "touch_other_services": False,
        "post_rollback_reverify_required": False,
    }
    if (operation_state.get("operation_id") != permit.get("operation_id")
            or operation_state.get("applied_config_fingerprint") != permit.get("config_fingerprints", {}).get("target")):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "wrong_operation"}
    if operation_state.get("outcome") != "failed" or operation_state.get("failure_confirmed") is not True:
        return {**base, "action": "freeze_readback_first", "rollback": False, "reason": "failure_not_confirmed"}

    if not permit.get("rollback_allowed"):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "rollback_not_permitted"}

    try:
        validate_admin_recovery_permit(permit, now=now, revoked_permits=revoked_permits)
    except AdminRecoveryError as exc:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": exc.code}

    if not lock_state or not lock_state.get("held") or lock_state.get("owner_operation_id") != permit["operation_id"]:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "lock_not_held_by_operation"}
    if (not lock_state.get("expires_at") or _utc_now(now) >= _parse_iso_utc(lock_state["expires_at"])
            or lock_state.get("timed_out") or lock_state.get("bypass_writers") or lock_state.get("manual_concurrent_edit")):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "lock_integrity_compromised"}

    if operation_state.get("rollback_attempts") != 0:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "rollback_already_attempted"}

    if not isinstance(live_state, dict) or not live_state.get("running"):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "live_instance_unknown"}

    if live_state.get("external_takeover") is True:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "external_takeover_detected"}

    if live_state.get("container_id") != operation_state.get("replaced_container_id"):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "container_ownership_lost"}

    if live_state.get("image_id") != permit.get("target_local_image_id"):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "image_ownership_lost"}

    if live_state.get("config_fingerprint") != operation_state.get("applied_config_fingerprint"):
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "config_ownership_lost"}

    if operation_state.get("original_artifacts_available") is not True:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "original_artifacts_unavailable"}

    if not isinstance(original_api_compat, dict) or original_api_compat.get("ok") is not True:
        return {**base, "action": "freeze_forward_fix", "rollback": False, "reason": "original_image_incompatible"}

    return {
        **base,
        "action": "rollback_once",
        "rollback": True,
        "reason": "safe_conditional_rollback_approved",
        "restore_image_ref": permit["current_image_ref"],
        "restore_local_image_id": permit["current_local_image_id"],
        "restore_config_fingerprint": permit["config_fingerprints"]["current"],
        "post_rollback_reverify_required": True,
        "touch_other_services": False,
    }


def resolve_admin_interruption(
    event_type: str,
    operation_state: dict,
    *,
    live_state: dict | None = None,
    incoming_event: dict | None = None,
    permit: dict | None = None,
) -> dict:
    """Resolve disconnect, lost receipt, late/duplicate/wrong-target notifications, takeover, revocation, and stop."""
    ev = str(event_type or "").strip().lower()
    op_id = operation_state.get("operation_id")
    origin_attempt = operation_state.get("origin_attempt")
    cleanup_items = [
        "browser_and_polling",
        "network_connections",
        "temp_compose_override",
        "temp_auth_materials",
        "recovery_lock",
    ]

    if ev in ("duplicate_notification", "wrong_target_notification", "notification"):
        inc = incoming_event or {}
        if (
            inc.get("host_id") != operation_state.get("host_id")
            or inc.get("compose_project") != operation_state.get("compose_project")
            or inc.get("service") != ADMIN_SERVICE_NAME
            or inc.get("operation_id") != op_id
        ):
            return {
                "action": "ignore_wrong_target",
                "replay_allowed": False,
                "overwrite_live": False,
                "other_platforms_affected": False,
            }
        seen_ids = set(operation_state.get("seen_notification_ids", ()))
        notif_id = inc.get("notification_id")
        if ev == "duplicate_notification" or (notif_id and notif_id in seen_ids):
            return {
                "action": "ignore_duplicate",
                "replay_allowed": False,
                "overwrite_live": False,
                "other_platforms_affected": False,
            }

    if ev in ("disconnect", "lost_receipt", "late_operation", "successor_completed"):
        if not isinstance(live_state, dict) or live_state.get("reachable") is False:
            return {
                "action": "freeze_readback_required",
                "replay_allowed": False,
                "overwrite_live": False,
                "readback_key": {"operation_id": op_id, "origin_attempt": origin_attempt},
                "other_platforms_affected": False,
            }
        target_id = (permit or {}).get("target_local_image_id") or operation_state.get("target_local_image_id")
        current_id = (permit or {}).get("current_local_image_id") or operation_state.get("current_local_image_id")
        live_image = live_state.get("image_id")
        live_owner = live_state.get("operation_id")

        if live_image == target_id and (live_owner in (None, op_id)):
            return {
                "action": "verify_only_no_replay",
                "replay_allowed": False,
                "overwrite_live": False,
                "reason": "already_switched_readback_confirmed",
                "other_platforms_affected": False,
            }
        if live_image not in (None, current_id, target_id) or (live_owner and live_owner != op_id):
            return {
                "action": "abort_no_overwrite",
                "replay_allowed": False,
                "overwrite_live": False,
                "reason": "successor_instance_already_running",
                "other_platforms_affected": False,
            }
        return {
            "action": "stopped_not_applied",
            "replay_allowed": False,
            "overwrite_live": False,
            "reason": "pre_switch_state_recheck_required",
            "other_platforms_affected": False,
        }

    if ev in ("permit_revoked", "cancelled", "deactivated", "force_stop"):
        return {
            "action": "block_new_actions_and_cleanup",
            "admin_new_actions_blocked": True,
            "original_operation_traceable": True,
            "in_flight_requires_readback": bool(operation_state.get("in_flight")),
            "other_platforms_affected": False,
            "independent_tasks_affected": False,
            "cleanup_required": cleanup_items,
        }

    return {
        "action": "freeze_unknown_event",
        "replay_allowed": False,
        "overwrite_live": False,
        "other_platforms_affected": False,
    }


class RecoveryMutexLock:
    """Bounded exclusive file lock for live Docker Compose Admin recovery drills."""

    def __init__(self, lock_path: str | Path, operation_id: str, ttl_seconds: int = 120):
        self.lock_path = Path(lock_path)
        self.operation_id = operation_id
        self.ttl_seconds = ttl_seconds
        self.nonce = os.urandom(16).hex()
        self._acquired = False

    def acquire(self, now: datetime | None = None) -> dict:
        now_dt = _utc_now(now)
        expires_dt = datetime.fromtimestamp(now_dt.timestamp() + self.ttl_seconds, tz=timezone.utc)
        payload = {
            "operation_id": self.operation_id,
            "pid": os.getpid(),
            "nonce": self.nonce,
            "acquired_at": now_dt.isoformat(),
            "expires_at": expires_dt.isoformat(),
        }
        self.lock_path.parent.mkdir(parents=True, exist_ok=True)
        try:
            fd = os.open(str(self.lock_path), os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError as exc:
            raise LockError("lock_held_by_other", f"recovery lock already exists: {self.lock_path}") from exc
        with os.fdopen(fd, "w", encoding="utf-8") as handle:
            json.dump(payload, handle, sort_keys=True)
        self._acquired = True
        return {
            "held": True,
            "owner_operation_id": self.operation_id,
            "expires_at": expires_dt.isoformat(),
            "timed_out": False,
            "bypass_writers": [],
            "manual_concurrent_edit": False,
        }

    def inspect(self, now: datetime | None = None) -> dict:
        if not self.lock_path.is_file():
            return {"held": False, "owner_operation_id": None}
        data = json.loads(self.lock_path.read_text(encoding="utf-8"))
        expired = _utc_now(now) >= _parse_iso_utc(data["expires_at"])
        return {
            "held": (self._acquired and data.get("operation_id") == self.operation_id
                     and data.get("nonce") == self.nonce and not expired),
            "owner_operation_id": data.get("operation_id"),
            "expires_at": data.get("expires_at"),
            "timed_out": expired,
            "bypass_writers": [],
            "manual_concurrent_edit": False,
        }

    def release(self) -> bool:
        if not self.lock_path.is_file():
            self._acquired = False
            return False
        try:
            data = json.loads(self.lock_path.read_text(encoding="utf-8"))
        except Exception:
            return False
        if (not self._acquired or not isinstance(data, dict) or data.get("nonce") != self.nonce
                or data.get("operation_id") != self.operation_id):
            return False
        self.lock_path.unlink()
        self._acquired = False
        return True


def cleanup_recovery_resources(
    *,
    temp_files: list[str | Path] | None = None,
    lock: RecoveryMutexLock | None = None,
    active_handles: list | None = None,
) -> dict:
    """Clean up temporary override/auth files, owned lock, and active browser/polling/network handles."""
    removed_files: list[str] = []
    remaining_files: list[str] = []
    for item in temp_files or ():
        p = Path(item)
        if p.exists():
            try:
                p.unlink()
                removed_files.append(str(p))
            except OSError:
                remaining_files.append(str(p))

    lock_released = lock is not None and lock.release()

    closed_handles = 0
    failed_handles = 0
    for handle in active_handles or ():
        try:
            if hasattr(handle, "close"):
                handle.close()
            elif hasattr(handle, "terminate"):
                handle.terminate()
            elif callable(handle):
                handle()
            closed_handles += 1
        except Exception:
            failed_handles += 1

    all_cleaned = not remaining_files and failed_handles == 0 and (lock is None or lock_released)
    return {
        "ok": all_cleaned,
        "all_cleaned": all_cleaned,
        "removed_files_count": len(removed_files),
        "remaining_files_count": len(remaining_files),
        "lock_released": lock_released,
        "closed_handles_count": closed_handles,
        "failed_handles_count": failed_handles,
    }


def verify_workflow_isolation(repo_root: str | Path) -> dict:
    """Verify Admin recovery introduces no new auto-deploy workflows/environments and does not pollute other platforms."""
    root = Path(repo_root)
    workflows_dir = root / ".github" / "workflows"
    checked: list[str] = []
    violations: list[str] = []
    for wf in sorted(workflows_dir.glob("*.yml")):
        text = wf.read_text(encoding="utf-8")
        checked.append(wf.name)
        if "admin_recovery.py" in text or "admin-production" in text:
            violations.append(f"unexpected_admin_workflow_hook:{wf.name}")
    ecs_compose = parse_compose_document(root / "deploy" / "docker-compose.ecs.yml")
    if ADMIN_SERVICE_NAME in (ecs_compose.get("services") or {}):
        violations.append("ecs_compose_unexpectedly_defines_admin")
    prod_compose = parse_compose_document(root / "deploy" / "docker-compose.prod.yml")
    prod_admin = (prod_compose.get("services") or {}).get(ADMIN_SERVICE_NAME) or {}
    if not prod_admin.get("build"):
        violations.append("prod_compose_admin_build_missing")
    return {
        "ok": len(violations) == 0,
        "workflows_checked": checked,
        "violations": violations,
        "web_client_ready": (root / "apps" / "web" / "package.json").is_file(),
    }


def _run_docker(argv: list[str], *, runner=None) -> subprocess.CompletedProcess:
    if runner:
        return runner(argv, text=True, capture_output=True)
    # Never inherit implicit orphan removal, an ambient daemon or a build default.
    env = dict(os.environ, COMPOSE_REMOVE_ORPHANS="0", COMPOSE_DOCKER_CLI_BUILD="0")
    env.pop("DOCKER_HOST", None)
    env.pop("DOCKER_CONTEXT", None)
    return subprocess.run(argv, text=True, capture_output=True, timeout=30, env=env)


def inspect_docker_admin_live_state(
    project_name: str,
    *,
    docker_context: str | None = None,
    runner=None,
) -> dict:
    """Read-only inspection of a running Docker Compose Admin service container and sibling containers."""
    prefix = ["docker"] + (["--context", docker_context] if docker_context else [])
    host = _run_docker(prefix + ["info", "--format", "{{.ID}}"], runner=runner)
    host_id = host.stdout.strip()
    if host.returncode or not host_id:
        raise UnknownStateError("docker_info_failed", "cannot verify daemon identity")
    ps_proc = _run_docker(
        prefix
        + [
            "ps", "--no-trunc",
            "-a",
            "--filter",
            f"label=com.docker.compose.project={project_name}",
            "--format",
            "{{.ID}}\t{{.Label \"com.docker.compose.service\"}}\t{{.State}}",
        ],
        runner=runner,
    )
    if ps_proc.returncode != 0:
        raise UnknownStateError("docker_ps_failed", ps_proc.stderr.strip() or "docker ps failed")

    admin_cid = None
    other_services: dict[str, dict] = {}
    for line in ps_proc.stdout.splitlines():
        if not line.strip():
            continue
        parts = line.split("\t")
        if len(parts) != 3:
            raise IdentityError("invalid_container_record", "incomplete project container identity")
        cid, svc, state = parts[0].strip(), parts[1].strip(), parts[2].strip()
        if not cid or not svc or svc in other_services or (svc == ADMIN_SERVICE_NAME and admin_cid):
            raise IdentityError("ambiguous_service", "service must identify exactly one container")
        if svc == ADMIN_SERVICE_NAME:
            admin_cid = cid
        else:
            other_services[svc] = {"container_id": cid, "state": state}

    if not admin_cid:
        return {
            "running": False,
            "host_id": host_id,
            "docker_context": docker_context or "default",
            "compose_project": project_name,
            "service": ADMIN_SERVICE_NAME,
            "container_id": "",
            "image_id": "",
            "other_services": other_services,
        }

    insp = _run_docker(prefix + ["inspect", admin_cid], runner=runner)
    if insp.returncode != 0:
        raise UnknownStateError("docker_inspect_failed", insp.stderr.strip() or "docker inspect failed")
    arr = json.loads(insp.stdout)
    obj = arr[0] if isinstance(arr, list) and arr else {}
    img_id = obj.get("Image", "")
    running = bool((obj.get("State") or {}).get("Running"))
    platform = ""
    if img_id:
        img_insp = _run_docker(prefix + ["image", "inspect", "--format", "{{.Os}}/{{.Architecture}}", img_id], runner=runner)
        if img_insp.returncode == 0:
            platform = img_insp.stdout.strip()

    result = {
        "running": running,
        "host_id": host_id,
        "docker_context": docker_context or "default",
        "compose_project": project_name,
        "service": ADMIN_SERVICE_NAME,
        "container_id": obj.get("Id", admin_cid),
        "image_id": img_id,
        "platform": platform,
        "compose_hash": ((obj.get("Config") or {}).get("Labels") or {}).get("com.docker.compose.config-hash"),
        "other_services": other_services,
    }
    return result


def inspect_prepulled_docker_images(image_refs: list[str], *, docker_context: str | None = None, runner=None) -> dict:
    """Inspect local pre-pulled Docker images by pinned ref to map RepoDigests, Image Id, and platform."""
    prefix = ["docker"] + (["--context", docker_context] if docker_context else [])
    result: dict[str, dict] = {}
    for ref in image_refs:
        proc = _run_docker(prefix + ["image", "inspect", ref], runner=runner)
        if proc.returncode != 0:
            continue
        arr = json.loads(proc.stdout)
        if not isinstance(arr, list) or not arr:
            continue
        obj = arr[0]
        repo_digests = obj.get("RepoDigests") or []
        result[ref] = {
            "local_image_id": obj.get("Id", ""),
            "repo_digests": repo_digests,
            "platform": f"{obj.get('Os', '')}/{obj.get('Architecture', '')}",
            "locally_built": len(repo_digests) == 0,
        }
    return result


def compose_fingerprint(rendered: dict, image_ref: str) -> str:
    """Hash the effective project with the pinned image and no build."""
    config = copy.deepcopy(rendered)
    admin = config["services"]["admin"]
    admin.pop("build", None)
    admin["image"] = parse_pinned_image_ref(image_ref)["ref"]
    data = json.dumps(config, sort_keys=True, separators=(",", ":")).encode()
    return "sha256:" + hashlib.sha256(data).hexdigest()


def _check_observations(permit, observed, live):
    # The independent operator verifies routing and compatibility. Docker supplies
    # daemon and container identities. Never use permit values as observations.
    for key in ("operation_id", "origin_attempt", "proxy_mapping", "auth_policy"):
        if json.dumps(observed.get(key), sort_keys=True) != json.dumps(permit[key], sort_keys=True):
            raise IdentityError("observation_mismatch", "independent observation differs: " + key)
    if observed.get("api_origin") != permit["expected_api_origin"]:
        raise IdentityError("api_origin_mismatch", "different observed API")
    for key in ("current_compatible", "target_compatible", "conflicts_cleared", "permission_active"):
        if observed.get(key) is not True:
            raise AuthorizationError("missing_preflight", "preflight failed: " + key)
    for service, key in (("api", "api_container_id"), ("caddy", "proxy_container_id")):
        actual = live["other_services"].get(service, {})
        if actual.get("state") != "running" or actual.get("container_id") != observed.get(key):
            raise IdentityError("dependency_changed", "recheck proxy and API before continuing")


def docker_apply_admin_switch(permit, compose_files, lock_file, *, observations=None,
                              env_file=None, execute=False, now=None, runner=None,
                              rollback=None, reread=None):
    """One locked path for dry runs, an isolated switch and conditional restoration."""
    validate_admin_recovery_permit(permit, now=now)
    project, context = permit["compose_project"], permit["docker_context"]
    before, after = ("current", "target") if rollback is None else ("target", "current")
    target = permit[after + "_image_ref"]
    expected_id = permit[after + "_local_image_id"]
    lock = RecoveryMutexLock(lock_file, permit["operation_id"])
    lock.acquire(now=_utc_now(now))
    try:
        def inspect():
            return inspect_docker_admin_live_state(project, docker_context=context, runner=runner)

        def render(cmd):
            proc = _run_docker(cmd + ["config", "--format", "json"], runner=runner)
            if proc.returncode:
                raise ConfigDiffError("compose_config_failed", "cannot render isolated configuration")
            return json.loads(proc.stdout)

        def service_hash(cmd):
            proc = _run_docker(cmd + ["config", "--hash", "admin"], runner=runner)
            parts = proc.stdout.split()
            if proc.returncode or len(parts) != 2 or parts[0] != "admin" or not SHA256_HEX_RE.fullmatch(parts[1]):
                raise ConfigDiffError("missing_compose_hash", "cannot verify running Admin configuration")
            return parts[1]

        def check_inputs():
            if reread and reread() != (permit, observations, rollback):
                raise AuthorizationError("inputs_changed", "recheck permission, observations and receipt")
            validate_admin_recovery_permit(permit, now=now)
            if not lock.inspect(now=_utc_now(now))["held"]:
                raise LockError("lock_lost", "exclusive access no longer verified")

        check_inputs()
        live = inspect()
        if not live.get("running") or live["host_id"] != permit["host_id"] or not live["platform"]:
            raise IdentityError("host_or_instance_mismatch", "missing or unexpected instance")
        _check_observations(permit, observations or {}, live)
        images = inspect_prepulled_docker_images(
            [permit["current_image_ref"], permit["target_image_ref"]], docker_context=context, runner=runner)
        for role in ("current", "target"):
            ref = permit[role + "_image_ref"]
            meta = images.get(ref, {})
            if (ref not in meta.get("repo_digests", []) or meta.get("platform") != live["platform"]
                    or meta.get("local_image_id") != permit[role + "_local_image_id"]):
                raise IdentityError("prepulled_image_mismatch", "unavailable or incompatible image")

        with tempfile.TemporaryDirectory(prefix="admin-recovery-") as private:
            override = Path(private) / "admin.yml"
            override.write_text(build_admin_override_compose(target)["yaml"], encoding="utf-8")
            command = build_admin_replace_command(project, compose_files, override,
                                                  docker_context=context, env_file=env_file)
            argv = command["argv"]
            base, over = render(command["base"]), render(command["override"])
            diff = verify_admin_compose_diff(base, over, target, expected_project_name=project)
            for role in ("current", "target"):
                fingerprint = compose_fingerprint(base, permit[role + "_image_ref"])
                if fingerprint != permit["config_fingerprints"][role]:
                    raise IdentityError("config_fingerprint_mismatch", "configuration differs from approved snapshot")
            expected_hash = service_hash(command["base"]) if rollback is None else rollback[0].get("applied_service_hash")
            if not expected_hash or live.get("compose_hash") != expected_hash:
                raise IdentityError("live_config_changed", "running Admin configuration does not match")
            target_hash = service_hash(command["override"])
            initial = dict(live, config_fingerprint=compose_fingerprint(base, permit[before + "_image_ref"]),
                           proxy_mapping=observations["proxy_mapping"], origin_attempt=observations["origin_attempt"])
            result = {"ok": True, "executed": False, "operation_id": permit["operation_id"],
                      "diff": diff, "temporary_override_only": True, "persistent_template_modified": False}
            if rollback is None:
                verify_admin_live_target(permit, initial, compose_config=base, pre_pulled_images=images,
                                         lock_state=lock.inspect(now=_utc_now(now)), now=now)
            else:
                state, compat = rollback
                decision = evaluate_admin_rollback(state, initial, permit, compat, lock.inspect(now=_utc_now(now)), now=now)
                if not decision["rollback"]:
                    return {"ok": False, "executed": False, "decision": decision}
                result.update(decision=decision, post_rollback_reverify_required=True)
            if not execute:
                return result
            if render(command["override"]) != over or inspect() != live:
                raise IdentityError("target_changed", "project or runtime changed during preflight")
            check_inputs()
            if _run_docker(argv, runner=runner).returncode:
                raise UnknownStateError("compose_up_failed", "inspect operation before continuing")
            post = inspect()
            if (not post.get("running") or post.get("compose_hash") != target_hash
                    or post["image_id"] != expected_id or post["host_id"] != live["host_id"]
                    or post["container_id"] == live["container_id"] or post["other_services"] != live["other_services"]
                    or render(command["base"]) != base):
                raise UnknownStateError("post_switch_mismatch", "freeze and recheck service and sibling identities")
            try:
                check_inputs()
            except (AdminRecoveryError, OSError, TypeError, ValueError, KeyError) as exc:
                raise UnknownStateError("post_switch_authority_lost", "freeze and recheck after write") from exc
            result.update(executed=True, previous_container_id=live["container_id"], verified_image_id=post["image_id"],
                          other_services_unchanged=True, applied_service_hash=target_hash,
                          applied_config_fingerprint=compose_fingerprint(over, target))
            result["replaced_container_id" if rollback is None else "restored_container_id"] = post["container_id"]
            return result
    finally:
        lock.release()


def docker_rollback_admin(permit, operation_state, original_api_compat, compose_files, lock_file, **kwargs):
    return docker_apply_admin_switch(permit, compose_files, lock_file,
                                     rollback=(operation_state, original_api_compat), **kwargs)


def _load_json_file(path: str) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def _print_json(data: dict) -> None:
    print(json.dumps(sanitize_probe_report(data), ensure_ascii=False, indent=2, sort_keys=True))


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="KiraStream Admin single-service manual recovery & verification CLI")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_val = sub.add_parser("validate-permit", help="Validate Admin recovery permit and optional live target")
    p_val.add_argument("--permit", required=True)
    p_val.add_argument("--live-state")
    p_val.add_argument("--compose")
    p_val.add_argument("--pre-pulled")
    p_val.add_argument("--lock")
    p_val.add_argument("--expected-repo", default="red060324/kirastream")

    p_bun = sub.add_parser("audit-bundle", help="Audit built Admin JS bundle for build-time VITE_API_BASE_URL")
    p_bun.add_argument("--bundle-dir", required=True)
    p_bun.add_argument("--expected-api-origin", required=True)
    p_bun.add_argument("--admin-origin")
    p_bun.add_argument("--web-origin")
    p_bun.add_argument("--browser-requests")
    p_bun.add_argument("--allow-loopback-origin", action="store_true")

    p_ov = sub.add_parser("generate-override", help="Generate temporary single-service Compose override YAML")
    p_ov.add_argument("--target-image", required=True)
    p_ov.add_argument("--output")

    p_diff = sub.add_parser("diff-compose", help="Verify rendered Compose configs differ ONLY in services.admin.image")
    p_diff.add_argument("--base-config", required=True)
    p_diff.add_argument("--override-config", required=True)
    p_diff.add_argument("--target-image", required=True)
    p_diff.add_argument("--project")

    p_man = sub.add_parser("build-manifest", help="Compute trusted static asset manifest from historical dist dir")
    p_man.add_argument("--dist-dir", required=True)
    p_man.add_argument("--source", default="trusted_history")
    p_man.add_argument("--output")

    p_assets = sub.add_parser("probe-assets", help="Non-executing static asset verification across origin & external")
    p_assets.add_argument("--origin-url", required=True)
    p_assets.add_argument("--external-url", required=True)
    p_assets.add_argument("--manifest", required=True)
    p_assets.add_argument("--origin-host-header")
    p_assets.add_argument("--timeout", type=float, default=10.0)

    p_ovr = sub.add_parser("probe-overview", help="Strict no-redirect read-only GET /api/v1/admin/overview prober")
    p_ovr.add_argument("--api-url", required=True)
    p_ovr.add_argument("--auth-policy", required=True, choices=ADMIN_AUTH_POLICIES)
    p_ovr.add_argument("--expected-version", required=True)
    p_ovr.add_argument("--baseline", required=True, help="Path to JSON dict of 6 expected numeric baseline counts")
    p_ovr.add_argument("--allowed-api-origin", required=True)
    p_ovr.add_argument("--token-env", help="Env var holding authorized X-Admin-Token (never passed on argv)")
    p_ovr.add_argument("--session-env", help="Env var holding authorized login session Cookie")
    p_ovr.add_argument("--previous-browser-readable", choices=("true", "false"))
    p_ovr.add_argument("--browser-readable", choices=("true", "false"))
    p_ovr.add_argument("--timeout", type=float, default=10.0)

    p_insp = sub.add_parser("docker-inspect-target", help="Read-only Docker inspection of Compose admin service")
    p_insp.add_argument("--project", required=True)
    p_insp.add_argument("--docker-context", required=True)
    p_fp = sub.add_parser("fingerprint", help="Digest rendered project with an approved pinned Admin image")
    p_fp.add_argument("--image", required=True)

    p_apply = sub.add_parser("docker-apply", help="Dry-run or execute single-service Admin image replacement")
    p_apply.add_argument("--permit", required=True)
    p_apply.add_argument("--compose-file", action="append", required=True)
    p_apply.add_argument("--env-file")
    p_apply.add_argument("--lock-file", required=True)
    p_apply.add_argument("--execute", action="store_true")

    p_rb = sub.add_parser("docker-rollback", help="Evaluate & optionally execute conditional single-service rollback")
    p_rb.add_argument("--permit", required=True)
    p_rb.add_argument("--operation-state", required=True)
    p_rb.add_argument("--original-api-compat", required=True)
    p_rb.add_argument("--compose-file", action="append", required=True)
    p_rb.add_argument("--env-file")
    p_rb.add_argument("--lock-file", required=True)
    p_rb.add_argument("--execute", action="store_true")

    p_iso = sub.add_parser("check-isolation", help="Verify workflow isolation across platforms")
    p_iso.add_argument("--repo-root", default=".")

    for command in (p_apply, p_rb):
        command.add_argument("--observations", required=True)

    args = parser.parse_args(argv)
    try:
        if args.cmd == "validate-permit":
            permit = _load_json_file(args.permit)
            if args.live_state:
                res = verify_admin_live_target(
                    permit,
                    _load_json_file(args.live_state),
                    compose_config=Path(args.compose) if args.compose else None,
                    pre_pulled_images=_load_json_file(args.pre_pulled) if args.pre_pulled else None,
                    lock_state=_load_json_file(args.lock) if args.lock else None,
                    expected_repo=args.expected_repo,
                )
            else:
                res = validate_admin_recovery_permit(permit, expected_repo=args.expected_repo)
            _print_json(res)
            return 0 if res.get("ok") else 1

        if args.cmd == "audit-bundle":
            res = audit_admin_bundle_api_target(
                Path(args.bundle_dir),
                args.expected_api_origin,
                admin_origin=args.admin_origin,
                web_origin=args.web_origin,
                browser_requests=_load_json_file(args.browser_requests) if args.browser_requests else None,
                allow_loopback_origin=args.allow_loopback_origin,
            )
            _print_json(res)
            return 0 if res.get("ok") else 1

        if args.cmd == "generate-override":
            res = build_admin_override_compose(args.target_image)
            if args.output:
                Path(args.output).write_text(res["yaml"], encoding="utf-8")
            _print_json(res)
            return 0

        if args.cmd == "diff-compose":
            res = verify_admin_compose_diff(
                Path(args.base_config),
                Path(args.override_config),
                args.target_image,
                expected_project_name=args.project,
            )
            _print_json(res)
            return 0

        if args.cmd == "build-manifest":
            res = build_static_manifest_from_dir(args.dist_dir, source=args.source)
            if args.output:
                Path(args.output).write_text(json.dumps(res, ensure_ascii=False, indent=2, sort_keys=True), encoding="utf-8")
            _print_json(res)
            return 0

        if args.cmd == "probe-assets":
            res = probe_static_assets(
                args.origin_url,
                args.external_url,
                _load_json_file(args.manifest),
                timeout_seconds=args.timeout,
                expected_origin_host_header=args.origin_host_header,
            )
            _print_json(res)
            return 0 if res.get("ok") else 1

        if args.cmd == "probe-overview":
            token = os.environ.get(args.token_env) if args.token_env else None
            cookie = os.environ.get(args.session_env) if args.session_env else None
            prev_br = None if args.previous_browser_readable is None else (args.previous_browser_readable == "true")
            br_cap = None if args.browser_readable is None else {"readable": args.browser_readable == "true"}
            res = probe_admin_overview(
                args.api_url,
                args.auth_policy,
                args.expected_version,
                _load_json_file(args.baseline),
                admin_token=token,
                login_session_cookie=cookie,
                timeout_seconds=args.timeout,
                browser_capability=br_cap,
                previous_browser_readable=prev_br,
                allowed_api_origin=args.allowed_api_origin,
            )
            _print_json(res)
            return 0 if res.get("ok") else 1

        if args.cmd == "docker-inspect-target":
            res = inspect_docker_admin_live_state(
                args.project,
                docker_context=args.docker_context,
            )
            _print_json(res)
            return 0

        if args.cmd == "fingerprint":
            print(compose_fingerprint(json.load(sys.stdin), args.image))
            return 0

        if args.cmd in ("docker-apply", "docker-rollback"):
            def read_inputs():
                rollback = None
                if args.cmd == "docker-rollback":
                    rollback = (_load_json_file(args.operation_state), _load_json_file(args.original_api_compat))
                return _load_json_file(args.permit), _load_json_file(args.observations), rollback

            permit, observed, rollback = read_inputs()
            res = docker_apply_admin_switch(
                permit, args.compose_file, args.lock_file, env_file=args.env_file, execute=args.execute,
                observations=observed, rollback=rollback, reread=read_inputs,
            )
            _print_json(res)
            return 0 if res.get("ok") else 1

        if args.cmd == "check-isolation":
            res = verify_workflow_isolation(args.repo_root)
            _print_json(res)
            return 0 if res.get("ok") else 1
    except AdminRecoveryError as exc:
        _print_json({"ok": False, "category": exc.category, "code": exc.code})
        return 1
    except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError, zlib.error):
        _print_json({"ok": False, "category": "unknown", "code": "input_or_transport_failure"})
        return 1
    return 1


if __name__ == "__main__":
    sys.exit(main())
