#!/usr/bin/env python3
"""
Automated Blender CLI pipeline to normalize, decimate, fix PBR materials,
and rig the 4 Shanchi mascot `.glb` models in `app/src/main/assets/mascots/`.

Compatible with `GlbRigAnimator.kt` and `GlbMascotSpec.kt`:
- Backs up unrigged raw `.glb` files to `/tmp/mascots_raw/` before processing.
- Normalizes coordinate system (+Y up, +Z forward in glTF; bottom at y=0,
  X/Z centered at (0, 0), height = 1.0 unit).
- Welds UV-split duplicate vertices, removes tiny disconnected noise islands,
  decimates meshes to ~8,000 triangles (within 6,000-10,000) while preserving UVs.
- Sets dielectric PBR materials (metallic=0.0; roughness=0.85 for plush
  corgi/rabbit/iguana, 0.45 for vinyl penguin; pure BaseColor texture).
- Builds per-mascot Armature with Automatic Weights + anatomical weight
  refinement, aligns bone local axes to glTF world axes (so `GlbRigAnimator`
  procedural rotations act along exact expected X/Y/Z axes), and embeds an
  `idle` clip covering all bones so `GlbRigAnimator` updates bone matrices
  smoothly every frame without mesh tearing or rotation accumulation.

Usage:
  blender --background --python scripts/rig_mascots.py
"""

from __future__ import annotations

import heapq
import json
import math
import shutil
import struct
import sys
from pathlib import Path
from typing import Callable

import bmesh
import bpy
from mathutils import Vector

REPO_ROOT = Path(__file__).resolve().parent.parent
MASCOTS_DIR = REPO_ROOT / "app" / "src" / "main" / "assets" / "mascots"
BACKUP_DIR = Path("/tmp/mascots_raw")

TARGET_TRIS = 8_000
GLB_MAGIC = 0x46546C67
JSON_CHUNK_TYPE = 0x4E4F534A

ROUGHNESS_BY_MASCOT = {
    "corgi": 0.85,
    "rabbit": 0.85,
    "iguana": 0.85,
    "penguin": 0.45,
}


def smoothstep(edge0: float, edge1: float, x: float) -> float:
    """Hermite smoothstep interpolation clamped to [0, 1]."""
    if edge0 == edge1:
        return 1.0 if x >= edge0 else 0.0
    t = max(0.0, min(1.0, (x - edge0) / (edge1 - edge0)))
    return t * t * (3.0 - 2.0 * t)


def band(
    x: float,
    lo_out: float | None,
    lo_in: float | None,
    hi_in: float | None,
    hi_out: float | None,
) -> float:
    """Smooth 1D window returning 1 inside [lo_in, hi_in] and 0 outside [lo_out, hi_out]."""
    left = smoothstep(lo_out, lo_in, x) if (lo_out is not None and lo_in is not None) else 1.0
    right = 1.0 - smoothstep(hi_in, hi_out, x) if (hi_in is not None and hi_out is not None) else 1.0
    return left * right


