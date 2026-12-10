"""Builds the Frontier resource pack: 16x16 pixel textures + item models + item definitions."""
import json, os, math, shutil, hashlib, zipfile
from PIL import Image

HERE = os.path.dirname(os.path.abspath(__file__))

OUT = os.path.join(HERE, '..', 'Frontier-pack')
shutil.rmtree(OUT, ignore_errors=True)
A = OUT + '/assets/frontier'
for d in ['items', 'models/item', 'textures/item']:
    os.makedirs(f'{A}/{d}', exist_ok=True)

def hexc(h, a=255):
    h = h.lstrip('#'); return (int(h[0:2],16), int(h[2:4],16), int(h[4:6],16), a)

def img():
    return Image.new('RGBA', (16, 16), (0, 0, 0, 0))

def save(im, name):
    im.save(f'{A}/textures/item/{name}.png')

def put(im, pts, c):
    for x, y in pts:
        if 0 <= x < 16 and 0 <= y < 16:
            im.putpixel((x, y), c)

def rect(im, x0, y0, x1, y1, c):
    for x in range(x0, x1 + 1):
        for y in range(y0, y1 + 1):
            im.putpixel((x, y), c)

def flat(name):
    with open(f'{A}/models/item/{name}.json', 'w') as f:
        json.dump({"parent": "minecraft:item/generated", "textures": {"layer0": f"frontier:item/{name}"}}, f, indent=1)
    with open(f'{A}/items/{name}.json', 'w') as f:
        json.dump({"model": {"type": "minecraft:model", "model": f"frontier:item/{name}"}}, f, indent=1)

# ---------------- coins: a small stack of gold coins
def coins():
    im = img(); dark = hexc('8a5a00'); mid = hexc('e0a800'); hi = hexc('ffe066'); white = hexc('fff6c2')
    def coin(cx, cy):
        for x in range(cx-3, cx+4):
            for y in range(cy-2, cy+3):
                dx, dy = (x-cx)/3.5, (y-cy)/2.5
                if dx*dx + dy*dy <= 1.0:
                    im.putpixel((x, y), mid)
        for x in range(cx-3, cx+4):
            for y in range(cy-2, cy+4):
                dx, dy = (x-cx)/3.5, (y-cy-0.6)/2.6
                if 0.75 < dx*dx + dy*dy <= 1.25 and y >= cy:
                    im.putpixel((x, y), dark)
        put(im, [(cx-1, cy-1), (cx, cy-1)], hi); put(im, [(cx-2, cy-1)], white)
    coin(5, 11); coin(10, 12); coin(8, 8); coin(7, 4)
    save(im, 'coins'); flat('coins')

# ---------------- tomes: book with colored cover, gem by rarity
def tome(name, cover, edge, gem):
    im = img(); c, e, g = hexc(cover), hexc(edge), hexc(gem)
    paper = hexc('f1e7cf'); paper2 = hexc('cdbf9f'); outline = hexc('1e1420')
    rect(im, 3, 2, 13, 14, outline)
    rect(im, 4, 3, 12, 13, c)
    rect(im, 4, 3, 5, 13, e)                 # spine
    rect(im, 12, 4, 13, 13, paper)           # pages on the side
    put(im, [(12, 6), (12, 9), (12, 12)], paper2)
    rect(im, 7, 5, 10, 6, e); rect(im, 7, 10, 10, 11, e)   # cover bands
    rect(im, 8, 7, 9, 9, g)                  # gem
    put(im, [(8, 7)], hexc('ffffff'))
    save(im, name); flat(name)

# ---------------- magic tome: dark book with glowing rune
def magic():
    im = img(); outline = hexc('120818'); c = hexc('3b1260'); e = hexc('6a2aa0'); glow = hexc('d07bff'); hot = hexc('ffe0ff')
    rect(im, 3, 2, 13, 14, outline); rect(im, 4, 3, 12, 13, c); rect(im, 4, 3, 5, 13, e)
    put(im, [(8, 5), (9, 5), (10, 6), (10, 7), (9, 8), (8, 8), (7, 9), (7, 10), (8, 11), (9, 11), (10, 11)], glow)
    put(im, [(8, 5), (9, 11)], hot)
    put(im, [(12, 3), (13, 2), (2, 14), (1, 15)], glow)
    save(im, 'magic_tome'); flat('magic_tome')

# ---------------- spirit core: glowing orb
def core():
    im = img(); cx = cy = 7.5
    for x in range(16):
        for y in range(16):
            d = math.hypot(x - cx, y - cy)
            if d <= 6.5:
                t = d / 6.5
                r = int(255 * (1 - t) + 120 * t); gch = int(220 * (1 - t) + 40 * t); b = 255
                im.putpixel((x, y), (r, gch, b, 255))
            elif d <= 7.5:
                im.putpixel((x, y), hexc('3a0d5e'))
    put(im, [(5, 5), (6, 5), (5, 6)], hexc('ffffff'))
    save(im, 'spirit_core'); flat('spirit_core')

# ---------------- spirit shard: cyan crystal
def shard():
    im = img(); o = hexc('0b3440'); m = hexc('3fd6e8'); l = hexc('aaf6ff'); d = hexc('1d8ea0')
    pts = [(8, 1), (7, 2), (9, 2), (6, 3), (10, 3)]
    for y in range(1, 15):
        w = min(y, 15 - y, 4) // 1
        for x in range(8 - w, 8 + w + 1):
            if 0 <= x < 16:
                im.putpixel((x, y), m)
        put(im, [(8 - w - 1, y), (8 + w + 1, y)], o)
    for y in range(3, 12):
        put(im, [(7, y)], l)
        put(im, [(9, y)], d)
    put(im, [(8, 0), (8, 15)], o)
    save(im, 'spirit_shard'); flat('spirit_shard')

