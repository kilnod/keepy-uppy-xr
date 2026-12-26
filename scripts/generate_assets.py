#!/usr/bin/env python3
"""
Procedural 3D glTF 2.0 (.glb) and spatial audio (.wav) asset generator for Keepy Uppy XR.

All 3D models are tuned for XREAL AURA's optical see-through display:
- Bright, saturated high-luminance colors with subtle emissive radiance so balloons
  remain vivid in sunlit rooms (black = transparent on optical see-through).
- KHR_materials_clearcoat on balloons for realistic glossy latex specular highlights.
- Clean unit-scale meters matching Android XR / SceneCore conventions.

All audio clips are 44.1 kHz, 16-bit mono PCM WAV for optimal positional spatialization
via Jetpack SceneCore SpatialSoundPool.
"""

import json
import math
import os
import random
import struct
import wave
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODELS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models"
SOUNDS_DIR = ROOT / "app" / "src" / "main" / "assets" / "sounds"


# ---------------------------------------------------------------------------
# glTF 2.0 (.glb) binary writer
# ---------------------------------------------------------------------------

def _pad4(data: bytes, pad_byte: bytes = b"\x00") -> bytes:
    rem = len(data) % 4
    return data if rem == 0 else data + pad_byte * (4 - rem)


def write_glb(
    out_path: Path,
    positions: list[tuple[float, float, float]],
    normals: list[tuple[float, float, float]],
    indices: list[int],
    base_color: tuple[float, float, float, float],
    metallic: float = 0.02,
    roughness: float = 0.18,
    emissive: tuple[float, float, float] = (0.0, 0.0, 0.0),
    clearcoat: float = 0.0,
    clearcoat_roughness: float = 0.08,
    double_sided: bool = False,
    unlit: bool = False,
    alpha_mode: str = "OPAQUE",
) -> None:
    pos_bytes = b"".join(struct.pack("<3f", *p) for p in positions)
    nrm_bytes = b"".join(struct.pack("<3f", *n) for n in normals)
    use_u32 = len(positions) > 65535
    if use_u32:
        idx_bytes = b"".join(struct.pack("<I", i) for i in indices)
        idx_comp_type = 5125
    else:
        idx_bytes = b"".join(struct.pack("<H", i) for i in indices)
        idx_comp_type = 5123

    pos_off = 0
    pos_len = len(pos_bytes)
    nrm_off = len(_pad4(pos_bytes))
    nrm_len = len(nrm_bytes)
    bin_part1 = _pad4(pos_bytes) + _pad4(nrm_bytes)
    idx_off = len(bin_part1)
    idx_len = len(idx_bytes)
    bin_blob = _pad4(bin_part1 + idx_bytes)

    xs = [p[0] for p in positions]
    ys = [p[1] for p in positions]
    zs = [p[2] for p in positions]

    material: dict = {
        "name": out_path.stem + "_mat",
        "pbrMetallicRoughness": {
            "baseColorFactor": list(base_color),
            "metallicFactor": metallic,
            "roughnessFactor": roughness,
        },
        "doubleSided": double_sided,
    }
    if alpha_mode != "OPAQUE":
        material["alphaMode"] = alpha_mode
    if any(c > 0.0 for c in emissive):
        material["emissiveFactor"] = list(emissive)

    extensions_used: list[str] = []
    mat_ext: dict = {}
    if unlit:
        extensions_used.append("KHR_materials_unlit")
        mat_ext["KHR_materials_unlit"] = {}
    elif clearcoat > 0.0:
        extensions_used.append("KHR_materials_clearcoat")
        mat_ext["KHR_materials_clearcoat"] = {
            "clearcoatFactor": clearcoat,
            "clearcoatRoughnessFactor": clearcoat_roughness,
        }
    if mat_ext:
        material["extensions"] = mat_ext

    gltf: dict = {
        "asset": {"version": "2.0", "generator": "KeepyUppyXR-AssetGen"},
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [{"mesh": 0, "name": out_path.stem}],
        "meshes": [
            {
                "name": out_path.stem + "_mesh",
                "primitives": [
                    {
                        "attributes": {"POSITION": 0, "NORMAL": 1},
                        "indices": 2,
                        "material": 0,
                    }
                ],
            }
        ],
        "materials": [material],
        "buffers": [{"byteLength": len(bin_blob)}],
        "bufferViews": [
            {"buffer": 0, "byteOffset": pos_off, "byteLength": pos_len, "target": 34962},
            {"buffer": 0, "byteOffset": nrm_off, "byteLength": nrm_len, "target": 34962},
            {"buffer": 0, "byteOffset": idx_off, "byteLength": idx_len, "target": 34963},
        ],
        "accessors": [
            {
                "bufferView": 0,
                "componentType": 5126,
                "count": len(positions),
                "type": "VEC3",
                "min": [min(xs), min(ys), min(zs)],
                "max": [max(xs), max(ys), max(zs)],
            },
            {
                "bufferView": 1,
                "componentType": 5126,
                "count": len(normals),
                "type": "VEC3",
            },
            {
                "bufferView": 2,
                "componentType": idx_comp_type,
                "count": len(indices),
                "type": "SCALAR",
            },
        ],
    }
    if extensions_used:
        gltf["extensionsUsed"] = extensions_used

    json_bytes = _pad4(json.dumps(gltf, separators=(",", ":")).encode("utf-8"), b" ")
    total_len = 12 + 8 + len(json_bytes) + 8 + len(bin_blob)
    header = struct.pack("<3I", 0x46546C67, 2, total_len)
    json_chunk = struct.pack("<2I", len(json_bytes), 0x4E4F534A) + json_bytes
    bin_chunk = struct.pack("<2I", len(bin_blob), 0x004E4942) + bin_blob

    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(header + json_chunk + bin_chunk)


