"""Portable receipts contain hashes only. The private recovery journal also stores bytes."""
import hashlib
import json
import re

from spec_format import CHANGE, RULE
from spec_rules import CAPABILITY

RECEIPT = ".spec-receipt.json"
DIGEST = re.compile(r"[0-9a-f]{64}")


def sha(data):
    return hashlib.sha256(data).hexdigest()


def encoded(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=False).encode()


def load_record(data):
    def unique(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError("重复日志或凭据字段")
        return fields

    value = json.loads(data.decode("utf-8"), object_pairs_hook=unique)
    if not isinstance(value, dict):
        raise ValueError("日志或凭据格式错误")
    return value


def endpoint(data, mode):
    if data is None:
        return None
    return {"text": data, "sha256": sha(data.encode()), "mode": mode}


def operation(old, new):
    if old is None and new is None:
        raise ValueError("空操作")
    return "create" if old is None else "delete" if new is None else "modify"


def receipt(state):
    paths = {}
    for path, change in sorted(state["paths"].items()):
        def without_text(value):
            if value is None:
                return None
            return {"mode": value["mode"], "sha256": value["sha256"]}

        paths[path] = dict(op=change["op"], old=without_text(change["old"]), new=without_text(change["new"]))
    result = dict(format=2, name=state["name"], files=state["files"], bindings=state["bindings"], paths=paths)
    return dict(result, preview=sha(encoded(result)))


def validate_paths(paths, *, journal):
    if not paths or not isinstance(paths, dict):
        raise ValueError("归档写集为空或非法")
    for path, change in paths.items():
        match = CAPABILITY.fullmatch(path)
        if (not match or not isinstance(change, dict) or set(change) != {"op", "old", "new"}
                or operation(change["old"], change["new"]) != change["op"]
                or (not match[2] and change["op"] != "modify")):
            raise ValueError(f"归档路径或操作非法 {path}")
        for end in (change["old"], change["new"]):
            if end is None:
                continue
            if (not isinstance(end, dict) or set(end) != ({"text", "mode", "sha256"} if journal else {"mode", "sha256"})
                    or type(end["mode"]) is not int or not 0 <= end["mode"] <= 0o777 or end["mode"] & 0o111
                    or not isinstance(end["sha256"], str) or not DIGEST.fullmatch(end["sha256"])
                    or (journal and (not isinstance(end["text"], str) or sha(end["text"].encode()) != end["sha256"]))):
                raise ValueError(f"归档内容、模式或指纹非法 {path}")


def validate_receipt(record, name, files, expected):
    if (not CHANGE.fullmatch(name) or not isinstance(expected, str) or not DIGEST.fullmatch(expected)
            or record.get("name") != name or record.get("files") != files or record.get("preview") != expected):
        raise ValueError(f"{name} 凭据与档案或预览指纹不符")
    if set(record) == {"name", "files", "preview"}:
        return  # Historical v1 receipt. Preserve it byte for byte.
    if (set(record) != {"name", "files", "preview", "format", "bindings", "paths"}
            or record["format"] != 2 or sha(encoded({k: v for k, v in record.items() if k != "preview"})) != expected):
        raise ValueError(f"{name} 凭据版本或写集指纹不符")
    validate_paths(record["paths"], journal=False)
    bindings = record["bindings"]
    if bindings is not None and (
            not isinstance(bindings, dict) or set(bindings) != {"base", "head", "main", "targets"}
            or not all(isinstance(bindings[k], str) and re.fullmatch("[0-9a-f]{40}", bindings[k]) for k in ("base", "head", "main"))
            or not isinstance(bindings["targets"], list)
            or not all(isinstance(k, str) and RULE.fullmatch(k) for k in bindings["targets"])
            or sorted(set(bindings["targets"])) != bindings["targets"]):
        raise ValueError(f"{name} 凭据基线或目标非法")
