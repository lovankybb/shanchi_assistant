#!/usr/bin/env python3
"""
Validates `.glb` (binary glTF 2.0) mascot files for Shanchi Assistant LIVELY mode.
Uses only Python standard library modules (`json`, `struct`, `sys`, `pathlib`).

Usage:
  python3 scripts/validate_glb.py app/src/main/assets/mascots/corgi.glb
  python3 scripts/validate_glb.py app/src/main/assets/mascots
"""

from __future__ import annotations

import json
import struct
import sys
from pathlib import Path
from typing import Any

GLB_MAGIC = 0x46546C67  # "glTF"
JSON_CHUNK_TYPE = 0x4E4F534A  # "JSON"
MAX_RECOMMENDED_TRIS = 20_000

RIG_ALIASES = {
    "ROOT": {"root", "mascot_root", "armature", "skeleton"},
    "BODY": {"body", "torso", "chest", "pelvis"},
    "HEAD": {"head", "neck", "head_bone"},
    "EAR_L": {"ear_l", "ear.l", "left_ear", "leftear", "frill_l", "frill.l"},
    "EAR_R": {"ear_r", "ear.r", "right_ear", "rightear", "frill_r", "frill.r"},
    "ARM_L": {"arm_l", "arm.l", "left_arm", "leftarm", "flipper_l", "flipper.l", "wing_l"},
    "ARM_R": {"arm_r", "arm.r", "right_arm", "rightarm", "flipper_r", "flipper.r", "wing_r"},
    "LEG_FL": {"leg_fl", "leg_fl.l", "front_leg_l", "leg_l", "leg.l", "foot_l", "foot.l"},
    "LEG_FR": {"leg_fr", "leg_fr.r", "front_leg_r", "leg_r", "leg.r", "foot_r", "foot.r"},
    "LEG_BL": {"leg_bl", "back_leg_l", "hind_leg_l"},
    "LEG_BR": {"leg_br", "back_leg_r", "hind_leg_r"},
    "TAIL": {"tail", "tail_root"},
    "EYE_L": {"eye_l", "eye.l", "left_eye", "lefteye"},
    "EYE_R": {"eye_r", "eye.r", "right_eye", "righteye"},
    "JAW": {"jaw", "mouth", "beak_lower", "tongue"},
}


def parse_glb_json(data: bytes) -> dict[str, Any]:
    if len(data) < 20:
        raise ValueError("File too small to be a valid GLB")
    magic, version, length = struct.unpack_from("<III", data, 0)
    if magic != GLB_MAGIC:
        raise ValueError(f"Invalid GLB magic: 0x{magic:08x}")
    if version != 2:
        raise ValueError(f"Unsupported glTF version {version} (expected 2)")
    if length > len(data):
        raise ValueError(f"Truncated GLB: header declares {length} bytes, got {len(data)}")

    chunk_len, chunk_type = struct.unpack_from("<II", data, 12)
    if chunk_type != JSON_CHUNK_TYPE:
        raise ValueError(f"Expected first chunk to be JSON, got 0x{chunk_type:08x}")
    json_bytes = data[20 : 20 + chunk_len]
    return json.loads(json_bytes.decode("utf-8"))


def count_triangles(gltf: dict[str, Any]) -> int:
    accessors = gltf.get("accessors", [])
    total_tris = 0
    for mesh in gltf.get("meshes", []):
        for prim in mesh.get("primitives", []):
            mode = prim.get("mode", 4)  # 4 = TRIANGLES
            if mode != 4:
                continue
            if "indices" in prim:
                acc = accessors[prim["indices"]]
                total_tris += acc.get("count", 0) // 3
            else:
                pos_idx = prim.get("attributes", {}).get("POSITION")
                if pos_idx is not None:
                    total_tris += accessors[pos_idx].get("count", 0) // 3
    return total_tris


def position_bounds(gltf: dict[str, Any]) -> tuple[list[float], list[float]] | None:
    accessors = gltf.get("accessors", [])
    mins = [float("inf"), float("inf"), float("inf")]
    maxs = [float("-inf"), float("-inf"), float("-inf")]
    found = False
    for mesh in gltf.get("meshes", []):
        for prim in mesh.get("primitives", []):
            pos_idx = prim.get("attributes", {}).get("POSITION")
            if pos_idx is None:
                continue
            acc = accessors[pos_idx]
            lo = acc.get("min")
            hi = acc.get("max")
            if lo and hi and len(lo) == 3 and len(hi) == 3:
                found = True
                for i in range(3):
                    mins[i] = min(mins[i], lo[i])
                    maxs[i] = max(maxs[i], hi[i])
    return (mins, maxs) if found else None


def inspect_glb(path: Path) -> list[str]:
    warnings: list[str] = []
    gltf = parse_glb_json(path.read_bytes())

    nodes = [n.get("name", "<unnamed>") for n in gltf.get("nodes", [])]
    anims = [a.get("name", "<unnamed>") for a in gltf.get("animations", [])]
    textures = gltf.get("textures", [])
    images = gltf.get("images", [])
    tris = count_triangles(gltf)
    bounds = position_bounds(gltf)

    matched_slots: dict[str, str] = {}
    for name in nodes:
        norm = name.strip().lower().replace("-", "_").replace(" ", "_")
        for slot, aliases in RIG_ALIASES.items():
            if norm in aliases or any(norm.endswith(f":{a}") for a in aliases):
                matched_slots.setdefault(slot, name)

    print(f"=== {path} ===")
    print(f"  Meshes: {len(gltf.get('meshes', []))}, Triangles: {tris}")
    print(f"  Images: {len(images)}, Textures: {len(textures)}")
    print(f"  Nodes ({len(nodes)}): {nodes}")
    print(f"  Matched RigSlots: {matched_slots}")
    print(f"  Animation Clips ({len(anims)}): {anims}")
    if bounds:
        lo, hi = bounds
        size = [hi[i] - lo[i] for i in range(3)]
        print(f"  Local Pos Bounds: min={lo}, max={hi}, size={size}")

    if tris == 0:
        warnings.append("No triangle primitives found.")
    elif tris > MAX_RECOMMENDED_TRIS:
        warnings.append(f"High triangle count ({tris} > {MAX_RECOMMENDED_TRIS}) for 88dp overlay.")
    if not images and not gltf.get("materials"):
        warnings.append("No materials or embedded images found.")
    if not matched_slots:
        warnings.append("No RigSlot node names matched; renderer will animate root whole-body only.")
    for w in warnings:
        print(f"  [WARN] {w}")
    return warnings


def main(argv: list[str]) -> int:
    if len(argv) < 2:
        print("Usage: python3 scripts/validate_glb.py <file_or_dir.glb> [...]")
        return 2

    targets: list[Path] = []
    for raw in argv[1:]:
        p = Path(raw)
        if p.is_dir():
            targets.extend(sorted(p.glob("*.glb")))
        else:
            targets.append(p)

    if not targets:
        print("No .glb files found.")
        return 0

    had_error = False
    for target in targets:
        try:
            inspect_glb(target)
        except Exception as exc:
            print(f"=== {target} === [ERROR] {exc}")
            had_error = True
    return 1 if had_error else 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