# ---------------------------------------------------------------------------
# Mesh Builders
# ---------------------------------------------------------------------------

def build_lathe_mesh(profile: list[tuple[float, float]], radial_segs: int = 36):
    """
    Revolves a 2D (radius, y) profile from bottom to top around the +Y axis.
    Computes smooth outward normals from adjacent profile tangents.
    """
    n_rings = len(profile)
    # Compute 2D profile outward normals (dr, dy) -> outward is (dy, -dr)
    prof_normals: list[tuple[float, float]] = []
    for i in range(n_rings):
        if i == 0:
            r0, y0 = profile[0]
            r1, y1 = profile[1]
            nr, ny = (0.0, -1.0) if r0 < 1e-5 else (y1 - y0, -(r1 - r0))
        elif i == n_rings - 1:
            r0, y0 = profile[-2]
            r1, y1 = profile[-1]
            nr, ny = (0.0, 1.0) if r1 < 1e-5 else (y1 - y0, -(r1 - r0))
        else:
            r0, y0 = profile[i - 1]
            r1, y1 = profile[i + 1]
            nr, ny = (y1 - y0, -(r1 - r0))
        mag = math.hypot(nr, ny)
        if mag < 1e-6:
            prof_normals.append((1.0, 0.0))
        else:
            prof_normals.append((nr / mag, ny / mag))

    positions: list[tuple[float, float, float]] = []
    normals: list[tuple[float, float, float]] = []
    indices: list[int] = []

    for i, (rad, y) in enumerate(profile):
        nr, ny = prof_normals[i]
        for j in range(radial_segs):
            theta = (2.0 * math.pi * j) / radial_segs
            ct, st = math.cos(theta), math.sin(theta)
            positions.append((rad * ct, y, rad * st))
            nx, nz = nr * ct, nr * st
            nmag = math.sqrt(nx * nx + ny * ny + nz * nz)
            if nmag < 1e-6:
                normals.append((0.0, 1.0 if y >= 0 else -1.0, 0.0))
            else:
                normals.append((nx / nmag, ny / nmag, nz / nmag))

    for i in range(n_rings - 1):
        row0 = i * radial_segs
        row1 = (i + 1) * radial_segs
        for j in range(radial_segs):
            jn = (j + 1) % radial_segs
            a = row0 + j
            b = row0 + jn
            c = row1 + j
            d = row1 + jn
            # Outward CCW winding when viewed from outside (+X/+Z)
            indices.extend([a, c, b])
            indices.extend([b, c, d])

    return positions, normals, indices


