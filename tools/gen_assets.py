"""Generates Rackmount's static assets and data files.

Run from the repository root:  python -I tools/gen_assets.py
Uses only the standard library. Output goes to src/main/resources and is committed.
Re-run after changing a block list, a name or a placeholder texture here.
"""
import gzip
import json
import struct
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "src" / "main" / "resources"
ASSETS = RES / "assets" / "rackmount"
DATA = RES / "data"
NS = "rackmount"

# Minecraft's dye order (must match NodeColor).
COLORS = ["white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
          "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"]
CABLES = ["cable"] + [c + "_cable" for c in COLORS]
STATUSES = ["offline", "online", "conflict", "too_large"]
DIRECTIONS = {  # blockstate property -> rotation of the north-facing arm model
    "north": {}, "east": {"y": 90}, "south": {"y": 180}, "west": {"y": 270},
    "up": {"x": 270}, "down": {"x": 90},
}


def write_json(path: Path, obj) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(obj, indent=2) + "\n", encoding="utf-8", newline="\n")


def title(name: str) -> str:
    return " ".join(w.capitalize() for w in name.split("_"))


# ---- PNG ---------------------------------------------------------------------------------------

def write_png(path: Path, pixels) -> None:
    """pixels: 16 rows of 16 (r, g, b) tuples."""
    raw = b"".join(b"\x00" + b"".join(struct.pack("BBBB", r, g, b, 255) for r, g, b in row) for row in pixels)

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 6, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(png)


def casing():
    """Dark metal casing with a bevelled border."""
    px = [[(62, 66, 74)] * 16 for _ in range(16)]
    for i in range(16):
        px[0][i] = px[i][0] = (92, 97, 106)
        px[15][i] = px[i][15] = (36, 38, 44)
    return px


def controller_texture(light):
    px = casing()
    for y in range(4, 12):
        for x in range(4, 12):
            px[y][x] = (18, 20, 24)
    for y in range(6, 10):
        for x in range(6, 10):
            px[y][x] = light
    return px


def switch_front():
    px = casing()
    for row in (3, 7, 11):
        for x in range(2, 14):
            px[row][x] = (18, 20, 24)
            px[row + 1][x] = (18, 20, 24)
        for x in range(3, 13, 2):
            px[row][x] = (70, 200, 110)
    return px


def switch_side():
    px = casing()
    for y in range(3, 13, 2):
        for x in range(3, 13):
            px[y][x] = (44, 47, 53)
    return px


def cable_texture():
    """Light grey so the tint shows the dye color; darker edges and a centre stripe."""
    px = [[(214, 214, 214)] * 16 for _ in range(16)]
    for i in range(16):
        for edge in (6, 9):
            px[edge][i] = (168, 168, 168)
            px[i][edge] = (168, 168, 168)
    for i in range(7, 9):
        for j in range(7, 9):
            px[i][j] = (240, 240, 240)
    return px


# ---- NBT (just enough for an empty structure) --------------------------------------------------

def nbt_string(s: str) -> bytes:
    b = s.encode("utf-8")
    return struct.pack(">H", len(b)) + b


def empty_structure(size_x: int, size_y: int, size_z: int, data_version: int) -> bytes:
    body = b""
    body += b"\x03" + nbt_string("DataVersion") + struct.pack(">i", data_version)
    body += b"\x09" + nbt_string("size") + b"\x03" + struct.pack(">i", 3) + struct.pack(">iii", size_x, size_y, size_z)
    for name in ("palette", "blocks", "entities"):
        body += b"\x09" + nbt_string(name) + b"\x0a" + struct.pack(">i", 0)
    return gzip.compress(b"\x0a" + nbt_string("") + body + b"\x00", mtime=0)


# ---- generation --------------------------------------------------------------------------------

