# BotCraft — autonomous bot players for Minecraft (Fabric)

BotCraft adds up to **10 server-side bot players** to your world. They are real
`ServerPlayer`s (inventories, health, hunger, XP, death/respawn, physics — the
whole vanilla player stack, and other mods see them as players), driven by an
on-server AI with pathfinding, mining, crafting, building, farming, dimension
travel and boss fighting. Zero setup needed: drop the mod in, bots spawn by
themselves and start working.

- **Minecraft 1.21.1** — Fabric Loader 0.20.1+, Fabric API 0.116.x, Java 21 runtime
- **Minecraft 26.4.1** — Fabric Loader 0.20.1+, Fabric API 0.170.x, Java 25 runtime

## What the bots do (hands-off progression)

1. **Bootstrap** — punch trees, craft planks/sticks, first pickaxes, torches, food.
2. **Settle** — stone tools, beds, a furnace, shelter.
3. **Base** — pick a flat building site near spawn and build a shared house:
   floors, walls, roof, door, beds for every bot, crafting table, furnace,
   storage chests, torches (with scaffolding, resumable if interrupted).
4. **Iron tier** — strip-mine for iron, smelt it, iron tools/swords/armour/shields.
5. **Nether** — mine diamonds, make obsidian (pour water on lava), build and
   light a portal, explore, fight blazes and endermen for rods/pearls/eyes.
6. **The End** — locate the stronghold, fill the portal frame with Eyes of
   Ender, jump in, shoot the crystals, then melee the dragon when it perches.
7. **Automation & wither** — tend farms at scale, breed animals, hunt wither
   skeletons and soul sand, build and fight the Wither.

Roles keep work parallel: a **builder**, **gatherer**, **miner**, **farmer**,
and **adventurers** explore, loot villages, and join boss fights. At night bots
go to their beds. When hurt/hungry they eat, fight back, or run away.

Example status output:

```
[BotCraft] 3 bots alive, stage iron
 - Ada [builder] hp=18/20 food=14 @112,63,208: building 34/220
 - Babbage [gatherer] hp=20/20 food=18 @96,64,190: gathering (x5)
 - Curie [miner] hp=16/20 food=11 @-42,-20,310: strip-mine (tunnel 9/22)
```

## Mod compatibility (automatic adaptation)

BotCraft detects other mods at runtime and adapts structurally:

- Tools, weapons, armour, shields and food from **any mod** are recognised by
  tag/class/component (not a hard-coded list) and equipped when they are best.
- **Any recipe** (vanilla or modded, shaped/shapeless) can be crafted via the
  recipe manager, so bots can make modded items from their ingredients.
- Ores, logs, crops and foods are found by tag/id heuristics — modded ores are
  mined, modded crops harvested.
- Any block entity implementing vanilla `Container` works as storage.
- **Create** gets a dedicated bridge: the builder adds a water wheel, shafts,
  cogwheels, a mechanical press, millstone and depot to the base, crafts the
  pieces, and farmers feed the millstone (wheat → flour) automatically.

Adapters are optional — BotCraft works fully with zero other mods.

## Config (`config/botcraft.json`, created on first run)

| Key | Default | Meaning |
|-----|---------|---------|
| `botCount` | 3 | Bots to keep alive (0–10) |
| `autoSpawn` | true | Spawn bots automatically on world load |
| `botNames` | Ada, Babbage, … | Bot names, in order |
| `allowNether` / `allowEnd` | true | Dimension expeditions |
| `allowBuilding` / `allowFarming` | true | Base building / farms |
| `allowCombat` | true | Fighting hostiles and bosses |
| `allowDigWhileTravelling` | true | Tunnelling while pathing |
| `pathfindingBudgetPerTick` | 6000 | Shared A* budget (server performance dial) |
| `debug` | false | Verbose per-bot task logging |
| `chattyBots` | true | Bots announce what they're doing / planning next in chat |
| `botNameColors` | per-slot colours | Team colour per bot (tab list + nameplate) |
| `botSkins` | empty = default | Minecraft username to import each bot's skin from |

