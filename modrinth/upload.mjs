// Creates/updates the BotCraft Modrinth project and uploads both version jars.
// Usage:  $env:MODRINTH_TOKEN = "..."   (modrinth.com -> Settings -> API tokens)
//         node modrinth/upload.mjs
// If a project with slug "botcraft" exists it is reused; otherwise a draft is created.
// Versions are uploaded separately (Modrinth requires drafts first, review after).
import { readFileSync, existsSync } from 'fs';

const TOKEN = process.env.MODRINTH_TOKEN;
if (!TOKEN) {
  console.error('Set MODRINTH_TOKEN first (Modrinth -> Settings -> API).');
  process.exit(1);
}
const API = 'https://api.modrinth.com/v2';
const headers = { Authorization: TOKEN, 'User-Agent': 'BotCraft/uploader (github.com/FriendlyBaconXD/BotCraft)' };

async function api(path, options = {}) {
  const res = await fetch(API + path, { ...options, headers: { ...headers, ...(options.headers || {}) } });
  const text = await res.text();
  let json;
  try { json = JSON.parse(text); } catch { json = text; }
  if (!res.ok) throw new Error(`${options.method || 'GET'} ${path} -> ${res.status}: ${text.slice(0, 400)}`);
  return json;
}

async function main() {
  let project = null;
  try { project = await api('/project/botcraft'); } catch { project = null; }
  if (!project) {
    const description = readFileSync(new URL('./description.md', import.meta.url), 'utf8');
    const form = new FormData();
    form.append('data', JSON.stringify({
      slug: 'botcraft',
      title: 'BotCraft',
      description: 'Autonomous bot players that gather, build, farm, explore dimensions and fight bosses. 1.21.1 + 26.4.1 (Fabric).',
      body: description,
      categories: ['technology', 'adventure', 'utility'],
      client_side: 'required',
      server_side: 'required',
      loaders: ['fabric'],
      game_versions: ['1.21.1', '26.4.1'],
      license_id: 'MIT',
      is_draft: true,
      initial_versions: [],
    }));
    const iconPath = new URL('../assets/icon.png', import.meta.url);
    if (existsSync(iconPath)) {
      form.append('icon', new Blob([readFileSync(iconPath)], { type: 'image/png' }), 'icon.png');
    }
    const res = await fetch(`${API}/project`, { method: 'POST', headers, body: form });
    const text = await res.text();
    if (!res.ok) throw new Error(`POST /project -> ${res.status}: ${text.slice(0, 400)}`);
    project = JSON.parse(text);
    console.log('created draft project', project.id, project.slug);
  } else {
    console.log('reusing project', project.id, project.slug);
  }

  const builds = [
    { file: 'versions/1.21.1/build/libs/botcraft-1.21.1-1.0.0.jar', gameVersions: ['1.21.1'], versionNumber: '1.0.0+1.21.1', name: 'BotCraft 1.0.0 (1.21.1)' },
    { file: 'versions/26.4.1/build/libs/botcraft-26.4.1-1.0.0.jar', gameVersions: ['26.4.1'], versionNumber: '1.0.0+26.4.1', name: 'BotCraft 1.0.0 (26.4.1)' },
  ];
  for (const b of builds) {
    if (!existsSync(b.file)) { console.log('missing build, skipping:', b.file); continue; }
    const form = new FormData();
    const meta = {
      name: b.name,
      version_number: b.versionNumber,
      version_type: 'release',
      changelog: 'Initial release: autonomous bot players (gather/build/farm/dimensions/bosses), /botcraft + /botcraft tell commands, Create bridge, pause-menu settings (names/colours/skins), bots chat about their tasks.',
      game_versions: b.gameVersions,
      loaders: ['fabric'],
      featured: false,
      project_id: project.id,
      dependencies: [],
      file_parts: ['primary'],
    };
    form.append('data', JSON.stringify(meta));
    form.append('primary', new Blob([readFileSync(b.file)], { type: 'application/java-archive' }), b.file.split('/').pop());
    const res = await fetch(`${API}/version`, { method: 'POST', headers, body: form });
    console.log(b.versionNumber, 'upload:', res.status, (await res.text()).slice(0, 240));
  }
  console.log('done. Project (draft): https://modrinth.com/mod/' + project.slug);
  console.log('Submit for review from the Modrinth dashboard when ready.');
}

main().catch((e) => { console.error(e); process.exit(1); });
