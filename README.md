# The Frontier

An exploration RPG for Minecraft servers, built on the [Bending](https://modrinth.com/plugin/bending) plugin. Pick an element, learn new moves from books you find in loot chests, and push out from spawn into zones that get darker and deadlier the further you go.

**[Download the latest release](../../releases/latest)** · **[Player guide](docs/PLAYER_GUIDE.md)**

## What's in it

- **Learn bending from books.** You start with a few moves. The rest are books hidden in loot chests, and the best ones only show up far from spawn.
- **Four zones.** The Safe Zone, the Outskirts, the Wilds and the Deadlands. Monsters level up the further out you go, and so does the loot.
- **39 custom monsters** (MythicMobs), some of which bend back at you.
- **Right-click moves.** Every bending move has a second use on right-click.
- **The Reckoning.** Kill too much too fast and the dead rise to hunt you, then their bosses.
- **The Haven Beacon** protects spawn. If a Reckoning breaks it, spawn is open.
- **Dungeons, bosses, villager quests, fast travel shrines, parties, bounties, titles, Spirit Wards,** world events like Sozin's Comet and Fire Nation raids, and magic tomes if you run MagicAbilities.
- **A small resource pack** with custom items, boss crowns and quiet sound effects, all made from scratch.

The full rundown is in the [player guide](docs/PLAYER_GUIDE.md).

## Just want to play?

You don't need anything from here. Join a server that runs The Frontier and click **Yes** when it asks to download the resource pack. Type `/guide` in game.

## Running your own server

### Requirements

| What | Version | Where to get it |
| --- | --- | --- |
| Paper | 26.3 | [papermc.io](https://papermc.io/downloads/paper) |
| Java | 25 | Needed by Paper 26.3 |
| Bending | 3.17.0 (Paper) | [Modrinth](https://modrinth.com/plugin/bending) |
| MythicMobs | 5.14.0 or newer | [Modrinth](https://modrinth.com/plugin/mythicmobs) |
| MagicAbilities | 0.4.5 (optional) | [Modrinth](https://modrinth.com/plugin/magicabilities) |

Those plugins belong to their authors, so they aren't in this repo. Grab them from the links above.

### Install

1. Set up a Paper 26.3 server, start it once, then stop it.
2. Put the Bending and MythicMobs jars (and MagicAbilities, if you want magic) in `plugins/`.
3. Download `The-Frontier-<version>-server.zip` from [Releases](../../releases/latest) and unzip it into your server folder. It's laid out like the server, so everything lands in the right place:
   ```
   plugins/BendingBooks-<version>.jar
   plugins/Bending/addons/KorraPack-<version>.jar
   plugins/MythicMobs/Mobs/frontier.yml
   ```
4. Set up the resource pack (see below).
5. Start the server. Stand in the safe zone, place a beacon, look at it and run `/frontier beacon set`.

### Resource pack

The pack is `Frontier-pack.zip` on the Releases page. In `server.properties`:

```properties
resource-pack=https://github.com/loyrZ/the-frontier/releases/latest/download/Frontier-pack.zip
resource-pack-sha1=606a3729af4dcf568a30f1f916b49094e4f2a7cd
require-resource-pack=false
```

Right-click the file on the Releases page and copy the link. If you change the pack, upload your own copy somewhere and update both lines (`sha1sum Frontier-pack.zip` gives you the new sha1).

### Magic and the wand (optional)

With MagicAbilities installed, magic only works while you hold a blaze rod, so it never fires at the same time as bending. That needs a small patch to your own copy of MagicAbilities 0.4.5:

```bash
cd tools/magic-wand
bash patch.sh /path/to/MagicAbilities-0.4.5.jar /path/to/your/server
```

Swap the normal MagicAbilities jar in `plugins/` for the `MagicAbilities-0.4.5-wand.jar` it makes. Without the patch, magic still works but isn't tied to the wand.

### Updating

Stop the server, delete the old BendingBooks and KorraPack jars, unzip the new release over the server folder, and start it again. New config options are added to your `config.yml` automatically, and your settings are kept.

## Admin commands

| Command | What it does |
| --- | --- |
| `/frontier beacon set\|status\|heal\|fall\|remove` | Set up and manage the Haven Beacon (look at a beacon in the safe zone for `set`) |
| `/frontier reckon <player> [size]` | Start a Reckoning on someone. `/frontier reckon stop <player>` ends it |
| `/frontier grudge <player> [value]` | See or set how angry the dead are with a player |
| `/frontier resetchests` | Fresh loot in every loot chest, for everyone |
| `/bendingbooks give <player> <ability>` | Give a bending book |
| `/bendingbooks reset <player>` | Reset what a player has learned |
| `/bendingbooks reload` | Reload the config |

Admin commands need `bendingbooks.admin` (ops have it by default). Player commands are in the [player guide](docs/PLAYER_GUIDE.md#commands).

## Config

Everything lives in `plugins/BendingBooks/config.yml`, with comments. The ones you're most likely to touch:

| Setting | Default | What it does |
| --- | --- | --- |
| `frontier.center-x`, `frontier.center-z` | 0, 0 | Middle of the safe zone and the rings |
| `frontier.safe-radius` | 300 | Size of the safe zone |
| `frontier.ring-2`, `frontier.ring-3` | 1000, 2500 | Where the Wilds and the Deadlands start |
| `starter-abilities` | | Moves every new bender gets |
| `ability-tiers` | | Which zone each move's book can drop in |

## Building from source

You need JDK 25 and a Paper 26.3 server folder that has been started once, with the Bending jar in its `plugins/`. The build script pulls the Paper API from that folder.

```bash
bash build.sh /path/to/your/server
```

The jars end up in `out/`.

To rebuild the resource pack (needs Python 3 with Pillow, NumPy and SciPy, plus ffmpeg):

```bash
python3 resource-pack/generator/gen.py
```

It redraws the textures, re-synthesizes the sounds, writes `resource-pack/Frontier-pack.zip` and prints its sha1. The sha1 changes every time you rebuild, so update `server.properties` after.

## What's where

```
plugins/BendingBooks/   the main plugin: books, zones, RPG systems (source + plugin.yml + config.yml)
plugins/KorraPack/      Bending addon: extra moves, right-click modes, stamina, water pulling
mythicmobs/             frontier.yml, all the custom monsters and bosses
resource-pack/          the scripts that draw and synthesize the pack (the built zip is on Releases)
tools/magic-wand/       the MagicAbilities wand patch
docs/PLAYER_GUIDE.md    the full player guide and patch notes
```

## Bugs and ideas

Open an [issue](../../issues). Say what you did, what happened, and paste any errors from the server console.

## Credits and license

- [Bending](https://github.com/PrimordialMoros/Bending) by PrimordialMoros (AGPL-3.0-or-later)
- [MythicMobs](https://mythiccraft.io) by Lumine
- [MagicAbilities](https://modrinth.com/plugin/magicabilities) by pullolo

The Frontier is licensed under the [GNU AGPL v3.0 or later](LICENSE), the same license as Bending. If you run a modified version on a public server, you have to share your source too.

Fan project. Not affiliated with Avatar: The Last Airbender, Nickelodeon, Mojang or Microsoft.
