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
STATUSES = ["offline", "online", "no_power", "conflict", "too_large"]
RACK_STATUSES = ["offline", "online", "no_power", "no_port"]
RACK_LIGHTS = {"offline": (90, 92, 98), "online": (70, 210, 110), "no_power": (60, 110, 230),
               "no_port": (235, 155, 40)}
BATTERY_COLORS = {1: (200, 60, 60), 2: (230, 180, 50), 3: (80, 200, 230)}
TIER_COLORS = {1: (150, 150, 155), 2: (230, 180, 50), 3: (80, 200, 230), 4: (180, 90, 220)}
STORAGE_KINDS = {"item": (70, 130, 220), "fluid": (60, 190, 200), "chemical": (190, 200, 70)}
STORAGE_SERVERS = [f"{kind}_storage_server_t{tier}" for kind in STORAGE_KINDS for tier in TIER_COLORS]
# Infinite Storage Servers (DESIGN.md §8.2): what they supply shows in the window, a purple stripe below.
INFINITE_SERVERS = {"infinite_water_storage_server": (50, 90, 220), "infinite_cobblestone_storage_server": (125, 125, 125)}
INFINITE_STRIPE = (170, 80, 220)
STATUS_RACKS = ["energy_input_adapter", "load_bank_rack", "storage_rack", "terminal", "machine_rack", "security_rack", "access_point_rack",
                "pattern_rack", "compute_rack", "pattern_terminal"]
ALL_BLOCKS = ["controller", "switch_rack", "ups_rack", "energy_input_adapter", "load_bank_rack", "storage_rack", "terminal", "machine_rack",
              "security_rack", "access_point_rack", "pattern_rack", "compute_rack", "pattern_terminal"]
MODULE_TIERS = {1: (180, 180, 190), 2: (230, 190, 60), 3: (90, 220, 230)}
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
    """pixels: 16 rows of 16 (r, g, b) or (r, g, b, a) tuples."""
    raw = b"".join(b"\x00" + b"".join(struct.pack("BBBB", *(p if len(p) == 4 else p + (255,))) for p in row)
                    for row in pixels)

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 16, 16, 8, 6, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(png)


# Bays on rack faces (x, y, width, height in texture pixels); RackFaceRenderer uses the same (Phase 23).
BAYS_2X4 = [(2 + col * 3, 3 + row * 5, 2, 4) for row in range(2) for col in range(4)]
BAYS_3X3 = [(2 + col * 4, 3 + row * 3, 3, 2) for row in range(3) for col in range(3)]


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


def load_bank_front(light):
    px = casing()
    for y in range(3, 13):
        for x in range(2, 14):
            px[y][x] = (18, 20, 24) if (x + y) % 2 else (120, 60, 40)
    for x in range(11, 14):
        px[1][x] = light
    return px


def energy_input_adapter_front(light):
    """A socket with a lightning bolt: energy goes in here."""
    px = casing()
    for y in range(3, 14):
        for x in range(3, 13):
            px[y][x] = (18, 20, 24)
    bolt = [(9, 4), (10, 4), (8, 5), (9, 5), (7, 6), (8, 6), (6, 7), (7, 7), (8, 7), (9, 7), (10, 7),
            (8, 8), (9, 8), (7, 9), (8, 9), (6, 10), (7, 10), (5, 11), (6, 11)]
    for x, y in bolt:
        px[y][x] = (240, 200, 60)
    for x in range(11, 14):
        px[1][x] = light
    return px


def ups_front():
    px = casing()
    for i, x0 in enumerate((2, 6, 10)):
        for y in range(3, 13):
            for x in range(x0, x0 + 3):
                px[y][x] = (18, 20, 24)
        for y in range(7, 12):
            for x in range(x0, x0 + 3):
                px[y][x] = (90, 200, 90)
    return px


def storage_rack_front(light):
    """Eight empty server bays (2 rows of 4); the renderer draws the servers and LEDs (Phase 23)."""
    px = casing()
    for x0, y0, w, h in BAYS_2X4:
        for y in range(y0, y0 + h):
            for x in range(x0, x0 + w):
                px[y][x] = (18, 20, 24)
    for x in range(11, 14):
        px[13][x] = light
    return px

def terminal_front(light):
    px = casing()
    for y in range(2, 11):
        for x in range(2, 14):
            px[y][x] = (14, 30, 40)
    for y in (4, 6, 8):
        for x in range(4, 12, 2):
            px[y][x] = (70, 200, 160)
    for x in range(3, 13):
        px[12][x] = (36, 38, 44)
    for x in range(11, 14):
        px[14][x] = light
    return px


def pattern_rack_front(light):
    """Nine empty pattern slots (3 by 3); the renderer draws the patterns (Phase 23)."""
    px = casing()
    for x0, y0, w, h in BAYS_3X3:
        for y in range(y0, y0 + h):
            for x in range(x0, x0 + w):
                px[y][x] = (18, 20, 24)
    for x in range(11, 14):
        px[13][x] = light
    return px

def compute_rack_front(light):
    """Eight empty module bays: memory on top, co-processors below (Phase 23)."""
    px = casing()
    for x0, y0, w, h in BAYS_2X4:
        for y in range(y0, y0 + h):
            for x in range(x0, x0 + w):
                px[y][x] = (18, 20, 24) if y0 == 3 else (20, 26, 22)
    for x in range(11, 14):
        px[13][x] = light
    return px

def pattern_terminal_front(light):
    px = terminal_front(light)
    for y in (4, 6, 8):
        for x in range(4, 12, 2):
            px[y][x] = (120, 170, 240)
    return px


def pattern_item(encoded):
    px = item_canvas()
    for y in range(2, 14):
        for x in range(3, 13):
            px[y][x] = (40, 44, 52, 255)
    for y in range(3, 13):
        for x in range(4, 12):
            px[y][x] = (70, 90, 120, 255)
    if encoded:
        for y in (5, 7, 9, 11):
            for x in range(5, 11):
                if (x + y) % 3:
                    px[y][x] = (120, 200, 250, 255)
    return px


def module_item(memory, tier_color):
    px = item_canvas()
    for y in range(4, 12):
        for x in range(1, 15):
            px[y][x] = (20, 90, 40, 255) if memory else (30, 34, 40, 255)
    if memory:
        for x in range(2, 14, 3):
            for y in range(5, 9):
                px[y][x] = (30, 30, 30, 255)
                px[y][x + 1] = (30, 30, 30, 255)
    else:
        for y in range(5, 11):
            for x in range(5, 11):
                px[y][x] = (90, 94, 104, 255)
    for x in range(2, 14):
        px[11][x] = tier_color + (255,)
    return px


def machine_rack_front(light):
    """One empty server bay; the renderer draws the machine and its status LEDs (Phase 23)."""
    px = casing()
    for y in range(3, 11):
        for x in range(3, 13):
            px[y][x] = (30, 30, 34)
    for x in range(3, 9):
        px[13][x] = (30, 30, 34)
    for x in range(11, 14):
        px[13][x] = light
    return px

