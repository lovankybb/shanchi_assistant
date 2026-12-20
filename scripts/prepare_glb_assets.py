#!/usr/bin/env python3
"""
Sanitizes AI-exported `.glb` mascot files from `assets/glb/` and writes
Android-ready `.glb` files into `app/src/main/assets/mascots/`.

Fixes common AI 3D exporter issues for Google Filament PBR:
- Resets `metallicFactor` to 0.0 (dielectric plush/vinyl instead of black metal).
- Resets `baseColorFactor` to [1, 1, 1, 1] when `baseColorTexture` is present so
  the baked texture colors are preserved accurately.
- Tunes `roughnessFactor` per mascot material (0.86 plush fur/fleece, 0.45 penguin vinyl).
- Removes embedded `KHR_lights_punctual` light nodes so app studio lighting controls look.

Usage:
  python3 scripts/prepare_glb_assets.py
"""

from __future__ import annotations

import json
import struct
from pathlib import Path
from typing import Any

GLB_MAGIC = 0x46546C67
JSON_CHUNK_TYPE = 0x4E4F534A
BIN_CHUNK_TYPE = 0x004E4942

SRC_DIR = Path("assets/glb")
DST_DIR = Path("app/src/main/assets/mascots")

ROUGHNESS_BY_NAME = {
    "corgi": 0.88,
    "rabbit": 0.88,
    "iguana": 0.84,
    "penguin": 0.45,
}


def read_glb_chunks(data: bytes) -> tuple[dict[str, Any], bytes | None]:
    magic, version, length = struct.unpack_from("<III", data, 0)
    if magic != GLB_MAGIC or version != 2:
        raise ValueError("Not a valid glTF 2.0 GLB")

    offset = 12
    gltf: dict[str, Any] | None = None
    bin_chunk: bytes | None = None
    while offset + 8 <= length:
        chunk_len, chunk_type = struct.unpack_from("<II", data, offset)
        payload = data[offset + 8 : offset + 8 + chunk_len]
        if chunk_type == JSON_CHUNK_TYPE:
            gltf = json.loads(payload.decode("utf-8"))
        elif chunk_type == BIN_CHUNK_TYPE:
            bin_chunk = payload
        offset += 8 + chunk_len
    if gltf is None:
        raise ValueError("Missing JSON chunk")
    return gltf, bin_chunk


def write_glb_chunks(gltf: dict[str, Any], bin_chunk: bytes | None) -> bytes:
    json_bytes = json.dumps(gltf, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    json_pad = (-len(json_bytes)) % 4
    json_bytes += b" " * json_pad

    chunks = [struct.pack("<II", len(json_bytes), JSON_CHUNK_TYPE) + json_bytes]
    if bin_chunk is not None:
        bin_pad = (-len(bin_chunk)) % 4
        padded_bin = bin_chunk + (b"\x00" * bin_pad)
        chunks.append(struct.pack("<II", len(padded_bin), BIN_CHUNK_TYPE) + padded_bin)

    total_len = 12 + sum(len(c) for c in chunks)
    header = struct.pack("<III", GLB_MAGIC, 2, total_len)
    return header + b"".join(chunks)


def sanitize_gltf(gltf: dict[str, Any], stem: str) -> dict[str, Any]:
    # 1. Strip KHR_lights_punctual extension & light-only nodes from scenes
    if "extensions" in gltf and "KHR_lights_punctual" in gltf["extensions"]:
        gltf["extensions"].pop("KHR_lights_punctual", None)
        if not gltf["extensions"]:
            gltf.pop("extensions", None)
    for key in ("extensionsUsed", "extensionsRequired"):
        if key in gltf:
            gltf[key] = [e for e in gltf[key] if e != "KHR_lights_punctual"]
            if not gltf[key]:
                gltf.pop(key, None)

    nodes = gltf.get("nodes", [])
    light_node_indices = set()
    for idx, node in enumerate(nodes):
        ext = node.get("extensions", {})
        if "KHR_lights_punctual" in ext:
            ext.pop("KHR_lights_punctual", None)
            if not ext:
                node.pop("extensions", None)
            if "mesh" not in node and "children" not in node:
                light_node_indices.add(idx)

    for scene in gltf.get("scenes", []):
        if "nodes" in scene:
            scene["nodes"] = [n for n in scene["nodes"] if n not in light_node_indices]

    # 2. Normalize PBR materials so baked textures render with true bright colors
    target_roughness = ROUGHNESS_BY_NAME.get(stem, 0.86)
    for mat in gltf.get("materials", []):
        pbr = mat.get("pbrMetallicRoughness")
        if not isinstance(pbr, dict):
            continue
        if "baseColorTexture" in pbr:
            pbr["baseColorFactor"] = [1.0, 1.0, 1.0, 1.0]
        pbr["metallicFactor"] = 0.0
        pbr["roughnessFactor"] = target_roughness

    return gltf


def main() -> int:
    if not SRC_DIR.is_dir():
        print(f"Source directory not found: {SRC_DIR}")
        return 1
    DST_DIR.mkdir(parents=True, exist_ok=True)
    files = sorted(SRC_DIR.glob("*.glb"))
    if not files:
        print(f"No .glb files found in {SRC_DIR}")
        return 1

    for src in files:
        gltf, bin_chunk = read_glb_chunks(src.read_bytes())
        sanitized = sanitize_gltf(gltf, src.stem.lower())
        out_bytes = write_glb_chunks(sanitized, bin_chunk)
        dst = DST_DIR / src.name
        dst.write_bytes(out_bytes)
        print(f"Prepared {src} -> {dst} ({len(out_bytes):,} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
