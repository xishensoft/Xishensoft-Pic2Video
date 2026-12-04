#!/usr/bin/env python3
"""Validate DuoCut device profiles and .duodevice envelopes.

Structural rules: JSON Schema draft 2020-12, docs/duocut/device-profile.schema.json.
Semantic rules (S1-S6): cross-field rules JSON Schema cannot express.

    python duocut/scripts/validate-device-profiles.py
    python duocut/scripts/validate-device-profiles.py --self-test

Exit code 1 on any failure, so CI can gate on it.
"""

from __future__ import annotations

import argparse
import copy
import json
import sys
from pathlib import Path

from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parents[2]
SCHEMA_PATH = ROOT / "docs" / "duocut" / "device-profile.schema.json"
PROFILE_DIR = ROOT / "duocut" / "app" / "src" / "main" / "assets" / "devices"
ENVELOPE_FORMAT = "duocut.device"
ENVELOPE_VERSION = 1


def load_schema() -> Draft202012Validator:
    schema = read_json(SCHEMA_PATH)
    Draft202012Validator.check_schema(schema)
    return Draft202012Validator(schema)


def schema_errors(validator: Draft202012Validator, doc: object) -> list[str]:
    out = []
    for err in sorted(validator.iter_errors(doc), key=lambda e: list(e.absolute_path)):
        where = "/".join(str(p) for p in err.absolute_path) or "(root)"
        out.append(f"schema {where}: {err.message}")
    return out


def semantic_errors(doc: dict) -> list[str]:
    """S1-S5: rules that span fields or siblings."""
    errs: list[str] = []
    screens = doc.get("screens") or []
    kind = doc.get("kind")
    match = doc.get("match") or {}
    roles = [s.get("role") for s in screens]

    if roles.count("primary") != 1:
        errs.append("S2 screens: exactly one role=primary")
    if len(set(roles)) != len(roles):
        errs.append("S2 screens: duplicate role")
    declared = match.get("displayCount")
    if kind == "fallback":
        if declared != len(screens):
            errs.append(f"S3 fallback: match.displayCount={declared} but {len(screens)} screens")
    elif isinstance(declared, int) and declared != len(screens):
        errs.append(f"S3 device: match.displayCount={declared} but {len(screens)} screens")

    total = {}
    for s in screens:
        role = s.get("role")
        panes = s.get("panes") or []
        seen = [p.get("role") for p in panes]
        for pane_role in seen:
            total[pane_role] = total.get(pane_role, 0) + 1
        if len(set(seen)) != len(seen):
            errs.append(f"S4 {role}: duplicate pane role")
        if not any(float(p.get("weight", 0)) > 0 for p in panes):
            errs.append(f"S5 {role}: no pane with weight > 0")
    for role in ("preview", "timeline"):
        if total.get(role, 0) != 1:
            errs.append(f"S4 pane {role}: must appear exactly once, got {total.get(role, 0)}")
    for role in ("transport", "tools"):
        if total.get(role, 0) > 1:
            errs.append(f"S4 pane {role}: at most once, got {total.get(role, 0)}")
    return errs


def check_doc(validator, doc, label: str) -> list[str]:
    errs = schema_errors(validator, doc)
    if not errs:
        errs.extend(semantic_errors(doc))
    print(("PASS " if not errs else "FAIL ") + label)
    for e in errs:
        print("  " + e)
    return errs


def read_json(path: Path):
    """Decode UTF-8 with an optional BOM; Notepad on Windows writes one."""
    return json.loads(path.read_text(encoding="utf-8-sig"))


def load_profiles(directory: Path):
    out = []
    for path in sorted(directory.glob("*.json")):
        try:
            out.append((path, read_json(path)))
        except (OSError, ValueError) as exc:
            out.append((path, exc))
    return out


