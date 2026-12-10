# Resource pack

Every texture and sound in the pack is made from scratch by the scripts in `generator/`:

- `gen.py` draws the 16x16 item textures, writes the item models and definitions, then runs `sfx.py`, and zips everything into `Frontier-pack.zip`.
- `sfx.py` synthesizes the sound effects and writes `sounds.json`.

```bash
pip install pillow numpy scipy   # plus ffmpeg on your PATH
python3 resource-pack/generator/gen.py
```

The built pack lands in `resource-pack/Frontier-pack/` and `resource-pack/Frontier-pack.zip`. Ready-made copies are on the Releases page.