def main() -> int:
    tex = ASSETS / "textures" / "block"
    lights = {"offline": (90, 92, 98), "online": (70, 210, 110), "conflict": (225, 60, 60),
              "too_large": (235, 155, 40)}
    for status, light in lights.items():
        write_png(tex / f"controller_{status}.png", controller_texture(light))
    write_png(tex / "switch_rack_front.png", switch_front())
    write_png(tex / "switch_rack_side.png", switch_side())
    write_png(tex / "switch_rack_top.png", casing())
    write_png(tex / "cable.png", cable_texture())

    models = ASSETS / "models"
    # Controller: one cube per status.
    for status in STATUSES:
        write_json(models / "block" / f"controller_{status}.json",
                   {"parent": "minecraft:block/cube_all", "textures": {"all": f"{NS}:block/controller_{status}"}})
    write_json(ASSETS / "blockstates" / "controller.json",
               {"variants": {f"status={s}": {"model": f"{NS}:block/controller_{s}"} for s in STATUSES}})
    write_json(models / "item" / "controller.json", {"parent": f"{NS}:block/controller_online"})

    # Switch Rack: horizontal facing.
    write_json(models / "block" / "switch_rack.json", {
        "parent": "minecraft:block/orientable",
        "textures": {"front": f"{NS}:block/switch_rack_front", "side": f"{NS}:block/switch_rack_side",
                     "top": f"{NS}:block/switch_rack_top"}})
    write_json(ASSETS / "blockstates" / "switch_rack.json", {"variants": {
        f"facing={f}": ({"model": f"{NS}:block/switch_rack"} | ({"y": r} if r else {}))
        for f, r in (("north", 0), ("east", 90), ("south", 180), ("west", 270))}})
    write_json(models / "item" / "switch_rack.json", {"parent": f"{NS}:block/switch_rack"})

    # Cable: core + one arm per connected side, tinted by color (tintindex 0).
    def face(uv, cull=None):
        f = {"uv": uv, "texture": "#cable", "tintindex": 0}
        if cull:
            f["cullface"] = cull
        return f

    core = {"from": [6, 6, 6], "to": [10, 10, 10],
            "faces": {d: face([6, 6, 10, 10]) for d in ("north", "south", "east", "west", "up", "down")}}

    def arm(z_from, z_to, end_face):
        faces = {d: face([0, 6, 6, 10]) for d in ("east", "west", "up", "down")}
        faces[end_face] = face([6, 6, 10, 10], end_face)
        return {"from": [6, 6, z_from], "to": [10, 10, z_to], "faces": faces}

    textures = {"particle": f"{NS}:block/cable", "cable": f"{NS}:block/cable"}
    write_json(models / "block" / "cable_core.json", {"textures": textures, "elements": [core]})
    write_json(models / "block" / "cable_arm.json", {"textures": textures, "elements": [arm(0, 6, "north")]})
    write_json(models / "item" / "cable.json", {"parent": "minecraft:block/block", "textures": textures,
                                                "elements": [core, arm(0, 6, "north"), arm(10, 16, "south")]})
    multipart = [{"apply": {"model": f"{NS}:block/cable_core"}}]
    for side, rot in DIRECTIONS.items():
        multipart.append({"when": {side: "true"}, "apply": {"model": f"{NS}:block/cable_arm", "uvlock": False} | rot})
    for name in CABLES:
        write_json(ASSETS / "blockstates" / f"{name}.json", {"multipart": multipart})
        if name != "cable":
            write_json(models / "item" / f"{name}.json", {"parent": f"{NS}:item/cable"})

    # Language.
    lang = {
        "itemGroup.rackmount": "Rackmount",
        "block.rackmount.controller": "Controller",
        "block.rackmount.switch_rack": "Switch Rack",
        "block.rackmount.cable": "Network Cable",
        "message.rackmount.controller.building": "This network is still being built.",
        "message.rackmount.controller.status": "Network %s: %s blocks (%s cables, %s Switch Racks)",
        "message.rackmount.controller.ports": "Ports: %s of %s used",
        "message.rackmount.controller.switches_ignored": "%s Switch Racks are over the limit and add no ports.",
        "status.rackmount.offline": "offline",
        "status.rackmount.online": "online",
        "status.rackmount.conflict": "in conflict (more than one Controller)",
        "status.rackmount.too_large": "too large",
    }
    for c in COLORS:
        lang[f"block.rackmount.{c}_cable"] = f"{title(c)} Network Cable"
    write_json(ASSETS / "lang" / "en_us.json", lang)

    # Loot tables: every block drops itself.
    for name in ["controller", "switch_rack"] + CABLES:
        write_json(DATA / NS / "loot_table" / "blocks" / f"{name}.json", {
            "type": "minecraft:block",
            "pools": [{"rolls": 1, "bonus_rolls": 0,
                       "entries": [{"type": "minecraft:item", "name": f"{NS}:{name}"}],
                       "conditions": [{"condition": "minecraft:survives_explosion"}]}],
            "random_sequence": f"{NS}:blocks/{name}"})

    write_json(DATA / "minecraft" / "tags" / "block" / "mineable" / "pickaxe.json",
               {"replace": False, "values": [f"{NS}:{n}" for n in ["controller", "switch_rack"] + CABLES]})

    # Empty 9x5x9 GameTest structure. 3955 = Minecraft 1.21.1 data version.
    structure = DATA / NS / "structure" / "empty.nbt"
    structure.parent.mkdir(parents=True, exist_ok=True)
    structure.write_bytes(empty_structure(9, 5, 9, 3955))
    # 21x4x21 for tests that need room (e.g. 100 separate controllers).
    (DATA / NS / "structure" / "empty_large.nbt").write_bytes(empty_structure(21, 4, 21, 3955))

    print("assets generated under", RES)
    return 0


if __name__ == "__main__":
    sys.exit(main())