# Bone specs in normalized Blender space: X (+left/-right), Y (-front/+back), Z (0..1 up).
# Each entry: (bone_name, parent_name, head_pivot, helper_tail_for_auto_weights)
MASCOT_RIGS: dict[str, list[tuple[str, str | None, tuple[float, float, float], tuple[float, float, float]]]] = {
    "corgi": [
        ("root", None, (0.0, 0.0, 0.0), (0.0, 0.0, 0.12)),
        ("body", "root", (0.0, 0.08, 0.22), (0.0, 0.02, 0.36)),
        ("head", "body", (0.0, -0.06, 0.41), (0.0, -0.10, 0.78)),
        ("ear_l", "head", (0.20, -0.08, 0.70), (0.35, -0.10, 0.96)),
        ("ear_r", "head", (-0.20, -0.08, 0.70), (-0.35, -0.10, 0.96)),
        ("leg_fl", "body", (0.20, -0.26, 0.16), (0.22, -0.34, 0.03)),
        ("leg_fr", "body", (-0.20, -0.26, 0.16), (-0.22, -0.34, 0.03)),
        ("leg_bl", "body", (0.20, 0.22, 0.18), (0.24, 0.38, 0.06)),
        ("leg_br", "body", (-0.20, 0.22, 0.18), (-0.24, 0.38, 0.06)),
        ("tail", "body", (0.0, 0.38, 0.26), (0.0, 0.50, 0.36)),
    ],
    "penguin": [
        ("root", None, (0.0, 0.0, 0.0), (0.0, 0.0, 0.12)),
        ("body", "root", (0.0, 0.02, 0.16), (0.0, 0.02, 0.52)),
        ("head", "body", (0.0, 0.0, 0.57), (0.0, 0.0, 0.94)),
        ("arm_l", "body", (0.33, 0.02, 0.48), (0.43, 0.02, 0.25)),
        ("arm_r", "body", (-0.33, 0.02, 0.48), (-0.43, 0.02, 0.25)),
        ("leg_l", "root", (0.16, -0.08, 0.09), (0.19, -0.22, 0.02)),
        ("leg_r", "root", (-0.16, -0.08, 0.09), (-0.19, -0.22, 0.02)),
    ],
    "rabbit": [
        ("root", None, (0.0, 0.0, 0.0), (0.0, 0.0, 0.10)),
        ("body", "root", (0.0, 0.01, 0.15), (0.0, 0.01, 0.48)),
        ("head", "body", (0.0, 0.0, 0.52), (0.0, 0.0, 0.92)),
        ("ear_l", "head", (0.24, 0.02, 0.82), (0.36, 0.01, 0.44)),
        ("ear_r", "head", (-0.24, 0.02, 0.82), (-0.36, 0.01, 0.44)),
        ("arm_l", "body", (0.23, -0.05, 0.40), (0.30, -0.08, 0.25)),
        ("arm_r", "body", (-0.23, -0.05, 0.40), (-0.30, -0.08, 0.25)),
        ("leg_l", "root", (0.135, -0.06, 0.105), (0.135, -0.15, 0.02)),
        ("leg_r", "root", (-0.135, -0.06, 0.105), (-0.135, -0.15, 0.02)),
        ("tail", "body", (0.0, 0.22, 0.15), (0.0, 0.33, 0.17)),
    ],
    "iguana": [
        ("root", None, (0.0, 0.0, 0.0), (0.0, 0.0, 0.10)),
        ("body", "root", (0.0, 0.0, 0.14), (0.0, 0.0, 0.38)),
        ("head", "body", (0.0, 0.0, 0.42), (0.0, 0.0, 0.92)),
        ("ear_l", "head", (0.34, 0.0, 0.65), (0.48, 0.0, 0.65)),
        ("ear_r", "head", (-0.34, 0.0, 0.65), (-0.48, 0.0, 0.65)),
        ("arm_l", "body", (0.24, -0.02, 0.36), (0.36, -0.04, 0.24)),
        ("arm_r", "body", (-0.24, -0.02, 0.36), (-0.36, -0.04, 0.24)),
        ("leg_l", "root", (0.16, 0.0, 0.08), (0.18, -0.16, 0.02)),
        ("leg_r", "root", (-0.16, 0.0, 0.08), (-0.18, -0.16, 0.02)),
    ],
}

# Geodesic seed masks for limbs pressed closely against the torso (`penguin`, `rabbit`):
# (seed_point_on_tip, full_weight_geodesic_dist, fade_out_geodesic_dist, z_min_opt, z_max, y_max_opt)
GEODESIC_PART_SPECS: dict[str, dict[str, tuple[tuple[float, float, float], float, float, float | None, float, float | None]]] = {
    "penguin": {
        "arm_l": ((0.435, 0.0, 0.254), 0.110, 0.185, 0.23, 0.53, None),
        "arm_r": ((-0.435, 0.0, 0.254), 0.110, 0.185, 0.23, 0.53, None),
        "leg_l": ((0.19, -0.19, 0.026), 0.115, 0.185, None, 0.085, -0.02),
        "leg_r": ((-0.19, -0.19, 0.026), 0.115, 0.185, None, 0.085, -0.02),
    },
    "rabbit": {
        "arm_l": ((0.305, -0.065, 0.260), 0.065, 0.142, 0.24, 0.44, 0.03),
        "arm_r": ((-0.305, -0.065, 0.260), 0.065, 0.142, 0.24, 0.44, 0.03),
        "ear_l": ((0.36, 0.01, 0.46), 0.280, 0.390, 0.36, 1.00, None),
        "ear_r": ((-0.36, 0.01, 0.46), 0.280, 0.390, 0.36, 1.00, None),
        "leg_l": ((0.135, -0.11, 0.028), 0.105, 0.175, None, 0.100, 0.04),
        "leg_r": ((-0.135, -0.11, 0.028), 0.105, 0.175, None, 0.100, 0.04),
        "tail": ((0.0, 0.32, 0.16), 0.080, 0.130, 0.05, 0.28, None),
    },
}