def interface_adapter_side():
    """Edges and back of the adapter plate: plain casing with a teal stripe."""
    px = casing()
    for x in range(16):
        px[7][x] = (60, 180, 170)
        px[8][x] = (60, 180, 170)
    return px


def interface_adapter_front():
    """The side against the faced block: a port the exports come out of."""
    px = casing()
    for y in range(2, 14):
        for x in range(2, 14):
            px[y][x] = (60, 180, 170) if y in (2, 13) or x in (2, 13) else (18, 20, 24)
    for y in range(6, 10):
        for x in range(6, 10):
            px[y][x] = (60, 180, 170)
    return px


def security_rack_front(light):
    """A padlock."""
    px = casing()
    gold = (220, 180, 60)
    for x in (6, 9):
        for y in range(3, 7):
            px[y][x] = gold
    for x in range(6, 10):
        px[3][x] = gold
    for y in range(7, 12):
        for x in range(4, 12):
            px[y][x] = gold
    px[9][7] = px[9][8] = (40, 30, 10)
    for x in range(11, 14):
        px[13][x] = light
    return px


def access_point_front(light):
    """An antenna with waves."""
    px = casing()
    for y in range(4, 12):
        px[y][7] = (200, 200, 205)
    for i, r in enumerate((2, 4)):
        c = (90, 170, 240)
        px[5 - i][7 - r] = px[5 - i][7 + r] = c
        px[6][7 - r] = px[6][7 + r] = c
    for x in range(11, 14):
        px[13][x] = light
    return px


def team_card_item():
    """Team Access Card (Phase 21): the Access Card in team blue, with three member dots."""
    px = card_item()
    for y in range(4, 12):
        for x in range(2, 14):
            if px[y][x] == (230, 230, 235, 255):
                px[y][x] = (120, 170, 230, 255)
    for x in (3, 5, 7):
        px[9][x] = (245, 245, 250, 255)
    return px


def card_item():
    px = item_canvas()
    for y in range(4, 12):
        for x in range(2, 14):
            px[y][x] = (230, 230, 235, 255)
    for x in range(2, 14):
        px[6][x] = (60, 60, 70, 255)
    for y in range(8, 11):
        for x in range(9, 12):
            px[y][x] = (220, 180, 60, 255)
    return px


def wireless_item():
    px = item_canvas()
    for y in range(4, 15):
        for x in range(4, 12):
            px[y][x] = (40, 42, 48, 255)
    for y in range(5, 10):
        for x in range(5, 11):
            px[y][x] = (14, 60, 70, 255)
    for y in range(1, 4):
        px[y][10] = (200, 200, 205, 255)
    for x in range(5, 11, 2):
        px[12][x] = (90, 170, 240, 255)
    return px


def wireless_slot_icon():
    """Empty Curios slot icon (Phase 20): the Wireless Terminal's outline in the grey of vanilla's empty-slot icons."""
    shape = wireless_item()
    return [[(55, 55, 55, 150) if p[3] else (0, 0, 0, 0) for p in row] for row in shape]


def machine_server_item():
    px = item_canvas()
    for y in range(2, 14):
        for x in range(3, 13):
            px[y][x] = (40, 42, 48, 255)
    for y in range(4, 9):
        for x in range(5, 11):
            px[y][x] = (200, 110, 40, 255)
    for x in range(5, 11, 2):
        px[11][x] = (150, 150, 155, 255)
    return px


def storage_server_item(kind_color, tier_color):
    px = item_canvas()
    for y in range(2, 14):
        for x in range(3, 13):
            px[y][x] = (40, 42, 48, 255)
    for y in range(4, 8):
        for x in range(5, 11):
            px[y][x] = kind_color + (255,)
    for x in range(5, 11):
        px[10][x] = tier_color + (255,)
        px[11][x] = tier_color + (255,)
    return px


def item_canvas():
    return [[(0, 0, 0, 0)] * 16 for _ in range(16)]


def battery_item(color):
    px = item_canvas()
    for y in range(3, 14):
        for x in range(4, 12):
            px[y][x] = (40, 42, 48, 255)
    for x in range(6, 10):
        px[2][x] = (150, 150, 150, 255)
    for y in range(5, 12):
        for x in range(5, 11):
            px[y][x] = color + (255,)
    return px


