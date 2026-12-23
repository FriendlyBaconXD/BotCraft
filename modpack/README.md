# BotCraft NeoForge Modrinth pack

`BotCraft-1.21.1-NeoForge.mrpack` targets Minecraft **1.21.1** and
NeoForge **21.1.268**.

The generator:

```powershell
node modpack/build-mrpack.js
```

resolves required Modrinth dependencies recursively and refuses to index a
version unless it explicitly supports both NeoForge and Minecraft 1.21.1.
Client-only and server-only mods receive the corresponding Modrinth
environment flags. The BotCraft NeoForge jar is bundled in
`overrides/mods/`; the other mods are downloaded from their Modrinth URLs.

`applied-botanics` is intentionally excluded: its required Botania dependency
has no NeoForge 1.21.1 release, so including it would make the pack
unsatisfiable.
