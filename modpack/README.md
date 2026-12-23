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
unsatisfiable. `open-parties-and-claims` is excluded too: version 0.34.1
(latest) crashes the server with an NPE in its party synchronizer as soon as a
BotCraft bot player joins.

## Testing before publishing

```powershell
node modpack/test-mrpack.js
```

Validates the generated `.mrpack`: zip layout (forward-slash paths), bundled
BotCraft jar override, index metadata (formatVersion/game/dependencies/env
flags/unique paths) and downloads every listed mod to verify its sha1, sha512
and size. Add `--offline` for structure checks only, or
`--install-server <run/mods dir>` to also copy the server-compatible mods into
a dev run for a boot test.