def tool_item():
    px = item_canvas()
    for i in range(3, 13):
        px[i][i] = (170, 172, 180, 255)
        px[i][i + 1 if i < 15 else i] = (120, 122, 130, 255)
    for y, x in ((2, 2), (2, 4), (4, 2), (3, 3), (12, 12), (13, 13), (13, 11), (11, 13)):
        px[y][x] = (230, 140, 40, 255)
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
    lights = {"offline": (90, 92, 98), "online": (70, 210, 110), "no_power": (60, 110, 230),
              "conflict": (225, 60, 60), "too_large": (235, 155, 40)}
    for status, light in lights.items():
        write_png(tex / f"controller_{status}.png", controller_texture(light))
    write_png(tex / "switch_rack_front.png", switch_front())
    write_png(tex / "switch_rack_side.png", switch_side())
    write_png(tex / "switch_rack_top.png", casing())
    write_png(tex / "cable.png", cable_texture())
    for status, light in RACK_LIGHTS.items():
        write_png(tex / f"load_bank_rack_{status}.png", load_bank_front(light))
        write_png(tex / f"energy_input_adapter_{status}.png", energy_input_adapter_front(light))
        write_png(tex / f"storage_rack_{status}.png", storage_rack_front(light))
        write_png(tex / f"terminal_{status}.png", terminal_front(light))
        write_png(tex / f"machine_rack_{status}.png", machine_rack_front(light))
        write_png(tex / f"security_rack_{status}.png", security_rack_front(light))
        write_png(tex / f"access_point_rack_{status}.png", access_point_front(light))
        write_png(tex / f"pattern_rack_{status}.png", pattern_rack_front(light))
        write_png(tex / f"compute_rack_{status}.png", compute_rack_front(light))
        write_png(tex / f"pattern_terminal_{status}.png", pattern_terminal_front(light))
    write_png(tex / "interface_adapter_front.png", interface_adapter_front())
    write_png(tex / "interface_adapter_side.png", interface_adapter_side())
    write_png(tex / "ups_rack_front.png", ups_front())
    write_png(tex / "rack_led.png", [[(255, 255, 255)] * 16 for _ in range(16)])  # tinted by the face renderer
    write_json(RES / "assets" / "minecraft" / "atlases" / "blocks.json",
               {"sources": [{"type": "single", "resource": f"{NS}:block/rack_led"}]})
    item_tex = ASSETS / "textures" / "item"
    for tier, color in BATTERY_COLORS.items():
        write_png(item_tex / f"battery_module_t{tier}.png", battery_item(color))
    write_png(item_tex / "network_tool.png", tool_item())
    write_png(item_tex / "machine_server.png", machine_server_item())
    write_png(item_tex / "access_card.png", card_item())
    write_png(item_tex / "team_access_card.png", team_card_item())
    write_png(item_tex / "wireless_terminal.png", wireless_item())
    write_png(ASSETS / "textures" / "slot" / "wireless_terminal.png", wireless_slot_icon())  # Curios slot icon
    write_png(item_tex / "blank_pattern.png", pattern_item(False))
    write_png(item_tex / "encoded_pattern.png", pattern_item(True))
    for tier, color in MODULE_TIERS.items():
        write_png(item_tex / f"memory_module_t{tier}.png", module_item(True, color))
        write_png(item_tex / f"coprocessor_t{tier}.png", module_item(False, color))
    for kind, kind_color in STORAGE_KINDS.items():
        for tier, tier_color in TIER_COLORS.items():
            write_png(item_tex / f"{kind}_storage_server_t{tier}.png", storage_server_item(kind_color, tier_color))
    for name, color in INFINITE_SERVERS.items():
        write_png(item_tex / f"{name}.png", storage_server_item(color, INFINITE_STRIPE))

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

    # Racks with a status: one model per status (the sides show the status light).
    for rack in STATUS_RACKS:
        for status in RACK_STATUSES:
            write_json(models / "block" / f"{rack}_{status}.json", {
                "parent": "minecraft:block/cube_column",
                "textures": {"side": f"{NS}:block/{rack}_{status}", "end": f"{NS}:block/switch_rack_top"}})
        write_json(ASSETS / "blockstates" / f"{rack}.json",
                   {"variants": {f"status={s}": {"model": f"{NS}:block/{rack}_{s}"} for s in RACK_STATUSES}})
        write_json(models / "item" / f"{rack}.json", {"parent": f"{NS}:block/{rack}_online"})

    # UPS Rack.
    write_json(models / "block" / "ups_rack.json", {
        "parent": "minecraft:block/cube_column",
        "textures": {"side": f"{NS}:block/ups_rack_front", "end": f"{NS}:block/switch_rack_top"}})
    write_json(ASSETS / "blockstates" / "ups_rack.json", {"variants": {"": {"model": f"{NS}:block/ups_rack"}}})
    write_json(models / "item" / "ups_rack.json", {"parent": f"{NS}:block/ups_rack"})

    # Plain items.
    for name in [f"battery_module_t{t}" for t in BATTERY_COLORS] + ["network_tool", "machine_server", "access_card", "team_access_card", "wireless_terminal",
                                                                 "blank_pattern", "encoded_pattern"] \
            + [f"memory_module_t{t}" for t in MODULE_TIERS] + [f"coprocessor_t{t}" for t in MODULE_TIERS] + STORAGE_SERVERS \
            + list(INFINITE_SERVERS):
        write_json(models / "item" / f"{name}.json",
                   {"parent": "minecraft:item/generated", "textures": {"layer0": f"{NS}:item/{name}"}})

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
    # Interface Adapter: a plate flat on the north side of the cable, on a stem to the core (CableBlock shapes).
    adapter_textures = {"particle": f"{NS}:block/interface_adapter_side", "front": f"{NS}:block/interface_adapter_front",
                        "side": f"{NS}:block/interface_adapter_side"}

    def box(frm, to, front_face):
        faces = {}
        for d in ("north", "south", "east", "west", "up", "down"):
            faces[d] = {"texture": "#front" if d == front_face else "#side"}
        if front_face:
            faces[front_face]["cullface"] = front_face
        return {"from": frm, "to": to, "faces": faces}

    write_json(models / "block" / "interface_adapter.json", {"textures": adapter_textures, "elements": [
        box([2, 2, 0], [14, 14, 3], "north"), box([5, 5, 3], [11, 11, 6], None)]})
    write_json(models / "item" / "interface_adapter.json", {
        "parent": f"{NS}:block/interface_adapter",
        "display": {"gui": {"rotation": [30, 225, 0], "translation": [0, 0, 0], "scale": [0.9, 0.9, 0.9]},
                    "fixed": {"rotation": [0, 180, 0], "scale": [0.8, 0.8, 0.8]},
                    "ground": {"translation": [0, 3, 0], "scale": [0.5, 0.5, 0.5]},
                    "thirdperson_righthand": {"rotation": [75, 45, 0], "translation": [0, 2.5, 0], "scale": [0.5, 0.5, 0.5]},
                    "firstperson_righthand": {"rotation": [0, 45, 0], "scale": [0.6, 0.6, 0.6]}}})
    # Cable sides: "true" = an arm (CableSide.CABLE keeps the old boolean name), "adapter" = an Interface Adapter.
    multipart = [{"apply": {"model": f"{NS}:block/cable_core"}}]
    for side, rot in DIRECTIONS.items():
        multipart.append({"when": {side: "true"}, "apply": {"model": f"{NS}:block/cable_arm", "uvlock": False} | rot})
        multipart.append({"when": {side: "adapter"}, "apply": {"model": f"{NS}:block/interface_adapter", "uvlock": False} | rot})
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
        "block.rackmount.ups_rack": "UPS Rack",
        "block.rackmount.load_bank_rack": "Load Bank Rack (Creative)",
        "item.rackmount.battery_module_t1": "Battery Module T1",
        "item.rackmount.battery_module_t2": "Battery Module T2",
        "item.rackmount.battery_module_t3": "Battery Module T3",
        "item.rackmount.network_tool": "Network Tool",
        "block.rackmount.storage_rack": "Storage Rack",
        "block.rackmount.terminal": "Terminal",
        "tooltip.rackmount.item_storage": "%s items, %s types",
        "tooltip.rackmount.infinite_storage": "Supplies without end; takes nothing in",
        "item.rackmount.infinite_water_storage_server": "Infinite Water Storage Server",
        "item.rackmount.infinite_cobblestone_storage_server": "Infinite Cobblestone Storage Server",
        "tooltip.rackmount.fluid_storage": "%s buckets, %s fluids",
        "tooltip.rackmount.chemical_storage": "%s buckets, %s chemicals",
        "tooltip.rackmount.needs_mekanism": "Needs Mekanism",
        "tooltip.rackmount.storage_id": "ID %s",
        "tooltip.rackmount.storage_new": "New: gets its ID in a Storage Rack",
        "message.rackmount.terminal.not_connected": "This Terminal is not part of a running network.",
        "gui.rackmount.storage_priority": "Storage priority",
        "gui.rackmount.slot.empty": "Empty",
        "gui.rackmount.slot.offline": "Not in a running network",
        "gui.rackmount.slot.mounted": "Connected",
        "gui.rackmount.slot.waiting": "Connecting...",
        "gui.rackmount.slot.conflict": "ID conflict: another rack has this server's ID",
        "gui.rackmount.terminal.items": "Items",
        "gui.rackmount.terminal.fluids": "Fluids",
        "gui.rackmount.terminal.chemicals": "Chemicals",
        "gui.rackmount.terminal.search": "Search (@mod)",
        "gui.rackmount.terminal.sort.count": "By count",
        "gui.rackmount.terminal.sort.name": "By name",
        "gui.rackmount.terminal.item_types": "types",
        "gui.rackmount.terminal.fluid_types": "fluids",
        "gui.rackmount.terminal.chemical_types": "chemicals",
        "gui.rackmount.terminal.stored": "Stored: %s",
        "gui.rackmount.terminal.stored_mb": "Stored: %s mB",
        "tooltip.rackmount.battery_module": "Adds %s FE to the network pool in a UPS Rack",
        "message.rackmount.on": "on",
        "message.rackmount.off": "off",
        "message.rackmount.rack.settings": "Priority %s, Critical %s",
        "message.rackmount.rack.info": "%s: %s. Priority %s, Critical %s, %s FE/t, %s ports",
        "message.rackmount.switch.critical": "Switch Racks are always critical.",
        "message.rackmount.tool.no_settings": "Nothing to configure here.",
        "message.rackmount.ups.info": "UPS Rack: %s of %s modules, +%s FE capacity",
        "message.rackmount.ups.full": "This UPS Rack is full.",
        "message.rackmount.controller.power": "Power: %s, %s of %s FE stored, using %s FE/t",
        "message.rackmount.controller.not_running": "This network is not running.",
        "message.rackmount.controller.building": "This network is still being built.",
        "message.rackmount.controller.status": "Network %s: %s blocks (%s cables, %s Switch Racks)",
        "message.rackmount.controller.ports": "Ports: %s of %s used",
        "message.rackmount.controller.switches_ignored": "%s Switch Racks are over the limit and add no ports.",
        "status.rackmount.offline": "offline",
        "status.rackmount.online": "online",
        "status.rackmount.conflict": "in conflict (more than one Controller)",
        "status.rackmount.too_large": "too large",
        "status.rackmount.no_power": "no power",
        "status.rackmount.no_port": "no free port",
        # Phase 6: Machine Racks, servers, groups.
        "block.rackmount.machine_rack": "Machine Rack",
        "item.rackmount.machine_server": "Machine Server",
        "item.rackmount.machine_server.typed": "%s Server",
        "tooltip.rackmount.machine_server.no_type": "No machine type",
        "tooltip.rackmount.machine_server.unknown": "Unknown type: %s",
        "tooltip.rackmount.machine_server.tier": "Tier %s",
        "tooltip.rackmount.machine_server.energy": "%s FE/t running, %s FE/t idle",
        "tooltip.rackmount.tool.mode": "Mode: %s",
        "tooltip.rackmount.tool.mode.settings": "Rack settings",
        "tooltip.rackmount.tool.mode.link": "Link Machine Racks",
        "tooltip.rackmount.tool.switch": "Sneak-right-click the air to switch mode",
        "message.rackmount.tool.mode.settings": "Network Tool: rack settings",
        "message.rackmount.tool.mode.link": "Network Tool: link Machine Racks",
        "message.rackmount.tool.link.not_machine": "Only Machine Racks can be linked.",
        "message.rackmount.tool.link.picked": "Picked Machine Rack at %s %s %s; right-click another to link",
        "message.rackmount.tool.link.cleared": "Pick dropped.",
        "message.rackmount.tool.link.linked": "Linked %s %s %s to %s %s %s",
        "message.rackmount.tool.link.removed": "Machine Rack taken out of its group.",
        "message.rackmount.group.not_member": "That Machine Rack is not part of this network.",
        "message.rackmount.group.self_edge": "A Machine Rack cannot feed itself.",
        "message.rackmount.group.in_other_group": "That Machine Rack is already in another group.",
        "message.rackmount.group.gone": "That group no longer exists.",
        "message.rackmount.group.missing_member": "A member is no longer a Machine Rack of this network.",
        "message.rackmount.group.problem.too_large": "Too many members (at most %s).",
        "message.rackmount.group.problem.mixed_types": "Parallel groups need one server type (or a machine and its factories).",
        "message.rackmount.group.problem.cycle": "A Chain may not loop back.",
        "message.rackmount.group.problem.edge_outside_group": "An edge leads outside the group.",
        "message.rackmount.group.problem.self_edge": "A Machine Rack cannot feed itself.",
        "message.rackmount.group.problem.duplicate_member": "A member is listed twice.",
        "gui.rackmount.machine.output": "Output",
        "gui.rackmount.machine.group": "Group %s",
        "gui.rackmount.machine.auto_sleep": "Auto",
        "gui.rackmount.machine.always_ready": "Ready",
        "gui.rackmount.machine.sleep.tooltip": "Auto: sleeps when idle and draws less. Ready: never sleeps, starts at once.",
        "gui.rackmount.machine.status.running": "Running",
        "gui.rackmount.machine.status.idle": "Idle",
        "gui.rackmount.machine.status.sleeping": "Sleeping",
        "gui.rackmount.machine.status.waking": "Waking",
        "gui.rackmount.machine.status.no_power": "No power",
        "gui.rackmount.machine.status.offline": "Offline",
        "gui.rackmount.machine.status.no_server": "No server",
        "gui.rackmount.machine.status.unknown_type": "Unknown type",
        "gui.rackmount.machine.status.no_recipe": "No recipe",
        "gui.rackmount.machine.status.output_full": "Output full",
        "gui.rackmount.machine.status.bad_group": "Group invalid",
        "gui.rackmount.controller.summary": "%s blocks, %s of %s ports",
        "gui.rackmount.controller.power": "%s / %s FE, using %s FE/t",
        "gui.rackmount.controller.input": "Taking in %s FE/t",
        "gui.rackmount.controller.loading": "Loading...",
        "gui.rackmount.controller.new_parallel": "+ Par.",
        "gui.rackmount.controller.new_chain": "+ Chain",
        "gui.rackmount.controller.name": "Group name",
        "gui.rackmount.controller.rename": "Rename",
        "gui.rackmount.controller.parallel": "Parallel",
        "gui.rackmount.controller.chain": "Chain",
        "gui.rackmount.controller.delete": "Delete",
        "gui.rackmount.controller.ungrouped": "Not in a group:",
        # Phase 7: Interface Adapter (was the Interface Rack).
        "item.rackmount.interface_adapter": "Interface Adapter",
        "gui.rackmount.interface.import": "Import",
        "gui.rackmount.interface.export": "Export (click with an item)",
        "gui.rackmount.interface.fluid_buffer": "%s mB %s",
        "gui.rackmount.interface.keep": "Keep",
        "gui.rackmount.interface.push_all": "Push all",
        "gui.rackmount.interface.item": "Item",
        "gui.rackmount.interface.fluid": "Fluid",
        "gui.rackmount.interface.chemical": "Chemical",
        "gui.rackmount.interface.amount": "Amount",
        # Phase 8: security and wireless.
        "block.rackmount.security_rack": "Security Rack",
        "block.rackmount.access_point_rack": "Access Point Rack",
        "block.rackmount.energy_input_adapter": "Energy Input Adapter",
        "item.rackmount.access_card": "Blank Access Card",
        "item.rackmount.access_card.bound": "Bound Access Card",
        "item.rackmount.wireless_terminal": "Wireless Terminal",
        "tooltip.rackmount.card.blank": "Right-click to bind it to yourself",
        "tooltip.rackmount.card.holder": "Bound to %s",
        "tooltip.rackmount.card.none": "No permissions",
        "message.rackmount.card.bound": "Access Card bound to you: give it to the Security Rack's owner.",
        "item.rackmount.team_access_card": "Blank Team Access Card",
        "item.rackmount.team_access_card.bound": "Team Access Card",
        "tooltip.rackmount.team_card.blank": "Right-click to bind it to your team",
        "tooltip.rackmount.team_card.team": "Team: %s",
        "tooltip.rackmount.team_card.mod.ftbteams": "FTB Teams party",
        "tooltip.rackmount.team_card.mod.openpartiesandclaims": "Open Parties and Claims party",
        "message.rackmount.team_card.bound": "Team Access Card bound to %s: give it to the Security Rack's owner.",
        "message.rackmount.team_card.no_team": "Join a party first (FTB Teams or Open Parties and Claims)",
        "message.rackmount.team_card.no_team_mod": "Team Access Cards need FTB Teams or Open Parties and Claims",
        "message.rackmount.card.cleared": "The Access Card is blank again.",
        "permission.rackmount.view": "View",
        "permission.rackmount.insert": "Insert",
        "permission.rackmount.extract": "Extract",
        "permission.rackmount.craft": "Craft",
        "permission.rackmount.configure": "Configure",
        "permission.rackmount.build": "Build",
        "permission.rackmount.view.short": "View",
        "permission.rackmount.insert.short": "Ins",
        "permission.rackmount.extract.short": "Ext",
        "permission.rackmount.craft.short": "Crft",
        "permission.rackmount.configure.short": "Conf",
        "permission.rackmount.build.short": "Build",
        "message.rackmount.security.denied": "You need the %s permission on this network.",
        "message.rackmount.security.unauthorized_build": "You lack the Build permission: this block stays disconnected.",
        "message.rackmount.security.owner_only": "Only the owner (%s) can change this Security Rack.",
        "gui.rackmount.security.owner": "Owner: %s",
        "gui.rackmount.security.select": "Right-click a card to edit it",
        "message.rackmount.wireless.linked": "Wireless Terminal linked to this network.",
        "message.rackmount.wireless.not_linked": "Not linked: sneak-right-click a Controller.",
        "message.rackmount.wireless.not_running": "The linked network is not running.",
        "message.rackmount.wireless.out_of_range": "No Access Point of the linked network in range.",
        "tooltip.rackmount.wireless.unlinked": "Sneak-right-click a Controller to link it",
        "tooltip.rackmount.wireless.linked": "Linked to %s %s %s in %s",
        # Phase 9: autocrafting (DESIGN.md 9).
        "block.rackmount.pattern_rack": "Pattern Rack",
        "block.rackmount.compute_rack": "Compute Rack",
        "block.rackmount.pattern_terminal": "Pattern Terminal",
        "item.rackmount.blank_pattern": "Blank Pattern",
        "item.rackmount.encoded_pattern": "Encoded Pattern",
        "item.rackmount.encoded_pattern.for": "Encoded Pattern: %s",
        "item.rackmount.memory_module_t1": "Memory Module T1",
        "item.rackmount.memory_module_t2": "Memory Module T2",
        "item.rackmount.memory_module_t3": "Memory Module T3",
        "item.rackmount.coprocessor_t1": "Co-processor T1",
        "item.rackmount.coprocessor_t2": "Co-processor T2",
        "item.rackmount.coprocessor_t3": "Co-processor T3",
        "tooltip.rackmount.memory_module": "Job memory: %s items",
        "tooltip.rackmount.coprocessor": "Parallel jobs: %s",
        "tooltip.rackmount.pattern.invalid": "Not a valid pattern",
        "tooltip.rackmount.pattern.crafting": "Crafting (Assembler)",
        "tooltip.rackmount.pattern.processing": "Processing: %s",
        "tooltip.rackmount.pattern.inputs": "Inputs:",
        "tooltip.rackmount.pattern.outputs": "Outputs:",
        "gui.rackmount.pattern_priority": "Priority",
        "gui.rackmount.compute.memory": "Memory",
        "gui.rackmount.compute.coprocessors": "Co-processors",
        "gui.rackmount.compute.jobs": "Jobs: %s / %s",
        "gui.rackmount.compute.memory_per_job": "%s items per job",
        "gui.rackmount.terminal.jobs": "Jobs",
        "gui.rackmount.terminal.job_count": "jobs",
        "gui.rackmount.craft.short": "Craft",
        "gui.rackmount.craft.hint": "Middle-click to craft",
        "gui.rackmount.craft.title": "Craft %s",
        "gui.rackmount.craft.amount": "Amount",
        "gui.rackmount.craft.plan": "Plan",
        "gui.rackmount.craft.start": "Start",
        "gui.rackmount.craft.back": "Back",
        "gui.rackmount.craft.planning": "Planning...",
        "gui.rackmount.craft.take": "take %s",
        "gui.rackmount.craft.make": "craft %s",
        "gui.rackmount.craft.missing": "missing %s",
        "gui.rackmount.craft.missing_machine": "No machine: %s",
        "gui.rackmount.craft.assembler": "Assembler",
        "gui.rackmount.craft.no_compute": "No Compute Rack free for %s items",
        "gui.rackmount.craft.status.ok": "Ready",
        "gui.rackmount.craft.status.missing": "Items or machines missing",
        "gui.rackmount.craft.status.no_pattern": "No pattern makes this",
        "gui.rackmount.craft.status.cycle": "Patterns form a loop",
        "gui.rackmount.craft.status.too_deep": "Too many steps",
        "gui.rackmount.craft.status.too_complex": "Too complex to plan",
        "gui.rackmount.job.none": "No crafting jobs",
        "gui.rackmount.job.status.running": "Running",
        "gui.rackmount.job.status.waiting_machines": "Waiting for machines",
        "gui.rackmount.job.status.waiting_compute": "Waiting for a Compute Rack",
        "gui.rackmount.job.status.stuck": "Stuck",
        "gui.rackmount.job.status.returning": "Returning items",
        "gui.rackmount.machine.status.crafting": "Crafting (job)",
        "gui.rackmount.machine.status.no_chemical": "Needs chemical",
        "gui.rackmount.machine.status.no_fluid": "Needs fluid",
        "gui.rackmount.machine.status.no_tools": "Needs tools",
        "gui.rackmount.machine.fluid": "Fluid in: %s: %s mB",
        "gui.rackmount.machine.fluid_out": "Fluid out: %s: %s mB",
        "gui.rackmount.machine.upgrade": "Upgrade slot: %s (up to %s)",
        "gui.rackmount.machine.sort_on": "Sort",
        "gui.rackmount.machine.sort_off": "Keep",
        "gui.rackmount.machine.sort.tooltip": "Sort: spread inputs evenly over the lanes. Keep: each lane works on what is put in it.",
        # The GuideME guide (Phase 19): GuideME's own guide item shows these for rackmount:guide.
        "item.rackmount.guide": "Rackmount Guide",
        "item.rackmount.guide.tooltip": "Racks, servers, storage and autocrafting",
        "curios.identifier.rackmount_wireless_terminal": "Wireless Terminal",
        "key.categories.rackmount": "Rackmount",
        "key.rackmount.open_wireless": "Open Wireless Terminal",
        "message.rackmount.wireless.none": "No Wireless Terminal worn or carried",
        "upgrade.mekanism.speed": "Speed Upgrade",
        "upgrade.mekanism.energy": "Energy Upgrade",
        "upgrade.mekanism.chemical": "Chemical Upgrade",
        "upgrade.enderio.grinding_ball": "Grinding Ball",
        "upgrade.enderio.capacitor": "Capacitor",
        "upgrade.enderio.axe": "Axe",
        "upgrade.enderio.shears": "Shears",
        "gui.rackmount.machine.tank": "%s: %s mB",
        "gui.rackmount.pattern.crafting": "Crafting",
        "gui.rackmount.pattern.processing": "Processing",
        "gui.rackmount.pattern.clear": "Clear",
        "gui.rackmount.pattern.encode": "Encode",
        "gui.rackmount.pattern.choice": "Next output",
        "gui.rackmount.pattern.no_type": "No machine types",
        "message.rackmount.craft.started": "Crafting %s x %s",
        "message.rackmount.craft.done": "Crafted %s x %s",
        "message.rackmount.craft.cancelled": "Cancelled crafting %s x %s",
        "message.rackmount.craft.no_compute": "No Compute Rack can take a job of %s items",
        "message.rackmount.craft.changed": "Storage changed: the craft could not start",
        "gui.rackmount.interface.mode.tooltip": "Keep: fill the faced inventory up to the amount. Push all: send everything that fits. Right-click a filter to edit it.",
        # Phase 11: recipe viewers, Jade, admin commands, profiler
        "message.rackmount.pattern.no_type": "No server type makes this recipe",
        "gui.rackmount.transfer.no_items": "This recipe has no item inputs",
        "jade.rackmount.network": "Network #%s: %s",
        "jade.rackmount.network.inert": "Not running: %s",
        "jade.rackmount.controller": "%s blocks, ports %s/%s, %s FE/t",
        "jade.rackmount.energy": "Energy %s / %s FE",
        "jade.rackmount.power_rates": "Taking in %s FE/t, wants %s FE/t (average)",
        "power.rackmount.warning.over_capacity": "\u26a0 Wants %s FE/t, more than the pool holds: add UPS Racks",
        "power.rackmount.warning.shortage": "\u26a0 Short of power: %s of %s FE/t",
        "power.rackmount.warning.draining": "\u26a0 Draining %s FE/t, empty in %s",
        "jade.rackmount.rack": "Draws %s FE/t, %s ports",
        "jade.rackmount.machine": "%s (%s%%)",
        "jade.rackmount.machine_type": "Server: %s",
        "jade.rackmount.storage": "Servers mounted: %s / %s",
        "config.jade.plugin_rackmount.network": "Rackmount networks",
        "commands.rackmount.no_network": "No running network has that id (see /rackmount networks)",
        "commands.rackmount.networks.header": "Rackmount networks: %s (%s running), page %s/%s",
        "commands.rackmount.networks.line": "%s %s %s: size %s, ports %s/%s, cost %s FE/t, %s",
        "commands.rackmount.networks.click": "Click for its info command",
        "commands.rackmount.state.online": "online",
        "commands.rackmount.state.no_power": "no power",
        "commands.rackmount.state.no_controller": "no Controller",
        "commands.rackmount.state.conflict": "several Controllers",
        "commands.rackmount.state.too_large": "too large",
        "commands.rackmount.info.blocks": "Blocks: %s cables, %s racks, %s Switch Racks; %s racks without a port",
        "commands.rackmount.info.power": "Energy %s / %s FE, last tick %s FE",
        "commands.rackmount.info.work": "Machine Racks %s, storage servers mounted %s, open Terminals %s, crafting jobs %s, Interface transfers %s",
        "commands.rackmount.info.thread": "Thread %s: main %s ms/t, network %s ms/t (peak %s), dropped ticks %s",
        "commands.rackmount.info.storage": "Storage: items %s servers, %s types, %s; fluids %s servers, %s types, %s mB; chemicals %s servers, %s types, %s mB; open reservations %s",
        "commands.rackmount.restarted": "Restarted network #%s",
        "commands.rackmount.teleported": "Teleported to network #%s (Controller at %s)",
        "commands.rackmount.jobs.header": "Network #%s: %s crafting jobs",
        "commands.rackmount.jobs.line": "%s %s x %s: %s/%s crafts, %s, by %s",
        "commands.rackmount.jobs.none": "No crafting job #%s on that network",
        "commands.rackmount.jobs.cancelled": "Cancelled job #%s on network #%s",
        "commands.rackmount.storage.header": "Storage servers known: %s (%s mounted), page %s/%s",
        "commands.rackmount.storage.line": "%s %s: %s types, %s stored, %s",
        "commands.rackmount.storage.mounted": "mounted in network #%s",
        "commands.rackmount.storage.unmounted": "not mounted",
        "commands.rackmount.storage.entry": "  %s x %s",
        "commands.rackmount.storage.more": "  ... and %s more",
        "commands.rackmount.storage.undecodable": "  %s entries of removed mods are kept unchanged",
        "commands.rackmount.storage.unknown": "No storage data with id %s",
        "commands.rackmount.storage.purge_mounted": "Storage %s is mounted in network #%s: take the server out first",
        "commands.rackmount.storage.purged": "Purged storage %s (%s stored); a server with this id now starts empty",
        "commands.rackmount.profiler.no_client": "The profiler needs Rackmount on your client",
        "gui.rackmount.profiler": "Rackmount profiler",
        "gui.rackmount.profiler.summary": "Main thread %s ms/t (peak %s), %s network threads, %s queued tasks, %s networks",
        "gui.rackmount.profiler.col.id": "Id",
        "gui.rackmount.profiler.col.where": "Controller",
        "gui.rackmount.profiler.col.size": "Size",
        "gui.rackmount.profiler.col.ports": "Ports",
        "gui.rackmount.profiler.col.cost": "FE/t",
        "gui.rackmount.profiler.col.main": "Main ms",
        "gui.rackmount.profiler.col.net": "Net ms",
        "gui.rackmount.profiler.col.dropped": "Dropped",
        "gui.rackmount.profiler.none": "No networks",
        "gui.rackmount.profiler.hint": "ms: mean/peak per tick. Click a column to sort, a network for its info.",
    }
    for c in COLORS:
        lang[f"block.rackmount.{c}_cable"] = f"{title(c)} Network Cable"
    for kind in STORAGE_KINDS:
        for tier in TIER_COLORS:
            lang[f"item.rackmount.{kind}_storage_server_t{tier}"] = f"{title(kind)} Storage Server T{tier}"
    write_json(ASSETS / "lang" / "en_us.json", lang)

    # Loot tables: every block drops itself.
    for name in ALL_BLOCKS + CABLES:
        write_json(DATA / NS / "loot_table" / "blocks" / f"{name}.json", {
            "type": "minecraft:block",
            "pools": [{"rolls": 1, "bonus_rolls": 0,
                       "entries": [{"type": "minecraft:item", "name": f"{NS}:{name}"}],
                       "conditions": [{"condition": "minecraft:survives_explosion"}]}],
            "random_sequence": f"{NS}:blocks/{name}"})

    write_json(DATA / "minecraft" / "tags" / "block" / "mineable" / "pickaxe.json",
               {"replace": False, "values": [f"{NS}:{n}" for n in ALL_BLOCKS + CABLES]})

    # Built-in server types (DESIGN.md 7.2): the vanilla machines. Numbers are balance data, not code.
    server_types = {
        "furnace": ("minecraft:furnace", ["minecraft:smelting"], "cooking", "recipe", 20, 8, 1),
        "blast_furnace": ("minecraft:blast_furnace", ["minecraft:blasting"], "cooking", "recipe", 30, 8, 1),
        "smoker": ("minecraft:smoker", ["minecraft:smoking"], "cooking", "recipe", 15, 8, 1),
        "stonecutter": ("minecraft:stonecutter", ["minecraft:stonecutting"], "stonecutting", 20, 10, 4, 1),
        "smithing_table": ("minecraft:smithing_table", ["minecraft:smithing"], "smithing", 40, 20, 8, 2),
        "assembler": ("minecraft:crafting_table", ["minecraft:crafting"], "crafting", 20, 10, 4, 3),
    }
    for name, (item, types, handler, ticks, energy, idle, tier) in server_types.items():
        write_json(DATA / NS / "rackmount" / "server_type" / f"{name}.json", {
            "machine_item": item, "recipe_types": types, "handler": f"{NS}:{handler}",
            "ticks_per_operation": ticks, "energy_per_tick": energy, "idle_energy_per_tick": idle, "tier": tier})

    write_recipes()

    # Empty 9x5x9 GameTest structure. 3955 = Minecraft 1.21.1 data version.
    structure = DATA / NS / "structure" / "empty.nbt"
    structure.parent.mkdir(parents=True, exist_ok=True)
    structure.write_bytes(empty_structure(9, 5, 9, 3955))
    # 21x4x21 for tests that need room (e.g. 100 separate controllers).
    (DATA / NS / "structure" / "empty_large.nbt").write_bytes(empty_structure(21, 4, 21, 3955))
    # The benchmark's 38x6x10 area (dev only, DESIGN.md §16.3; size in benchmark/Benchmark.java).
    bench = ROOT / "src" / "benchmark" / "resources" / "data" / "rackmount_benchmark" / "structure" / "bench.nbt"
    bench.parent.mkdir(parents=True, exist_ok=True)
    bench.write_bytes(empty_structure(38, 6, 10, 3955))

    print("assets generated under", RES)
    return 0