def validate_directory(validator, directory: Path, all_ids: dict) -> list[str]:
    errs: list[str] = []
    if not directory.is_dir():
        print(f"SKIP no directory {directory}")
        return errs
    seen = {}
    for path, doc in load_profiles(directory):
        if isinstance(doc, Exception):
            print(f"FAIL profile {path.name}")
            print(f"  read: {doc}")
            errs.append(f"read {path.name}: {doc}")
            continue
        errs.extend(check_doc(validator, doc, f"profile {path.name}"))
        pid = doc.get("id")
        if isinstance(pid, str):
            if pid in seen:
                errs.append(f"S1 {path.name}: duplicate id {pid} (also {seen[pid].name})")
            seen[pid] = path
            all_ids[pid] = path
    return errs


def envelope(doc: dict) -> dict:
    return {
        "format": ENVELOPE_FORMAT,
        "formatVersion": ENVELOPE_VERSION,
        "meta": {"createdBy": "duocut/scripts/validate-device-profiles.py", "sourceId": doc.get("id")},
        "profile": doc,
    }


def envelope_errors(validator, env) -> list[str]:
    if not isinstance(env, dict):
        return ["envelope: not an object"]
    errs: list[str] = []
    if env.get("format") != ENVELOPE_FORMAT:
        errs.append(f"envelope: format must be {ENVELOPE_FORMAT}")
    if env.get("formatVersion") != ENVELOPE_VERSION:
        errs.append(f"envelope: formatVersion must be {ENVELOPE_VERSION}")
    profile = env.get("profile")
    if not isinstance(profile, dict):
        return errs + ["envelope: profile missing"]
    errs.extend(schema_errors(validator, profile))
    if not errs:
        errs.extend(semantic_errors(profile))
    return errs


def _dpi_close(got: int, want: int) -> bool:
    return abs(got - want) <= max(1, round(want * 0.05))


def _fingerprint_matches(fp, displays) -> bool:
    want = list((fp or {}).get("displays") or [])
    if len(want) != len(displays):
        return False
    left = list(displays)
    for w in want:
        for i, g in enumerate(left):
            if (g[0], g[1]) == (w["widthPx"], w["heightPx"]) and _dpi_close(g[2], w["densityDpi"]):
                left.pop(i)
                break
        else:
            return False
    return True


def match_profile(profiles, model_key: str, displays):
    """Reference implementation of the rules in docs/duocut/设备配置文件.md section 2."""
    key = " ".join(model_key.upper().split())
    ranked = []
    for p in profiles:
        if p.get("kind") != "device":
            continue
        m = p.get("match") or {}
        pats = m.get("modelPatterns") or []
        if not any(pat.upper() in key for pat in pats):
            continue
        if "displayCount" in m and m["displayCount"] != len(displays):
            continue
        fp = m.get("fingerprint")
        if fp is not None and not _fingerprint_matches(fp, displays):
            continue
        fields = sum(1 for sc in p.get("screens", []) if sc.get("expect"))
        ranked.append((0 if fp is None else -1, -fields, str(p.get("id"))))
    if ranked:
        ranked.sort()
        return ranked[0][2]
    for p in profiles:
        m = p.get("match") or {}
        if p.get("kind") == "fallback" and m.get("displayCount") == len(displays):
            return p.get("id")
    return None