# Anatomical clamping masks keep Bone Heat weights confined to each limb/part
# so waving an arm or lifting a foot never pulls torso/belly geometry.
ANATOMICAL_MASKS: dict[str, dict[str, object]] = {
    "corgi": {
        "head_mask": lambda p: band(p.z, 0.34, 0.43, None, None) * band(p.y, None, None, 0.20, 0.30),
        "parts": {
            "ear_l": lambda p: band(p.x, 0.12, 0.19, None, None) * band(p.z, 0.64, 0.72, None, None),
            "ear_r": lambda p: band(p.x, None, None, -0.19, -0.12) * band(p.z, 0.64, 0.72, None, None),
            "leg_fl": lambda p: band(p.x, 0.04, 0.10, None, None) * band(p.y, None, None, -0.14, -0.05) * band(p.z, None, None, 0.17, 0.23),
            "leg_fr": lambda p: band(p.x, None, None, -0.10, -0.04) * band(p.y, None, None, -0.14, -0.05) * band(p.z, None, None, 0.17, 0.23),
            "leg_bl": lambda p: band(p.x, 0.06, 0.12, None, None) * band(p.y, 0.08, 0.18, None, None) * band(p.z, None, None, 0.24, 0.31),
            "leg_br": lambda p: band(p.x, None, None, -0.12, -0.06) * band(p.y, 0.08, 0.18, None, None) * band(p.z, None, None, 0.24, 0.31),
            "tail": lambda p: band(p.x, -0.15, -0.09, 0.09, 0.15) * band(p.y, 0.32, 0.40, None, None) * band(p.z, 0.16, 0.22, 0.38, 0.44),
        },
    },
    "penguin": {
        "head_mask": lambda p: band(p.z, 0.54, 0.59, None, None),
        "parts": {},
    },
    "rabbit": {
        "head_mask": lambda p: band(p.z, 0.48, 0.54, None, None),
        "parts": {},
    },
    "iguana": {
        "head_mask": lambda p: band(p.z, 0.38, 0.44, None, None),
        "parts": {
            "ear_l": lambda p: band(p.x, 0.28, 0.35, None, None) * band(p.z, 0.39, 0.45, None, None),
            "ear_r": lambda p: band(p.x, None, None, -0.35, -0.28) * band(p.z, 0.39, 0.45, None, None),
            "arm_l": lambda p: band(p.x, 0.19, 0.26, None, None) * band(p.z, 0.18, 0.25, 0.36, 0.41),
            "arm_r": lambda p: band(p.x, None, None, -0.26, -0.19) * band(p.z, 0.18, 0.25, 0.36, 0.41),
            "leg_l": lambda p: band(p.x, 0.03, 0.08, None, None) * band(p.z, None, None, 0.05, 0.09),
            "leg_r": lambda p: band(p.x, None, None, -0.08, -0.03) * band(p.z, None, None, 0.05, 0.09),
        },
    },
}


def is_raw_unrigged_glb(path: Path) -> bool:
    """Returns True when a GLB has no animations and no skinning yet."""
    data = path.read_bytes()
    if len(data) < 20:
        return False
    magic, version, _ = struct.unpack_from("<III", data, 0)
    if magic != GLB_MAGIC or version != 2:
        return False
    chunk_len, chunk_type = struct.unpack_from("<II", data, 12)
    if chunk_type != JSON_CHUNK_TYPE:
        return False
    gltf = json.loads(data[20 : 20 + chunk_len].decode("utf-8"))
    return not gltf.get("skins") and not gltf.get("animations")


def ensure_raw_backup(name: str) -> Path:
    """Backs up the raw GLB to `/tmp/mascots_raw/` and returns the source path to load."""
    BACKUP_DIR.mkdir(parents=True, exist_ok=True)
    asset_path = MASCOTS_DIR / f"{name}.glb"
    backup_path = BACKUP_DIR / f"{name}.glb"

    if not asset_path.is_file() and not backup_path.is_file():
        raise FileNotFoundError(f"Missing mascot GLB: {asset_path}")

    if asset_path.is_file() and (not backup_path.is_file() or is_raw_unrigged_glb(asset_path)):
        shutil.copy2(asset_path, backup_path)
        print(f"[{name}] Backed up raw file -> {backup_path}")
    else:
        print(f"[{name}] Using existing raw backup <- {backup_path}")
    return backup_path