def build_balloon_mesh():
    """
    Classic plump 12-inch latex party balloon (~0.165 m radius, ~0.39 m tall),
    centered around the buoyancy center (y=0), with a sculpted pinched neck and
    flared tie-off knot at the bottom (~y=-0.225 m).
    """
    profile: list[tuple[float, float]] = []
    # Bottom tie-off knot (flared lip -> pinched neck)
    profile.append((0.0, -0.226))
    profile.append((0.017, -0.224))
    profile.append((0.020, -0.214))
    profile.append((0.011, -0.200))
    profile.append((0.009, -0.192))

    # Main pear-shaped balloon body from y=-0.190 to y=+0.175
    steps = 30
    for k in range(1, steps + 1):
        t = k / steps  # 0 at neck, 1 at top crown
        # Smooth pear curve: fuller in upper-middle, gently tapered near neck
        theta = t * math.pi  # 0..pi
        # Base ellipsoid modulated so upper half is rounder and bottom tapers gracefully
        sin_t = math.sin(theta)
        cos_t = math.cos(theta)
        # Pear bulge factor: smaller near t=0, plump near t=0.62
        bulge = 0.72 + 0.34 * (t ** 0.75) - 0.06 * (t ** 3)
        r = 0.165 * sin_t * bulge
        if k == steps:
            r = 0.0
        # Map cos_t from +1 (bottom) to -1 (top)
        y = -0.008 - 0.184 * cos_t
        profile.append((max(0.0, r), y))

    return build_lathe_mesh(profile, radial_segs=40)


def build_string_mesh():
    """
    Slightly wavy luminous ribbon/string hanging downward from y=0 to y=-0.52m.
    Origin is at the balloon knot attachment point (0, 0, 0).
    """
    segs_y = 18
    radial = 8
    radius = 0.0028
    length = 0.52

    positions = []
    normals = []
    indices = []

    for i in range(segs_y + 1):
        t = i / segs_y
        y = -t * length
        # Gentle natural curl along the hanging string
        cx = 0.012 * math.sin(t * math.pi * 2.2) * t
        cz = 0.008 * math.cos(t * math.pi * 1.7) * t
        r = radius * (1.0 - 0.25 * t)
        for j in range(radial):
            ang = 2.0 * math.pi * j / radial
            ca, sa = math.cos(ang), math.sin(ang)
            positions.append((cx + r * ca, y, cz + r * sa))
            normals.append((ca, 0.0, sa))

    for i in range(segs_y):
        r0 = i * radial
        r1 = (i + 1) * radial
        for j in range(radial):
            jn = (j + 1) % radial
            indices.extend([r0 + j, r0 + jn, r1 + j])
            indices.extend([r0 + jn, r1 + jn, r1 + j])

    return positions, normals, indices


def build_torus_mesh(major_r: float, minor_r: float, major_segs: int = 36, minor_segs: int = 14):
    """Horizontal glowing ring in the XZ plane (for floor shadow cue, palm halo, waft ring)."""
    positions = []
    normals = []
    indices = []
    for i in range(major_segs):
        u = 2.0 * math.pi * i / major_segs
        cu, su = math.cos(u), math.sin(u)
        for j in range(minor_segs):
            v = 2.0 * math.pi * j / minor_segs
            cv, sv = math.cos(v), math.sin(v)
            r = major_r + minor_r * cv
            positions.append((r * cu, minor_r * sv, r * su))
            normals.append((cv * cu, sv, cv * su))

    for i in range(major_segs):
        inext = (i + 1) % major_segs
        for j in range(minor_segs):
            jnext = (j + 1) % minor_segs
            a = i * minor_segs + j
            b = inext * minor_segs + j
            c = i * minor_segs + jnext
            d = inext * minor_segs + jnext
            indices.extend([a, b, c])
            indices.extend([b, d, c])
    return positions, normals, indices