# ---------------- spirit forge (item icon): anvil with spirit flames
def forge():
    im = img(); o = hexc('1a1a22'); m = hexc('4a4a58'); l = hexc('7a7a8c'); f = hexc('5ad2ff'); f2 = hexc('b9f2ff')
    rect(im, 2, 6, 13, 8, m); rect(im, 2, 6, 13, 6, l)   # top
    rect(im, 6, 9, 9, 11, m)                               # neck
    rect(im, 4, 12, 11, 13, m); rect(im, 4, 13, 11, 13, o)  # base
    put(im, [(1, 7), (14, 7)], o)
    put(im, [(5, 4), (7, 3), (8, 2), (10, 4), (7, 5), (8, 4), (9, 5)], f)
    put(im, [(8, 3), (7, 4)], f2)
    save(im, 'spirit_forge'); flat('spirit_forge')

# ---------------- crowns: 3D models worn by bosses
CROWNS = {
    'earth': ('6b4a2b', 'a3c94a', '3e2a16'),
    'fire': ('d4a017', 'ff4a1c', '7a5600'),
    'water': ('c9d6e0', '2fa6ff', '6e7f8c'),
    'air': ('f0f0f0', 'ffd84a', '9a9a9a'),
    'spirit': ('3a2a48', '9b5cff', '1c1226'),
    'sovereign': ('1a0f24', 'ff3bd4', '000000'),
}

def crown(theme):
    band, gem, dark = (hexc(c) for c in CROWNS[theme])
    name = f'crown_{theme}'
    im = img()
    rect(im, 0, 0, 15, 15, band)
    rect(im, 0, 12, 15, 15, dark)       # shadow strip
    rect(im, 0, 0, 15, 1, hexc('ffffff', 255) if theme not in ('spirit', 'sovereign') else hexc('5a4a6a'))
    rect(im, 0, 4, 3, 7, gem)           # gem area (uv 0..4)
    put(im, [(0, 4)], hexc('ffffff'))
    save(im, name)
    tex = f'frontier:item/{name}'
    def box(f, t, uv=(4, 2, 16, 12)):
        faces = {k: {"uv": list(uv), "texture": "#t"} for k in ['north', 'south', 'east', 'west', 'up', 'down']}
        return {"from": f, "to": t, "faces": faces}
    els = [
        box([1, 14, 1], [15, 17, 2]), box([1, 14, 14], [15, 17, 15]),
        box([1, 14, 2], [2, 17, 14]), box([14, 14, 2], [15, 17, 14]),
    ]
    spikes_x = [(2, 4), (7, 9), (12, 14)]
    for x0, x1 in spikes_x:
        els.append(box([x0, 17, 1], [x1, 20 if x0 != 7 else 21, 2]))
        els.append(box([x0, 17, 14], [x1, 20 if x0 != 7 else 21, 15]))
    els.append(box([1, 17, 7], [2, 20, 9])); els.append(box([14, 17, 7], [15, 20, 9]))
    gem_uv = (0, 4, 4, 8)
    els.append(box([7, 15, 0.5], [9, 16.5, 1], gem_uv))
    els.append(box([7, 15, 15], [9, 16.5, 15.5], gem_uv))
    if theme == 'sovereign':  # taller, horned
        els.append(box([3, 17, 7], [4, 24, 9])); els.append(box([12, 17, 7], [13, 24, 9]))
    model = {"textures": {"t": tex, "particle": tex}, "elements": els,
             "display": {"gui": {"rotation": [30, 225, 0], "translation": [0, -6, 0], "scale": [0.8, 0.8, 0.8]},
                         "ground": {"translation": [0, -2, 0], "scale": [0.5, 0.5, 0.5]}}}
    with open(f'{A}/models/item/{name}.json', 'w') as f:
        json.dump(model, f, indent=1)
    with open(f'{A}/items/{name}.json', 'w') as f:
        json.dump({"model": {"type": "minecraft:model", "model": f"frontier:item/{name}"}}, f, indent=1)

coins()
tome('tome_common', 'b8b8b8', '6f6f6f', 'e6e6e6')
tome('tome_rare', '2a5fd6', '163a8a', '7fd0ff')
tome('tome_epic', '7a2ad6', '45157f', 'ff7af4')
tome('tome_legendary', 'e0a000', '8a5a00', 'ff4a1c')
magic(); core(); shard(); forge()
for t in CROWNS:
    crown(t)

# 1.6.1: sound effects (synthesized from scratch by sfx.py)
import subprocess, sys
subprocess.run([sys.executable, os.path.join(HERE, 'sfx.py')], check=True)

# pack.mcmeta + icon
with open(OUT + '/pack.mcmeta', 'w') as f:
    json.dump({"pack": {"description": "The Frontier: custom items, boss crowns and sounds", "min_format": 90, "max_format": 200}}, f, indent=1)
icon = Image.open(f'{A}/textures/item/spirit_core.png').resize((64, 64), Image.NEAREST)
icon.save(OUT + '/pack.png')

# zip (deterministic order) + sha1
zp = os.path.join(HERE, '..', 'Frontier-pack.zip')
if os.path.exists(zp):
    os.remove(zp)
with zipfile.ZipFile(zp, 'w', zipfile.ZIP_DEFLATED) as z:
    for root, _, files in sorted(os.walk(OUT)):
        for fn in sorted(files):
            full = os.path.join(root, fn)
            z.write(full, os.path.relpath(full, OUT))
print(hashlib.sha1(open(zp, 'rb').read()).hexdigest())