def clean_and_normalize_mesh(name: str) -> bpy.types.Object:
    """Imports clean geometry, welds UV-split verts, normalizes to height=1 at y=0, and decimates."""
    for obj in list(bpy.context.scene.objects):
        if obj.type != "MESH":
            bpy.data.objects.remove(obj, do_unlink=True)

    meshes = [o for o in bpy.context.scene.objects if o.type == "MESH"]
    if not meshes:
        raise RuntimeError(f"No mesh objects found in {name}.glb")

    bpy.ops.object.select_all(action="DESELECT")
    for m in meshes:
        m.select_set(True)
    bpy.context.view_layer.objects.active = meshes[0]
    if len(meshes) > 1:
        bpy.ops.object.join()

    obj = bpy.context.view_layer.objects.active
    obj.name = f"{name}_mesh"
    bpy.ops.object.transform_apply(location=True, rotation=True, scale=True)

    # Weld UV-seam duplicate vertices (preserves loop UVs) and remove tiny stray islands
    bm = bmesh.new()
    bm.from_mesh(obj.data)
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=0.0002)

    visited = set()
    stray_verts = []
    for v in bm.verts:
        if v.index in visited:
            continue
        stack = [v]
        comp = []
        visited.add(v.index)
        while stack:
            cur = stack.pop()
            comp.append(cur)
            for edge in cur.link_edges:
                other = edge.other_vert(cur)
                if other.index not in visited:
                    visited.add(other.index)
                    stack.append(other)
        if len(comp) < 40:
            stray_verts.extend(comp)
    if stray_verts:
        bmesh.ops.delete(bm, geom=stray_verts, context="VERTS")
        print(f"[{name}] Removed {len(stray_verts)} stray noise vertices")

    bm.to_mesh(obj.data)
    bm.free()

    # Center X/Y at 0, place bottom at Z=0, scale uniformly to height=1.0
    verts = [v.co for v in obj.data.vertices]
    cx = 0.5 * (min(v.x for v in verts) + max(v.x for v in verts))
    cy = 0.5 * (min(v.y for v in verts) + max(v.y for v in verts))
    min_z = min(v.z for v in verts)
    max_z = max(v.z for v in verts)
    scale = 1.0 / max(1e-5, max_z - min_z)
    for v in obj.data.vertices:
        v.co.x = (v.co.x - cx) * scale
        v.co.y = (v.co.y - cy) * scale
        v.co.z = (v.co.z - min_z) * scale
    obj.data.update()

    # Decimate to target ~8,000 triangles (within 6,000 - 10,000) preserving UVs.
    # Protect thin foot/toe geometry (z < 0.09) on penguin & rabbit from collapsing.
    tris_before = sum(len(p.vertices) - 2 for p in obj.data.polygons)
    if tris_before > TARGET_TRIS:
        protect_feet = name in ("penguin", "rabbit")
        if protect_feet:
            foot_verts = [v.index for v in obj.data.vertices if v.co.z < 0.09]
            foot_tris = sum(1 for p in obj.data.polygons if all(obj.data.vertices[vi].co.z < 0.09 for vi in p.vertices))
            vg_prot = obj.vertex_groups.new(name="_protect_feet")
            vg_prot.add(foot_verts, 1.0, "REPLACE")
            # Blender Decimate ratio counts against total mesh tris even with vertex_group mask
            ratio = min(1.0, (TARGET_TRIS + foot_tris * 0.35) / float(tris_before))
        else:
            ratio = TARGET_TRIS / float(tris_before)

        mod = obj.modifiers.new("Decimate", "DECIMATE")
        mod.decimate_type = "COLLAPSE"
        mod.ratio = ratio
        mod.use_collapse_triangulate = True
        if protect_feet:
            mod.vertex_group = "_protect_feet"
            mod.invert_vertex_group = True
        bpy.ops.object.modifier_apply(modifier=mod.name)

        if protect_feet and "_protect_feet" in obj.vertex_groups:
            obj.vertex_groups.remove(obj.vertex_groups["_protect_feet"])

    bpy.ops.object.shade_smooth()
    tris_after = sum(len(p.vertices) - 2 for p in obj.data.polygons)
    print(f"[{name}] Mesh normalized & decimated: {tris_before} -> {tris_after} tris")
    return obj