# ---- crafting recipes (DESIGN.md §13) ------------------------------------------------------------
# Vanilla materials only (common `c:` tags), so everything is craftable without other mods. Each
# tier adds a harder material: T1 iron/copper/redstone, T2 gold/quartz, T3 diamond/amethyst,
# T4 netherite/ender eyes. Storage Servers are never made from a lower tier (their contents live
# in SavedData under the item's UUID, rule 6: an upgrade recipe would lose them).

MATERIALS = {
    "I": {"tag": "c:ingots/iron"}, "U": {"tag": "c:ingots/copper"}, "G": {"tag": "c:ingots/gold"},
    "R": {"tag": "c:dusts/redstone"}, "B": {"tag": "c:storage_blocks/redstone"}, "Q": {"tag": "c:gems/quartz"},
    "D": {"tag": "c:gems/diamond"}, "A": {"tag": "c:gems/amethyst"}, "N": {"tag": "c:ingots/netherite"},
    "E": {"item": "minecraft:ender_eye"}, "W": {"tag": "c:glass_panes/colorless"},
    "C": {"item": f"{NS}:cable"},
}
# Rack frames by tier; X = the rack's own part.
RACK_FRAMES = {1: ["ICI", "IXI", "IRI"], 2: ["ICI", "GXG", "IRI"], 3: ["ICI", "DXD", "IRI"], 4: ["DCD", "IXI", "DND"]}
RACKS = {  # name: (tier, part)
    "machine_rack": (1, {"item": "minecraft:piston"}),
    "storage_rack": (1, {"tag": "c:chests/wooden"}),
    "switch_rack": (2, {"item": "minecraft:comparator"}),
    "ups_rack": (2, {"tag": "c:storage_blocks/redstone"}),
    "security_rack": (2, {"item": "minecraft:observer"}),
    "pattern_rack": (3, {"item": "minecraft:bookshelf"}),
    "compute_rack": (3, {"item": "minecraft:crafter"}),
    "access_point_rack": (4, {"item": "minecraft:ender_eye"}),
    # Takes FE into the pool besides the Controller (§6.2).
    "energy_input_adapter": (2, {"item": "minecraft:lightning_rod"}),
}
# Machine Servers: the real machine (M) in a shell of the type's tier.
SERVER_SHELLS = {1: ["IRI", "IMI", "ICI"], 2: ["GRG", "IMI", "ICI"], 3: ["DRD", "IMI", "ICI"], 4: ["DND", "IMI", "ICI"]}
STORAGE_SHELLS = {1: ["IRI", "RXR", "III"], 2: ["GRG", "RXR", "GQG"], 3: ["DRD", "RXR", "DAD"], 4: ["DED", "RXR", "DND"]}
STORAGE_CORES = {"item": {"tag": "c:chests/wooden"}, "fluid": {"tag": "c:buckets/empty"},
                 "chemical": {"item": "mekanism:basic_chemical_tank"}}


