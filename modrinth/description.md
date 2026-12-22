# BotCraft — Autonomous Bot Players

**Drop it in. Bots spawn by themselves and start playing.**

BotCraft adds up to **10 bot players** to your Minecraft world that behave like real players — they gather resources, craft gear, build a shared base, set up farms, travel to the Nether and the End, and fight the Ender Dragon and the Wither, all hands-off.

They are real server-side players (inventory, health, hunger, XP, death/respawn, physics), so other mods treat them as players too.

## Works on

- **Minecraft 1.21.1** — Fabric Loader + Fabric API, Java 21
- **Minecraft 26.4.1** — Fabric Loader + Fabric API, Java 25

## What they do

1. Chop wood, craft first tools, torches and food
2. Choose a building site and build a shared base (house, beds, storage, furnace)
3. Strip-mine for iron and diamonds, smelt and craft better gear
4. Build a Nether portal (they make their own obsidian), hunt blazes and endermen
5. Find the stronghold, fill the portal, and fight the Ender Dragon as a team
6. Run farms and animal pens, then prepare a Wither fight

Roles: builder, gatherer, miner, farmer, adventurer. At night they sleep in beds.

## Mod compatibility

BotCraft detects other mods and adapts automatically: modded tools/weapons/armour/food are recognised and equipped, any recipe can be crafted, modded ores are mined, modded storage works. With **Create** installed, the builder adds a water wheel power train, mechanical press and millstone to the base, and farmers use them.

## Configure

Everything lives in `config/botcraft.json` (bot count 0–10, names, features, debug). Defaults work out of the box.

Or in-game (operator): `/botcraft status`, `/botcraft setcount 5`, `/botcraft tell all sleep`, `/botcraft tell 2-4 farm`...

## Commands

- `/botcraft status | stage | setcount | spawn | despawn | task | goto | clear | tp | reload`
- `/botcraft tell <bots> <task>` — `<bots>` can be a name, `Ada,Babbage`, `all`, a count (`3`), or a range (`2-4`)
- `/botcraft tell <bots> say <message>`

## Privacy & disclosures

- No telemetry, no ads, no paid features — fully free and open source (MIT).
- No generative AI: bots use a hand-written rule-based planner and pathfinding.
- Files are only read/written inside your Minecraft config/world folders.
- Optional skin import: if you type a Minecraft username in the settings screen, the mod queries Mojang's public profile API to fetch that skin. Nothing is sent anywhere unless you enter a username.

---

*Source code, issue tracker and builds: see the project repository.*