Bots persist like players: inventories/positions in vanilla playerdata,
team state (base, farm, portals, progression) in `<world>/botcraft/state.json`.

## Commands (`/botcraft`, operator level 2+)

```
/botcraft status                  list bots, health, position, current task
/botcraft stage                   team progression + detected mod bridges
/botcraft setcount <0-10>         change bot count (saved to config)
/botcraft spawn [name]            spawn a bot now
/botcraft despawn <name|all>      remove a bot (its playerdata is saved)
/botcraft task <bot> <task> [x y z]
/botcraft goto <bot> <x> <y> <z>  send one bot somewhere
/botcraft clear <bot>             back to autonomous tasks
/botcraft tp <bot>                teleport a bot to you
/botcraft reload                  re-read config/botcraft.json
```

Tasks for `task`: `idle`, `gather`, `mine`, `farm`, `build`, `explore`,
`sleep`, `deposit`, `combat`, `eat`, `goto`.

### `/botcraft tell` — command any number of bots at once

```
/botcraft tell <bots> <task> [x y z]
/botcraft tell <bots> say <message...>
/botcraft tell <bots> clear
```

`<bots>` accepts: a name (`Ada`), several names (`Ada,Babbage`), everyone
(`all` or `*`), a **count** (`3` = first three bots), or a **range**
(`2-4` = bots #2–#4 in config order). (Under `/botcraft` because vanilla
already owns bare `/tell` for whispering.)

Examples:

```
/botcraft tell all sleep
/botcraft tell 2 gather
/botcraft tell Ada,Babbage goto 100 64 200
/botcraft tell 2-4 farm
/botcraft tell all say hello!
/botcraft tell all clear
```

Bots also chatter on their own: they announce task changes ("Building at the
base", "Strip mining for valuables", "Fighting!"), greetings, deaths and
respawns in chat, throttled so it stays readable (toggle: `chattyBots`).

## Pause-menu settings screen

Press Esc in-game: a **BotCraft Settings** button sits at the bottom of the
pause menu. It opens a screen where you can, per bot slot:

- **rename** the bot (their inventory/playerdata migrates to the new name),
- **change the name colour** (tab list + nameplate, click to cycle),
- **import a skin** by typing any Minecraft username (fetched from Mojang;
  empty = default skin),

plus bot count, auto-spawn, chatty bots and debug toggles. In singleplayer
changes apply to the running world instantly; on a remote server, edit
`config/botcraft.json` on the server instead.

## Building from source

Needs a **JDK 25** to run Gradle/Loom (even for the 1.21.1 target, which
compiles to Java 21 bytecode), with a JDK 21+ also fine for running 1.21.1.

```bash
cd versions/1.21.1 && ./gradlew build   # -> build/libs/botcraft-1.21.1-<version>.jar
cd versions/26.4.1  && ./gradlew build   # -> build/libs/botcraft-26.4.1-<version>.jar
```

Layout: `shared/` holds all AI/gameplay code (compiled into both versions);
each `versions/<mc>/` directory contains only the thin per-version platform
glue (fake-player creation, crafting bridge, structure locating).

## Notes & honest limitations

- Bots pathfind on foot (walk/jump/swim/dig). They are conservative around
  lava and falls, so an occasional failed trip just makes them re-plan.
- Crafting uses the full recipe book directly from inventory (no GUI clicking);
  a crafting table is still placed at the base because bots build like players.
- Death works like a player's: items drop where they fell (unless
  `keepInventory` is on, in which case bots respawn with their gear).
- The Ender Dragon and Wither fights are fully automated but gear-dependent;
  bots heal, retreat and re-gear if a fight goes badly.
- Server lag: keep `botCount` modest on small servers; the pathfinding budget
  in config is the main performance dial.