def build_chevron_arrow_mesh():
    """
    Sleek 3D off-screen directional chevron arrow pointing along +X in XY plane,
    so rotating around Z in head-locked HUD space points cleanly in any screen-edge direction.
    """
    # Extruded symmetric chevron pointing toward +X
    z_half = 0.004
    pts_2d = [
        (0.055, 0.0),      # 0 tip
        (-0.025, 0.044),   # 1 upper outer wing
        (-0.042, 0.030),   # 2 upper back notch
        (-0.002, 0.0),     # 3 inner notch
        (-0.042, -0.030),  # 4 lower back notch
        (-0.025, -0.044),  # 5 lower outer wing
    ]
    tris_2d = [
        (0, 1, 3),
        (1, 2, 3),
        (0, 3, 5),
        (3, 4, 5),
    ]
    positions = []
    normals = []
    indices = []

    # Front face (+Z)
    for x, y in pts_2d:
        positions.append((x, y, z_half))
        normals.append((0.0, 0.0, 1.0))
    for a, b, c in tris_2d:
        indices.extend([a, b, c])

    # Back face (-Z)
    off = len(pts_2d)
    for x, y in pts_2d:
        positions.append((x, y, -z_half))
        normals.append((0.0, 0.0, -1.0))
    for a, b, c in tris_2d:
        indices.extend([off + a, off + c, off + b])

    # Side perimeter walls
    n = len(pts_2d)
    for i in range(n):
        j = (i + 1) % n
        x0, y0 = pts_2d[i]
        x1, y1 = pts_2d[j]
        dx, dy = x1 - x0, y1 - y0
        nx, ny = dy, -dx
        mag = math.hypot(nx, ny) or 1.0
        nx, ny = nx / mag, ny / mag
        base = len(positions)
        positions.extend([
            (x0, y0, z_half),
            (x1, y1, z_half),
            (x1, y1, -z_half),
            (x0, y0, -z_half),
        ])
        normals.extend([(nx, ny, 0.0)] * 4)
        indices.extend([base, base + 2, base + 1, base, base + 3, base + 2])

    return positions, normals, indices


def build_shard_mesh():
    """Curved triangular-diamond latex confetti shard for balloon pops."""
    positions = [
        (0.0, 0.034, 0.003),
        (-0.024, 0.004, -0.004),
        (0.024, -0.002, -0.004),
        (0.004, -0.030, 0.005),
    ]
    normals = [
        (0.0, 0.1, 0.995),
        (-0.2, 0.0, 0.98),
        (0.2, 0.0, 0.98),
        (0.0, -0.1, 0.995),
    ]
    indices = [0, 1, 2, 1, 3, 2]
    return positions, normals, indices


# ---------------------------------------------------------------------------
# Procedural Spatial Audio (.wav) Generators (44.1 kHz, 16-bit mono PCM)
# ---------------------------------------------------------------------------

SR = 44100


