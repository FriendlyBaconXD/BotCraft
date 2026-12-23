# BotCraft Discord server — setup blueprint

Everything you need to launch the community Discord in about 10 minutes.
Two automated steps are scripted (`discord/setup-server.mjs`); the rest is
pasting invites for utility bots.

## 0. Get a bot token (1 minute)

1. Go to <https://discord.com/developers/applications> → **New Application** → name it `BotCraft`.
2. Left sidebar → **Bot** → **Add Bot**. Under the bot token, click **Reset Token** and copy it.
3. Enable **Server Members Intent** and **Message Content Intent** (needed by most utility bots / welcome messages).
4. Never share this token. It goes in an environment variable only.

Then run the automation (creates the server + all channels/roles + welcome/rules messages):

```powershell
$env:DISCORD_TOKEN = "<paste token here>"
node discord/setup-server.mjs
# prints the server invite link at the end (create a permanent one in Discord if needed)
```

## 1. Server structure created by the script

**Categories & channels**

- 📌 INFORMATION
  - `#welcome-and-rules` — welcome message + community rules (auto-posted)
  - `#announcements` — releases (1.21.1 / 26.4.1), Modrinth updates
  - `#changelog` — version-by-version changes
  - `#faq` — quick answers (bots, config, `/botcraft tell`, skins)
- 💬 COMMUNITY
  - `#general` — main chat
  - `#showcase` — screenshots of bot bases/farms
  - `#introductions` — new members say hi
  - `#off-topic` — everything else
- 🛠️ SUPPORT
  - `#help-and-support` — questions about the mod
  - `#bug-reports` — include version, loader, logs (`latest.log`)
  - `#feature-requests` — ideas for the bots
- 🧪 DEVELOPMENT
  - `#dev-updates` — progress posts from builds/commits
  - `#testing-feedback` — Prism/Modrinth testers' reports
- 🔊 Voice: `Lobby`, `Bot Wrangling` (watch bots work together)

**Roles** (highest → lowest): `Admin`, `Moderator`, `Developer`, `Supporter`, `Early Tester`, `Community`.

## 2. Bots to add (visit site → "Add to Discord")

Add **one** all-in-one bot (they overlap), plus the specialists:

| Bot | Site | Why |
|---|---|---|
| **MEE6** *or* **Dyno** | <https://mee6.xyz> / <https://dyno.gg> | Welcome messages, automod, levels, reaction roles |
| **Carl-bot** | <https://carl.gg> | Starboard (best showcase posts), tags, reaction roles |
| **Simple Poll** | search "Simple Poll" in the Discord app directory | Quick polls ("Fabric or NeoForge for 26.4.1?") |
| **Ticket Tool** | <https://tickettool.xyz> | Private support tickets in `#help-and-support` |
| **GitHub** (built-in) | Server Settings → Integrations → GitHub | Commit/issue/release posts from <https://github.com/FriendlyBaconXD/BotCraft> into `#dev-updates` / `#bug-reports` |

Suggested settings:
- MEE6/Dyno welcome message → point it at `#welcome-and-rules`; enable automod (links/caps/spam) with a light hand.
- Carl-bot: starboard threshold 3 in `#showcase`; reaction-role panel in `#faq` for **Early Tester** (Modrinth/Prism testers).
- Ticket Tool: panel in `#help-and-support`, category `Support Tickets`.

## 3. Rules (already posted by the script in `#welcome-and-rules`)

1. Be kind — no harassment, hate speech, or spam.
2. Keep BotCraft discussion on-topic in the right channels.
3. Bug reports need: Minecraft version (1.21.1 / 26.4.1), loader (Fabric/NeoForge), and `latest.log`.
4. No advertising other servers/mods without mod permission.
5. Mods are free & MIT — don't repost paid copies.

## 4. Links to put in Server Description / Discovery

- Modrinth: https://modrinth.com/mod/botcraft
- GitHub: https://github.com/FriendlyBaconXD/BotCraft
- Server name: **BotCraft**
- Icon: `assets/icon.png`
- Banner (optional): screenshot of a bot base at sunset from `#showcase` once members post some.

## 5. Launch checklist

- [ ] Run `discord/setup-server.mjs` with your bot token
- [ ] Add MEE6 *or* Dyno + Carl-bot + Ticket Tool; configure welcome/automod per above
- [ ] Connect GitHub integration (repo → `#dev-updates`, issues → `#bug-reports`)
- [ ] Post the Modrinth + GitHub links in `#announcements` ("We're live!")
- [ ] Create a permanent invite (Server Settings → Invites), share it on the Modrinth page + GitHub README
- [ ] Enable Community (Server Settings → Community) for rules/announcements onboard flow