def configure_pbr_material(obj: bpy.types.Object, name: str) -> None:
    """Enforces metallic=0, mascot-specific roughness, and clean embedded BaseColor texture."""
    target_roughness = ROUGHNESS_BY_MASCOT[name]
    for mat in obj.data.materials:
        if not mat or not mat.use_nodes or not mat.node_tree:
            continue
        nt = mat.node_tree
        bsdf = next((n for n in nt.nodes if n.type == "BSDF_PRINCIPLED"), None)
        tex = next((n for n in nt.nodes if n.type == "TEX_IMAGE" and n.image), None)
        if not bsdf:
            continue

        if tex:
            for link in list(bsdf.inputs["Base Color"].links):
                nt.links.remove(link)
            nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
        bsdf.inputs["Metallic"].default_value = 0.0
        bsdf.inputs["Roughness"].default_value = target_roughness


def compute_geodesic_distances(bm: bmesh.types.BMesh, seed_pt: tuple[float, float, float]) -> dict[int, float]:
    """Computes surface geodesic distances along mesh edges from the vertex closest to `seed_pt`."""
    sp = Vector(seed_pt)
    seed_vert = min(bm.verts, key=lambda v: (v.co - sp).length)
    dist = {seed_vert.index: 0.0}
    pq: list[tuple[float, int]] = [(0.0, seed_vert.index)]
    while pq:
        d, u = heapq.heappop(pq)
        if d > dist[u]:
            continue
        vu = bm.verts[u]
        for edge in vu.link_edges:
            ov = edge.other_vert(vu)
            nd = d + (vu.co - ov.co).length
            if nd < dist.get(ov.index, 1e9):
                dist[ov.index] = nd
                heapq.heappush(pq, (nd, ov.index))
    return dist


def refine_weights(obj: bpy.types.Object, name: str) -> None:
    """Clamps Bone Heat weights with geodesic/anatomical masks, smooths, and limits to 4."""
    cfg = ANATOMICAL_MASKS[name]
    head_mask_fn: Callable[[Vector], float] = cfg["head_mask"]  # type: ignore[assignment]
    part_masks: dict[str, Callable[[Vector], float]] = cfg["parts"]  # type: ignore[assignment]
    geo_specs = GEODESIC_PART_SPECS.get(name, {})
    vgs = {vg.name: vg for vg in obj.vertex_groups}

    bm = bmesh.new()
    bm.from_mesh(obj.data)
    bm.verts.ensure_lookup_table()
    dmaps = {pname: compute_geodesic_distances(bm, spec[0]) for pname, spec in geo_specs.items()}
    neighbors = {v.index: [e.other_vert(v).index for e in v.link_edges] for v in bm.verts}
    bm.free()

    for v in obj.data.vertices:
        p = v.co
        raw = {g.group: g.weight for g in v.groups}
        weights = {vg.name: raw.get(vg.index, 0.0) for vg in obj.vertex_groups}

        # Keep root purely as parent node; transfer any root weights into body
        weights["body"] = weights.get("body", 0.0) + weights.get("root", 0.0)
        weights["root"] = 0.0

        # Apply geodesic surface-distance masks when configured (prevents belly/hip bleed)
        for part_name, (_, d_in, d_out, z0, z1, y_max) in geo_specs.items():
            if part_name not in weights:
                continue
            d = dmaps[part_name].get(v.index, 999.0)
            m = 1.0 - smoothstep(d_in, d_out, d)
            if part_name.endswith("_l") and p.x < 0.02:
                m = 0.0
            if part_name.endswith("_r") and p.x > -0.02:
                m = 0.0
            if z0 is not None:
                m *= smoothstep(z0 - 0.02, z0 + 0.02, p.z)
            m *= 1.0 - smoothstep(z1 - 0.02, z1 + 0.02, p.z)
            if y_max is not None:
                m *= 1.0 - smoothstep(y_max - 0.02, y_max + 0.03, p.y)
            orig = weights[part_name]
            kept = max(orig * m, m) if m > 0.4 else orig * m
            excess = orig - kept
            weights[part_name] = kept
            parent_slot = "head" if part_name.startswith("ear_") else "body"
            weights[parent_slot] = max(0.0, weights.get(parent_slot, 0.0) + excess)

        for part_name, mask_fn in part_masks.items():
            if part_name not in weights:
                continue
            m = mask_fn(p)
            orig = weights[part_name]
            kept = orig * m
            if m > 0.85 and part_name.startswith(("arm_", "ear_", "tail")):
                kept = max(kept, m * 0.85)
            excess = orig - kept
            weights[part_name] = kept
            parent_slot = "head" if part_name.startswith("ear_") else "body"
            weights[parent_slot] = weights.get(parent_slot, 0.0) + excess

        hm = head_mask_fn(p)
        hb = weights.get("head", 0.0) + weights.get("body", 0.0)
        if hb > 0.0:
            weights["head"] = hb * hm
            weights["body"] = hb * (1.0 - hm)

        total = sum(weights.values())
        if total <= 1e-6:
            weights["body"] = 1.0
            total = 1.0

        for bname, val in weights.items():
            vg = vgs[bname]
            nv = val / total
            if nv > 0.001:
                vg.add([v.index], nv, "REPLACE")
            else:
                try:
                    vg.remove([v.index])
                except RuntimeError:
                    pass

    # Smooth weights across topological neighbors to prevent sharp crease spikes
    group_names = [vg.name for vg in obj.vertex_groups]
    cur_weights: list[dict[str, float]] = []
    for v in obj.data.vertices:
        raw = {g.group: g.weight for g in v.groups}
        cur_weights.append({vg.name: raw.get(vg.index, 0.0) for vg in obj.vertex_groups})

    factor = 0.5
    for _ in range(3):
        next_weights: list[dict[str, float]] = []
        for idx, nbs in neighbors.items():
            if not nbs:
                next_weights.append(cur_weights[idx])
                continue
            avg = {gn: 0.0 for gn in group_names}
            inv_n = 1.0 / len(nbs)
            for nb in nbs:
                nw = cur_weights[nb]
                for gn in group_names:
                    avg[gn] += nw[gn] * inv_n
            blended = {
                gn: cur_weights[idx][gn] * (1.0 - factor) + avg[gn] * factor
                for gn in group_names
            }
            next_weights.append(blended)
        cur_weights = next_weights

    for idx, wmap in enumerate(cur_weights):
        total = sum(wmap.values())
        if total <= 1e-6:
            wmap["body"] = 1.0
            total = 1.0
        for gn, val in wmap.items():
            vg = vgs[gn]
            nv = val / total
            if nv > 0.001:
                vg.add([idx], nv, "REPLACE")
            else:
                try:
                    vg.remove([idx])
                except RuntimeError:
                    pass

    bpy.context.view_layer.objects.active = obj
    bpy.ops.object.vertex_group_limit_total(limit=4)
    bpy.ops.object.vertex_group_normalize_all(group_select_mode="ALL", lock_active=False)