def self_test(validator, base: dict, profiles) -> list[str]:
    errs: list[str] = []

    def must_reject(desc: str, doc, envelope_mode=False) -> None:
        if envelope_mode:
            found = envelope_errors(validator, doc)
        else:
            found = schema_errors(validator, doc) or semantic_errors(doc)
        if found:
            print(f"PASS reject {desc}: {found[0]}")
        else:
            errs.append(f"self-test: expected a rejection for {desc}")
            print(f"FAIL reject {desc}")

    def mutate(fn) -> dict:
        doc = copy.deepcopy(base)
        fn(doc)
        return doc

    def set_kind_fallback(doc):
        doc["kind"] = "fallback"

    def fallback_bad_count(doc):
        doc["kind"] = "fallback"
        doc["match"].pop("modelPatterns")
        doc["match"]["displayCount"] = 1

    def drop_model_patterns(doc):
        doc["match"].pop("modelPatterns")

    def two_primaries(doc):
        doc["screens"][1]["role"] = "primary"

    def drop_timeline(doc):
        doc["screens"][1]["panes"].pop(0)
        doc["screens"][1]["panes"][0]["weight"] = 1

    def duplicate_tools(doc):
        doc["screens"][1]["panes"].append({"role": "tools", "weight": 0})

    def no_stretch(doc):
        for pane in doc["screens"][1]["panes"]:
            pane["weight"] = 0

    def add_layout(doc):
        doc["layout"] = "stacked"

    if schema_errors(validator, base) or semantic_errors(base):
        errs.append("self-test: base profile should pass")
        print("FAIL accept retroid-pocket-duo")
    else:
        print("PASS accept retroid-pocket-duo")

    must_reject("bad id", mutate(lambda d: d.__setitem__("id", "Retroid_Duo")))
    must_reject("no modelPatterns on device", mutate(drop_model_patterns))
    must_reject("fallback with modelPatterns", mutate(set_kind_fallback))
    must_reject("fallback displayCount mismatch", mutate(fallback_bad_count))
    must_reject("two primary screens", mutate(two_primaries))
    must_reject("missing timeline pane", mutate(drop_timeline))
    must_reject("duplicate pane role", mutate(duplicate_tools))
    must_reject("screen with no stretch pane", mutate(no_stretch))
    must_reject("unknown top-level field", mutate(add_layout))

    env = envelope(base)
    found = envelope_errors(validator, env)
    if found:
        errs.append("self-test: envelope should pass")
        print(f"FAIL accept envelope: {found[0]}")
    else:
        print("PASS accept envelope")
    broken = copy.deepcopy(env)
    broken["format"] = "duocut.profile"
    must_reject("envelope wrong format", broken, True)

    duo = [(1920, 1080, 369), (1280, 960, 320)]
    cases = [
        ("match retroid-pocket-duo", "Moorechip Retroid Pocket Duo", duo, "retroid-pocket-duo"),
        ("match fallback on dpi drift", "Moorechip Retroid Pocket Duo", [(1920, 1080, 369), (1280, 960, 340)], "generic-dual-screen"),
        ("match fallback on unknown model", "Acme Handheld X", duo, "generic-dual-screen"),
        ("match fallback on one screen", "Acme Handheld X", [(1080, 2400, 400)], "generic-single-screen"),
    ]
    for label, model, displays, want in cases:
        got = match_profile(profiles, model, displays)
        if got == want:
            print(f"PASS {label}")
        else:
            errs.append(f"self-test: {label} expected {want} got {got}")
            print(f"FAIL {label}: got {got}")
    return errs



def main() -> int:
    parser = argparse.ArgumentParser(description="Validate DuoCut device profiles")
    parser.add_argument("--self-test", action="store_true", help="also check that broken documents are rejected")
    parser.add_argument("--profiles", type=Path, action="append", default=None, help="extra directory of user-installed profiles")
    parser.add_argument("--envelope", type=Path, default=None, help="validate a .duodevice file")
    args = parser.parse_args()

    validator = load_schema()
    errs: list[str] = []
    ids = {}
    dirs = [PROFILE_DIR] + (args.profiles or [])
    for d in dirs:
        errs.extend(validate_directory(validator, d, ids))

    fallbacks = {}
    for pid, path in ids.items():
        doc = read_json(path)
        if doc.get("kind") == "fallback":
            key = (doc.get("match") or {}).get("displayCount")
            if key in fallbacks:
                errs.append(f"S6 {pid}: fallback for displayCount={key} already provided by {fallbacks[key]}")
            fallbacks[key] = pid

    if args.envelope:
        env = read_json(args.envelope)
        found = envelope_errors(validator, env)
        print(("PASS " if not found else "FAIL ") + f"envelope {args.envelope.name}")
        for e in found:
            print("  " + e)
        errs.extend(found)

    if args.self_test:
        base_path = PROFILE_DIR / "retroid-pocket-duo.json"
        base = read_json(base_path)
        profiles = [doc for _, doc in load_profiles(PROFILE_DIR) if isinstance(doc, dict)]
        errs.extend(self_test(validator, base, profiles))

    print(f"profiles={len(ids)} fallbacks={sorted(str(k) for k in fallbacks)} errors={len(errs)}")
    if errs:
        print("RESULT FAIL")
        return 1
    print("RESULT PASS")
    return 0


if __name__ == "__main__":
    sys.exit(main())