def write_wav(out_path: Path, samples: list[float]) -> None:
    out_path.parent.mkdir(parents=True, exist_ok=True)
    peak = max((abs(s) for s in samples), default=1.0)
    scale = 0.92 / peak if peak > 0.92 else 1.0
    pcm = bytearray()
    for s in samples:
        v = max(-1.0, min(1.0, s * scale))
        pcm.extend(struct.pack("<h", int(v * 32767)))
    with wave.open(str(out_path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(SR)
        wf.writeframes(bytes(pcm))


def gen_bap_sound(base_freq: float, dur: float, punch: float) -> list[float]:
    """Hollow rubbery balloon 'bap / boing' resonance."""
    n = int(SR * dur)
    rng = random.Random(42)
    out = []
    phase1 = 0.0
    phase2 = 0.0
    lp = 0.0
    for i in range(n):
        t = i / SR
        # Pitch dips slightly then springs up like stretched latex membrane
        freq = base_freq * (1.0 + 0.38 * math.exp(-t * 28.0) - 0.10 * math.exp(-t * 9.0))
        phase1 += 2.0 * math.pi * freq / SR
        phase2 += 2.0 * math.pi * (freq * 1.92) / SR
        env = math.exp(-t * 14.0) * (1.0 - math.exp(-t * 420.0))
        body = math.sin(phase1) * 0.78 + math.sin(phase2) * 0.24 * math.exp(-t * 22.0)
        # Soft palm-on-latex slap transient
        noise = rng.uniform(-1.0, 1.0)
        lp = lp * 0.72 + noise * 0.28
        slap = lp * math.exp(-t * 95.0) * punch
        out.append((body * env + slap) * 0.85)
    return out


def gen_waft_whoosh() -> list[float]:
    """Gentle airy rising breeze when wafting a palm beneath a balloon."""
    dur = 0.42
    n = int(SR * dur)
    rng = random.Random(77)
    out = []
    lp1 = 0.0
    lp2 = 0.0
    for i in range(n):
        t = i / SR
        u = t / dur
        env = math.sin(math.pi * u) ** 1.3
        noise = rng.uniform(-1.0, 1.0)
        # Rising bandpass sweep for airy whoosh
        alpha = 0.04 + 0.14 * math.sin(math.pi * u)
        lp1 += alpha * (noise - lp1)
        lp2 += (alpha * 0.45) * (lp1 - lp2)
        band = (lp1 - lp2) * 3.8
        # Very soft airy harmonic shimmer
        shimmer = math.sin(2.0 * math.pi * (280.0 + 220.0 * u) * t) * 0.06
        out.append((band + shimmer) * env * 0.75)
    return out


def gen_balloon_pop() -> list[float]:
    """Sharp, joyful latex balloon POP!"""
    dur = 0.32
    n = int(SR * dur)
    rng = random.Random(101)
    out = []
    lp = 0.0
    for i in range(n):
        t = i / SR
        noise = rng.uniform(-1.0, 1.0)
        # Crisp initial snap + fast low-mid thump + short crackling tail
        snap = noise * math.exp(-t * 85.0)
        thump = math.sin(2.0 * math.pi * (150.0 * math.exp(-t * 25.0) + 55.0) * t) * math.exp(-t * 38.0)
        lp = lp * 0.82 + noise * 0.18
        tail = lp * math.exp(-t * 18.0) * 0.28
        # Slight latex tear crackle
        crackle = (noise if abs(noise) > 0.85 else 0.0) * math.exp(-t * 32.0) * 0.35
        out.append(snap * 0.9 + thump * 0.65 + tail + crackle)
    return out


def gen_balloon_deflate() -> list[float]:
    """Chaotic comedic sputtering deflation 'pffffrrrt-weeeee-pffft!'."""
    dur = 1.35
    n = int(SR * dur)
    rng = random.Random(202)
    out = []
    phase = 0.0
    flutter_phase = 0.0
    lp = 0.0
    for i in range(n):
        t = i / SR
        u = t / dur
        # Rapidly fluttering rubber neck reed (28 Hz -> 14 Hz) + pitch squeal wobble
        flutter_freq = 34.0 - 16.0 * u + 8.0 * math.sin(2.0 * math.pi * 4.5 * t)
        flutter_phase += 2.0 * math.pi * flutter_freq / SR
        reed = 0.5 + 0.5 * math.sin(flutter_phase)

        # Pitch wanders crazily then drops off at the end
        squeal_freq = 420.0 + 260.0 * math.sin(2.0 * math.pi * 3.1 * t) * (1.0 - u) - 210.0 * (u ** 1.6)
        phase += 2.0 * math.pi * max(75.0, squeal_freq) / SR
        # Saw-like buzzing rubber reed
        buzz = math.tanh(2.4 * math.sin(phase) + 0.8 * math.sin(2.0 * phase)) * (0.35 + 0.65 * reed)

        # Hissing escaping air
        noise = rng.uniform(-1.0, 1.0)
        lp = lp * 0.55 + noise * 0.45
        hiss = (noise - lp) * (0.45 + 0.35 * reed)

        env = min(1.0, t / 0.03) * (1.0 - max(0.0, (u - 0.78) / 0.22))
        out.append((buzz * 0.58 + hiss * 0.42) * env * 0.85)
    return out


def gen_balloon_spawn() -> list[float]:
    """Cheerful rising 'fwoop-bloop!' inflate/release chime."""
    dur = 0.30
    n = int(SR * dur)
    out = []
    phase = 0.0
    for i in range(n):
        t = i / SR
        u = t / dur
        freq = 240.0 + 460.0 * (u ** 0.75)
        phase += 2.0 * math.pi * freq / SR
        env = math.sin(math.pi * u) ** 0.85
        sig = math.sin(phase) * 0.72 + math.sin(phase * 2.0) * 0.20 * (1.0 - u)
        out.append(sig * env * 0.72)
    return out


def gen_offscreen_ping() -> list[float]:
    """Soft, pleasant double-harmonic spatial locator chime for off-screen balloons."""
    dur = 0.26
    n = int(SR * dur)
    out = []
    for i in range(n):
        t = i / SR
        env = math.exp(-t * 14.0) * (1.0 - math.exp(-t * 280.0))
        sig = math.sin(2.0 * math.pi * 660.0 * t) * 0.7 + math.sin(2.0 * math.pi * 990.0 * t) * 0.3
        out.append(sig * env * 0.55)
    return out


def gen_wall_boop() -> list[float]:
    """Ultra-soft muffled rubbery bump against a wall/ceiling/table."""
    return gen_bap_sound(base_freq=145.0, dur=0.14, punch=0.15)


def main() -> None:
    MODELS_DIR.mkdir(parents=True, exist_ok=True)
    SOUNDS_DIR.mkdir(parents=True, exist_ok=True)

    # Vivid, optical-see-through friendly balloon palette (name, RGBA, emissive RGB)
    palette = [
        ("red",     (1.00, 0.22, 0.32, 1.0), (0.28, 0.05, 0.08)),
        ("cyan",    (0.10, 0.88, 1.00, 1.0), (0.04, 0.26, 0.32)),
        ("yellow",  (1.00, 0.86, 0.14, 1.0), (0.30, 0.24, 0.03)),
        ("magenta", (1.00, 0.24, 0.82, 1.0), (0.28, 0.05, 0.22)),
        ("lime",    (0.32, 1.00, 0.36, 1.0), (0.08, 0.28, 0.09)),
        ("orange",  (1.00, 0.52, 0.12, 1.0), (0.30, 0.13, 0.02)),
    ]

    b_pos, b_nrm, b_idx = build_balloon_mesh()
    s_pos, s_nrm, s_idx = build_shard_mesh()

    for name, rgba, emis in palette:
        write_glb(
            MODELS_DIR / f"balloon_{name}.glb",
            b_pos, b_nrm, b_idx,
            base_color=rgba,
            metallic=0.04,
            roughness=0.16,
            emissive=emis,
            clearcoat=0.95,
            clearcoat_roughness=0.08,
        )
        write_glb(
            MODELS_DIR / f"shard_{name}.glb",
            s_pos, s_nrm, s_idx,
            base_color=rgba,
            metallic=0.05,
            roughness=0.22,
            emissive=tuple(c * 1.4 for c in emis),
            double_sided=True,
        )

    # Dangling balloon string
    str_pos, str_nrm, str_idx = build_string_mesh()
    write_glb(
        MODELS_DIR / "balloon_string.glb",
        str_pos, str_nrm, str_idx,
        base_color=(0.98, 0.98, 1.0, 1.0),
        emissive=(0.45, 0.45, 0.50),
        unlit=True,
    )

    # Off-screen directional arrows (normal cyan-gold & urgent coral-red)
    arr_pos, arr_nrm, arr_idx = build_chevron_arrow_mesh()
    write_glb(
        MODELS_DIR / "offscreen_arrow.glb",
        arr_pos, arr_nrm, arr_idx,
        base_color=(0.25, 0.96, 1.0, 1.0),
        emissive=(0.25, 0.96, 1.0),
        unlit=True,
    )
    write_glb(
        MODELS_DIR / "offscreen_arrow_urgent.glb",
        arr_pos, arr_nrm, arr_idx,
        base_color=(1.0, 0.24, 0.24, 1.0),
        emissive=(1.0, 0.24, 0.24),
        unlit=True,
    )

    # Floor warning ring (safe cyan + low-altitude warning amber/red)
    fr_pos, fr_nrm, fr_idx = build_torus_mesh(major_r=0.19, minor_r=0.011, major_segs=36, minor_segs=10)
    write_glb(
        MODELS_DIR / "floor_ring.glb",
        fr_pos, fr_nrm, fr_idx,
        base_color=(0.45, 0.95, 1.0, 0.80),
        emissive=(0.35, 0.85, 1.0),
        unlit=True,
        alpha_mode="BLEND",
    )
    write_glb(
        MODELS_DIR / "floor_ring_danger.glb",
        fr_pos, fr_nrm, fr_idx,
        base_color=(1.0, 0.30, 0.20, 0.92),
        emissive=(1.0, 0.28, 0.16),
        unlit=True,
        alpha_mode="BLEND",
    )

    # Waft updraft air-puff ring
    wf_pos, wf_nrm, wf_idx = build_torus_mesh(major_r=0.11, minor_r=0.008, major_segs=28, minor_segs=8)
    write_glb(
        MODELS_DIR / "waft_ring.glb",
        wf_pos, wf_nrm, wf_idx,
        base_color=(0.75, 0.98, 1.0, 0.65),
        emissive=(0.60, 0.92, 1.0),
        unlit=True,
        alpha_mode="BLEND",
    )

    # Subtle hand palm halo so player sees tracked hands in optical see-through space
    hh_pos, hh_nrm, hh_idx = build_torus_mesh(major_r=0.052, minor_r=0.0045, major_segs=24, minor_segs=8)
    write_glb(
        MODELS_DIR / "hand_halo.glb",
        hh_pos, hh_nrm, hh_idx,
        base_color=(0.55, 1.0, 0.82, 0.55),
        emissive=(0.45, 0.95, 0.78),
        unlit=True,
        alpha_mode="BLEND",
    )

    # Generate all spatial audio WAV clips
    write_wav(SOUNDS_DIR / "bap_soft.wav", gen_bap_sound(base_freq=185.0, dur=0.22, punch=0.28))
    write_wav(SOUNDS_DIR / "bap_hard.wav", gen_bap_sound(base_freq=150.0, dur=0.28, punch=0.55))
    write_wav(SOUNDS_DIR / "waft_whoosh.wav", gen_waft_whoosh())
    write_wav(SOUNDS_DIR / "balloon_pop.wav", gen_balloon_pop())
    write_wav(SOUNDS_DIR / "balloon_deflate.wav", gen_balloon_deflate())
    write_wav(SOUNDS_DIR / "balloon_spawn.wav", gen_balloon_spawn())
    write_wav(SOUNDS_DIR / "offscreen_ping.wav", gen_offscreen_ping())
    write_wav(SOUNDS_DIR / "wall_boop.wav", gen_wall_boop())

    print(f"Generated {len(list(MODELS_DIR.glob('*.glb')))} .glb models in {MODELS_DIR}")
    print(f"Generated {len(list(SOUNDS_DIR.glob('*.wav')))} .wav sounds in {SOUNDS_DIR}")


if __name__ == "__main__":
    main()