def rig_and_animate(obj: bpy.types.Object, name: str) -> bpy.types.Object:
    """Creates Armature, binds Automatic Weights + refinement, aligns axes, and keys idle clip."""
    spec = MASCOT_RIGS[name]
    arm_data = bpy.data.armatures.new("mascot_rig")
    arm_obj = bpy.data.objects.new("mascot_rig", arm_data)
    bpy.context.collection.objects.link(arm_obj)
    bpy.context.view_layer.objects.active = arm_obj

    bpy.ops.object.mode_set(mode="EDIT")
    created: dict[str, bpy.types.EditBone] = {}
    for bname, pname, head_pt, tail_pt in spec:
        bone = arm_data.edit_bones.new(bname)
        bone.head = Vector(head_pt)
        bone.tail = Vector(tail_pt)
        bone.roll = 0.0
        if pname:
            bone.parent = created[pname]
        created[bname] = bone

    bpy.ops.object.mode_set(mode="OBJECT")
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    arm_obj.select_set(True)
    bpy.context.view_layer.objects.active = arm_obj
    bpy.ops.object.parent_set(type="ARMATURE_AUTO")

    refine_weights(obj, name)

    # Align every bone along +Z with roll=0 so glTF bone local (X, Y, Z) matches
    # glTF world (X, Y, Z) expected by GlbRigAnimator.composeNodeRotation.
    bpy.context.view_layer.objects.active = arm_obj
    bpy.ops.object.mode_set(mode="EDIT")
    for bone in arm_data.edit_bones:
        bone.tail = bone.head + Vector((0.0, 0.0, 0.06))
        bone.roll = 0.0

    # Embed a gentle 2.0s `idle` action with channels on EVERY bone so
    # GlbRigAnimator (`hasClips=true`) resets all bone base transforms each frame
    # and runs `animator.updateBoneMatrices()`.
    bpy.ops.object.mode_set(mode="POSE")
    action = bpy.data.actions.new(name="idle")
    arm_obj.animation_data_create()
    arm_obj.animation_data.action = action

    bpy.context.scene.render.fps = 24
    bpy.context.scene.frame_start = 1
    bpy.context.scene.frame_end = 49

    for frame in (1, 25, 49):
        bpy.context.scene.frame_set(frame)
        for pb in arm_obj.pose.bones:
            pb.rotation_mode = "QUATERNION"
            pb.location = (0.0, 0.0, 0.0)
            pb.scale = (1.0, 1.0, 1.0)
            if pb.name == "body" and frame == 25:
                # Subtle idle chest tilt (0.8 deg) keeps animation active without fighting procedural motion
                pb.rotation_mode = "XYZ"
                pb.rotation_euler = (math.radians(0.8), 0.0, 0.0)
                pb.rotation_mode = "QUATERNION"
            else:
                pb.rotation_quaternion = (1.0, 0.0, 0.0, 0.0)
            pb.keyframe_insert(data_path="location", frame=frame)
            pb.keyframe_insert(data_path="rotation_quaternion", frame=frame)
            pb.keyframe_insert(data_path="scale", frame=frame)

    bpy.context.scene.frame_set(1)
    bpy.ops.object.mode_set(mode="OBJECT")

    # Final grounding pass: ensure rest-pose floor contact sits cleanly at z=0 (y=0 in glTF)
    # and verify 100% of vertices have normalized non-zero weights (sum == 1.0).
    for v in obj.data.vertices:
        wsum = sum(g.weight for g in v.groups)
        if wsum < 0.99:
            vgs_map = {vg.name: vg for vg in obj.vertex_groups}
            vgs_map["body"].add([v.index], 1.0, "REPLACE")

    depsgraph = bpy.context.evaluated_depsgraph_get()
    eval_obj = obj.evaluated_get(depsgraph)
    eval_mesh = eval_obj.to_mesh()
    min_z = min((obj.matrix_world @ v.co).z for v in eval_mesh.vertices)
    eval_obj.to_mesh_clear()

    if abs(min_z) > 1e-5:
        for v in obj.data.vertices:
            v.co.z -= min_z
        obj.data.update()
        bpy.context.view_layer.objects.active = arm_obj
        bpy.ops.object.mode_set(mode="EDIT")
        for bone in arm_data.edit_bones:
            bone.head.z -= min_z
            bone.tail.z -= min_z
        bpy.ops.object.mode_set(mode="OBJECT")

    leg_l_cnt = sum(1 for v in obj.data.vertices if any(obj.vertex_groups[g.group].name in ("leg_l", "leg_fl") and g.weight > 0.1 for g in v.groups))
    leg_r_cnt = sum(1 for v in obj.data.vertices if any(obj.vertex_groups[g.group].name in ("leg_r", "leg_fr") and g.weight > 0.1 for g in v.groups))
    zs_final = [v.co.z for v in obj.data.vertices]
    print(f"[{name}] Grounded y=[{min(zs_final):.5f}, {max(zs_final):.5f}], leg_l/fl verts={leg_l_cnt}, leg_r/fr verts={leg_r_cnt}")
    return arm_obj


def process_mascot(name: str) -> None:
    """Runs full backup -> normalize -> decimate -> material -> rig -> export pipeline."""
    src_path = ensure_raw_backup(name)
    dst_path = MASCOTS_DIR / f"{name}.glb"

    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=str(src_path))

    mesh_obj = clean_and_normalize_mesh(name)
    configure_pbr_material(mesh_obj, name)
    rig_and_animate(mesh_obj, name)

    bpy.ops.export_scene.gltf(
        filepath=str(dst_path),
        export_format="GLB",
        export_yup=True,
        export_apply=False,
        export_skins=True,
        export_def_bones=False,
        export_animations=True,
        export_animation_mode="ACTIONS",
        export_optimize_animation_size=False,
        export_optimize_animation_keep_anim_armature=True,
        export_lights=False,
        export_cameras=False,
    )
    print(f"[{name}] Exported -> {dst_path} ({dst_path.stat().st_size:,} bytes)")


def main() -> int:
    for name in ("corgi", "penguin", "rabbit", "iguana"):
        process_mascot(name)
    print("All 4 mascots processed and rigged successfully.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
