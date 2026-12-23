// Creates the BotCraft Discord server (guild) with categories, channels, roles,
// and welcome/rules messages via the Discord REST API.
// Usage:  $env:DISCORD_TOKEN = "<bot token>" ; node discord/setup-server.mjs
// Get a token: discord.com/developers/applications -> New Application -> Bot -> Reset Token.
// NEVER commit the token. The script only reads it from the environment.
import { readFileSync, existsSync } from 'fs';

const TOKEN = process.env.DISCORD_TOKEN;
if (!TOKEN) {
  console.error('Set DISCORD_TOKEN first (see docs/discord-server-setup.md).');
  process.exit(1);
}
const API = 'https://discord.com/api/v10';
const headers = { Authorization: `Bot ${TOKEN}`, 'Content-Type': 'application/json', 'User-Agent': 'BotCraft/setup' };

async function call(method, path, body) {
  const res = await fetch(API + path, { method, headers, body: body ? JSON.stringify(body) : undefined });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = text; }
  if (!res.ok) throw new Error(`${method} ${path} -> ${res.status}: ${String(text).slice(0, 400)}`);
  console.log(method, path, '->', res.status);
  return json;
}

const CATS = [
  ['📌 INFORMATION', [['welcome-and-rules', 0], ['announcements', 0], ['changelog', 0], ['faq', 0]]],
  ['💬 COMMUNITY', [['general', 0], ['showcase', 0], ['introductions', 0], ['off-topic', 0]]],
  ['🛠️ SUPPORT', [['help-and-support', 0], ['bug-reports', 0], ['feature-requests', 0]]],
  ['🧪 DEVELOPMENT', [['dev-updates', 0], ['testing-feedback', 0]]],
  ['🔊 VOICE', [['Lobby', 2], ['Bot Wrangling', 2]]],
];

const ROLES = [
  ['Admin', 0x5865f2, 8],        // administrator
  ['Moderator', 0x57f287, 32],   // kick + timeout + manage messages (approx bitfield set below)
  ['Developer', 0xfee75c, 0],
  ['Supporter', 0xeb459e, 0],
  ['Early Tester', 0x9b59b6, 0],
  ['Community', 0x95a5a6, 0],
];
// permission bitfields (Discord): ADMINISTRATOR=8, MANAGE_MESSAGES=8192, MODERATE_MEMBERS=1099511627776, KICK=2, VIEW_CHANNEL=1024, SEND=2048
const ROLE_PERMS = { Admin: '8', Moderator: String(2 | 8192 | (1 << 40)), Developer: '1024', Supporter: '1024', 'Early Tester': '1024', Community: '1024' };

async function main() {
  const iconPath = new URL('../assets/icon.png', import.meta.url);
  const icon = existsSync(iconPath)
    ? 'data:image/png;base64,' + readFileSync(iconPath).toString('base64')
    : undefined;

  const guild = await call('POST', '/guilds', {
    name: 'BotCraft',
    description: 'Home of the BotCraft Minecraft mod — autonomous bot players (Fabric 1.21.1 + 26.4.1, NeoForge 1.21.1).',
    icon,
    verification_level: 2,
    default_message_notifications: 0,
    explicit_content_filter: 2,
    channels: [
      // channels created with the guild get ids back in the response; categories come first in list order
      ...CATS.flatMap(([cat, chans]) => [
        { name: cat, type: 4 },
        ...chans.map(([name, type]) => ({ name, type, permission_overwrites: [] })),
      ]),
    ],
  });
  console.log('guild:', guild.id);

  for (const [name, color] of ROLES) {
    await call('POST', `/guilds/${guild.id}/roles`, { name, color, permissions: ROLE_PERMS[name], mentionable: name !== 'Community' });
  }

  const channels = guild.channels || [];
  const byName = new Map(channels.map((c) => [c.name, c]));
  const welcome = byName.get('welcome-and-rules');
  if (welcome) {
    await call('POST', `/channels/${welcome.id}/messages`, {
      content: [
        '👋 **Welcome to the BotCraft Discord!**',
        '',
        'BotCraft adds up to 10 autonomous **bot players** to Minecraft (Fabric 1.21.1 & 26.4.1, NeoForge 1.21.1). They gather, build a base, farm, travel dimensions and fight bosses — hands-off.',
        '',
        '**📜 Rules**',
        '1. Be kind — no harassment, hate speech, or spam.',
        '2. Keep discussion in the right channels (support ≠ general).',
        '3. Bug reports need: Minecraft version, loader (Fabric/NeoForge), and your `latest.log`.',
        '4. No advertising other servers/mods without mod permission.',
        '5. BotCraft is free & MIT-licensed — please don\'t repost paid copies.',
        '',
        '**🔗 Links**',
        'Modrinth: https://modrinth.com/mod/botcraft',
        'GitHub: https://github.com/FriendlyBaconXD/BotCraft',
        '',
        'Press Esc in-game → **BotCraft Settings** to rename bots, change name colours, import skins by username, and toggle features. Command them with `/botcraft tell`.',
      ].join('\n'),
    });
  }
  const general = byName.get('general');
  if (general) {
    await call('POST', `/channels/${general.id}/messages`, {
      content: '💬 **#general** — say hi, share your bot bases in #showcase, and ask questions in #help-and-support. Bots are already hard at work in-game! ⛏️',
    });
  }
  console.log('done. Create a permanent invite in Discord (Server Settings → Invites) and share it on Modrinth/GitHub.');
}

main().catch((e) => { console.error(e); process.exit(1); });