def mod_conditions(mods):
    return [{"type": "neoforge:mod_loaded", "modid": m} for m in mods]


def shaped(pattern, extra, result, count=1, components=None, mods=()):
    keys = {}
    for ch in "".join(pattern):
        if ch != " ":
            keys[ch] = extra[ch] if ch in extra else MATERIALS[ch]
    out = {"id": result, "count": count}
    if components:
        out["components"] = components
    recipe = {}
    if mods:
        recipe["neoforge:conditions"] = mod_conditions(mods)
    recipe.update({"type": "minecraft:crafting_shaped", "category": "misc", "pattern": pattern, "key": keys,
                   "result": out})
    return recipe


def shapeless(ingredients, result, count=1, components=None, mods=(), conditions=None):
    out = {"id": result, "count": count}
    if components:
        out["components"] = components
    recipe = {}
    if mods:
        recipe["neoforge:conditions"] = mod_conditions(mods)
    if conditions:
        recipe["neoforge:conditions"] = conditions
    recipe.update({"type": "minecraft:crafting_shapeless", "category": "misc", "ingredients": ingredients,
                   "result": out})
    return recipe


def write_recipes():
    folder = DATA / NS / "recipe"
    if folder.exists():  # regenerate from scratch: renamed recipes must not linger
        for old in sorted(folder.rglob("*.json")):
            old.unlink()
    recipes = {
        # Controller costs more than a few real machines (§13), so players build real machines first.
        "controller": shaped(["IGI", "BDB", "IGI"], {}, f"{NS}:controller"),
        "cable": shaped(["UUU", "RRR", "UUU"], {}, f"{NS}:cable", 8),
        "terminal": shaped(["IWI", "RCR", "III"], {}, f"{NS}:terminal"),
        "pattern_terminal": shapeless([{"item": f"{NS}:terminal"}, {"item": "minecraft:crafting_table"},
                                       MATERIALS["D"]], f"{NS}:pattern_terminal"),
        "wireless_terminal": shaped(["IEI", "ITI", "IDI"], {"T": {"item": f"{NS}:terminal"}}, f"{NS}:wireless_terminal"),
        # The in-game guide is GuideME's guide item for rackmount:guide (Phase 19), only with GuideME.
        "guide": shapeless([{"item": "minecraft:book"}, {"item": f"{NS}:cable"}], "guideme:guide",
                           components={"guideme:guide_id": f"{NS}:guide"}, mods=["guideme"]),
        "network_tool": shaped(["I I", " R ", " I "], {}, f"{NS}:network_tool"),
        "access_card": shapeless([{"item": "minecraft:paper"}, MATERIALS["G"], MATERIALS["R"]], f"{NS}:access_card"),
        # Phase 21: only with a team mod (either one).
        "team_access_card": shapeless([{"item": f"{NS}:access_card"}, {"tag": "c:gems/lapis"}, {"tag": "c:ingots/gold"}],
                                      f"{NS}:team_access_card", conditions=[{"type": "neoforge:or", "values": mod_conditions(["ftbteams", "openpartiesandclaims"])}]),
        "blank_pattern": shaped(["WRW", "WQW", "III"], {}, f"{NS}:blank_pattern", 2),
        # Cables: 8 of any color + a dye recolor them; + a water bucket washes the color out.
        "cable_uncolored": shaped(["CCC", "CXC", "CCC"], {"C": {"tag": f"{NS}:cables"}, "X": {"item": "minecraft:water_bucket"}},
                                  f"{NS}:cable", 8),
    }
    for color in COLORS:
        recipes[f"{color}_cable"] = shaped(["CCC", "CXC", "CCC"], {"C": {"tag": f"{NS}:cables"}, "X": {"tag": f"c:dyes/{color}"}},
                                           f"{NS}:{color}_cable", 8)
    for name, (tier, part) in RACKS.items():
        recipes[name] = shaped(RACK_FRAMES[tier], {"X": part}, f"{NS}:{name}")
    # Interface Adapter: a hopper on a plate, wired to a cable (the old Interface Rack's tier-2 parts).
    recipes["interface_adapter"] = shaped([" C ", "GHG", "IRI"], {"H": {"item": "minecraft:hopper"}}, f"{NS}:interface_adapter")
    # Battery, Memory and Co-processor modules: each tier is made from the one below (they hold no data).
    battery_parts = [{"tag": "c:storage_blocks/redstone"}, {"item": f"{NS}:battery_module_t1"}, {"item": f"{NS}:battery_module_t2"}]
    for tier, shell in {1: ["URU", "RXR", "URU"], 2: ["GRG", "RXR", "GRG"], 3: ["DRD", "RXR", "DRD"]}.items():
        recipes[f"battery_module_t{tier}"] = shaped(shell, {"X": battery_parts[tier - 1]}, f"{NS}:battery_module_t{tier}")
    memory_parts = [{"tag": "c:storage_blocks/redstone"}, {"item": f"{NS}:memory_module_t1"}, {"item": f"{NS}:memory_module_t2"}]
    for tier, shell in {1: ["RQR", "QXQ", "RQR"], 2: ["RGR", "GXG", "RGR"], 3: ["RDR", "DXD", "RDR"]}.items():
        recipes[f"memory_module_t{tier}"] = shaped(shell, {"X": memory_parts[tier - 1]}, f"{NS}:memory_module_t{tier}")
    coprocessor_parts = [{"item": "minecraft:comparator"}, {"item": f"{NS}:coprocessor_t1"}, {"item": f"{NS}:coprocessor_t2"}]
    for tier, shell in {1: ["RGR", "GXG", "RGR"], 2: ["RDR", "DXD", "RDR"], 3: ["RDR", "AXA", "RNR"]}.items():
        recipes[f"coprocessor_t{tier}"] = shaped(shell, {"X": coprocessor_parts[tier - 1]}, f"{NS}:coprocessor_t{tier}")
    # Storage Servers: T1 from the kind's core; each tier above from the one below, keeping its ID and
    # contents (DESIGN.md 8.2), so players upgrade servers in place.
    for kind, core in STORAGE_CORES.items():
        mods = ["mekanism"] if kind == "chemical" else []
        for tier, shell in STORAGE_SHELLS.items():
            name = f"{kind}_storage_server_t{tier}"
            centre = core if tier == 1 else {"item": f"{NS}:{kind}_storage_server_t{tier - 1}"}
            recipes[name] = shaped(shell, {"X": centre}, f"{NS}:{name}", mods=mods)
            if tier > 1:
                recipes[name]["type"] = f"{NS}:storage_server_upgrade"
    water = {"item": "minecraft:water_bucket"}
    recipes["infinite_water_storage_server"] = shaped(["GHG", "HXH", "GQG"], {"H": water, "X": STORAGE_CORES["fluid"]},
                                                      f"{NS}:infinite_water_storage_server")
    recipes["infinite_cobblestone_storage_server"] = shaped(
        ["GHG", "KXK", "GLG"], {"H": water, "L": {"item": "minecraft:lava_bucket"}, "K": {"tag": "c:cobblestones/normal"},
                                "X": STORAGE_CORES["item"]}, f"{NS}:infinite_cobblestone_storage_server")
    # One Machine Server recipe per built-in server type, from its JSON (machine item, tier, mods).
    types = DATA / NS / "rackmount" / "server_type"
    for path in sorted(types.glob("*.json")):
        t = json.loads(path.read_text(encoding="utf-8"))
        recipes[f"machine_server/{path.stem}"] = shaped(
            SERVER_SHELLS[t["tier"]], {"M": {"item": t["machine_item"]}}, f"{NS}:machine_server",
            components={f"{NS}:server_type": f"{NS}:{path.stem}"}, mods=t.get("required_mods", []))
    for name, recipe in recipes.items():
        write_json(folder / f"{name}.json", recipe)
    write_json(DATA / NS / "tags" / "item" / "cables.json", {"replace": False, "values": [f"{NS}:{c}" for c in CABLES]})


if __name__ == "__main__":
    sys.exit(main())
