const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');

const ROOT = path.resolve(__dirname, '..');
const MODPACK = __dirname;
const MC_VERSION = '1.21.1';
const NEOFORGE_VERSION = '21.1.268';
const BOTCRAFT_JAR = path.join(
  ROOT,
  'versions',
  '1.21.1-neoforge',
  'build',
  'libs',
  'botcraft-1.21.1-neoforge-1.0.0.jar',
);
const INDEX_PATH = path.join(MODPACK, 'modrinth.index.json');
const RESOLVED_PATH = path.join(MODPACK, 'resolved.json');
const OUTPUT_PATH = path.join(ROOT, 'BotCraft-1.21.1-NeoForge.mrpack');
const STAGING = path.join(
  process.env.TEMP || process.env.TMP || 'C:\\Windows\\Temp',
  'botcraft-mrpack-stage',
);
const API = 'https://api.modrinth.com/v2';
// Applied Botanics is NeoForge-compatible, but its required Botania dependency
// has no NeoForge 1.21.1 release. Do not ship a pack with an unsatisfiable
// required dependency.
const EXCLUDED_SLUGS = new Set(['applied-botanics']);

const direct = JSON.parse(
  fs.readFileSync(path.join(MODPACK, 'verified.json'), 'utf8'),
);
const projectIdFromUrl = (url) => {
  const match = /\/data\/([^/]+)\//.exec(url || '');
  return match ? match[1] : null;
};

async function getJson(url) {
  const response = await fetch(url, {
    headers: { 'User-Agent': 'BotCraft-modpack-builder/1.0' },
  });
  if (!response.ok) {
    throw new Error(`${response.status} ${response.statusText}: ${url}`);
  }
  return response.json();
}

async function versionById(versionId) {
  return getJson(`${API}/version/${versionId}`);
}

async function latestProjectVersion(projectId) {
  const params = new URLSearchParams({
    game_versions: JSON.stringify([MC_VERSION]),
    loaders: JSON.stringify(['neoforge']),
    limit: '100',
  });
  const versions = await getJson(`${API}/project/${projectId}/version?${params}`);
  const compatible = versions
    .filter((version) =>
      version.game_versions.includes(MC_VERSION)
      && version.loaders.includes('neoforge')
      && version.files?.some((file) => file.primary || file.url),
    )
    .sort((a, b) => Date.parse(b.date_published) - Date.parse(a.date_published));
  if (!compatible.length) {
    throw new Error(`No NeoForge ${MC_VERSION} version for project ${projectId}`);
  }
  return compatible[0];
}

function primaryFile(version) {
  return version.files.find((file) => file.primary) || version.files[0];
}

function normalise(version, projectId, knownSlug = null) {
  if (!version.game_versions?.includes(MC_VERSION)
      || !version.loaders?.includes('neoforge')) {
    throw new Error(
      `Incompatible ${projectId}@${version.id}: ` +
      `game_versions=${JSON.stringify(version.game_versions)} ` +
      `loaders=${JSON.stringify(version.loaders)}`,
    );
  }
  const file = primaryFile(version);
  if (!file) {
    throw new Error(`Version ${version.id} has no downloadable file`);
  }
  return {
    slug: knownSlug || projectId,
    title: knownSlug || projectId,
    project_id: projectId,
    version_id: version.id,
    version_number: version.version_number,
    file: file.url,
    filename: file.filename,
    sha1: file.hashes?.sha1 || null,
    sha512: file.hashes?.sha512 || null,
    size: file.size,
    environment: version.environment || 'unknown',
    game_versions: version.game_versions,
    loaders: version.loaders,
    deps: version.dependencies || [],
  };
}

function mrpackEnvironment(environment) {
  if (environment === 'client_only') {
    return { client: 'required', server: 'unsupported' };
  }
  if (environment === 'server_only') {
    return { client: 'unsupported', server: 'required' };
  }
  if (environment === 'client_only_server_optional') {
    return { client: 'required', server: 'optional' };
  }
  if (environment === 'server_only_client_optional') {
    return { client: 'optional', server: 'required' };
  }
  return { client: 'required', server: 'required' };
}

async function withConcurrency(items, limit, fn) {
  const output = new Array(items.length);
  let cursor = 0;
  async function worker() {
    while (true) {
      const index = cursor++;
      if (index >= items.length) return;
      output[index] = await fn(items[index], index);
    }
  }
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, worker));
  return output;
}

async function main() {
  if (!fs.existsSync(BOTCRAFT_JAR)) {
    throw new Error(`Build BotCraft first; missing ${BOTCRAFT_JAR}`);
  }

  const selected = new Map();
  for (const entry of direct.filter((entry) => !EXCLUDED_SLUGS.has(entry.slug))) {
    selected.set(entry.version_id, {
      ...entry,
      project_id: projectIdFromUrl(entry.file),
    });
  }

  // Refresh direct version metadata so the index carries accurate environment
  // flags and dependency declarations.
  const directRefreshed = await withConcurrency(
    [...selected.values()],
    8,
    async (entry) => {
      const version = await versionById(entry.version_id);
      return normalise(version, entry.project_id, entry.slug);
    },
  );
  selected.clear();
  for (const entry of directRefreshed) selected.set(entry.version_id, entry);

  // Add every required Modrinth dependency recursively. Optional dependencies
  // are intentionally omitted; the chosen pack is still valid without them.
  const projectToVersion = new Map(
    [...selected.values()]
      .filter((entry) => entry.project_id)
      .map((entry) => [entry.project_id, entry.version_id]),
  );
  const queue = [...selected.values()];
  while (queue.length) {
    const current = queue.shift();
    for (const dependency of current.deps) {
      if (dependency.dependency_type !== 'required' || !dependency.project_id) {
        continue;
      }
      if (projectToVersion.has(dependency.project_id)) continue;

      const version = dependency.version_id
        ? await versionById(dependency.version_id)
        : await latestProjectVersion(dependency.project_id);
      const entry = normalise(version, dependency.project_id);
      if (entry.project_id && projectToVersion.has(entry.project_id)) continue;
      selected.set(entry.version_id, entry);
      projectToVersion.set(entry.project_id, entry.version_id);
      queue.push(entry);
      console.log(`Added required dependency ${entry.slug} ${entry.version_number}`);
    }
  }

  const files = [...selected.values()]
    .sort((a, b) => a.filename.localeCompare(b.filename))
    .map((entry) => {
      if (!entry.sha1 || !entry.sha512) {
        throw new Error(`Missing hashes for ${entry.filename}`);
      }
      return {
        path: `mods/${entry.filename}`,
        hashes: { sha1: entry.sha1, sha512: entry.sha512 },
        env: mrpackEnvironment(entry.environment),
        downloads: [entry.file],
        fileSize: entry.size,
      };
    });

  const index = {
    formatVersion: 1,
    game: 'minecraft',
    versionId: '1.0.0-neoforge',
    name: 'BotCraft: Autonomous Progression',
    summary: 'Autonomous player bots with technology, magic, exploration, building, farming and boss progression.',
    files,
    dependencies: {
      minecraft: MC_VERSION,
      neoforge: NEOFORGE_VERSION,
    },
  };

  fs.writeFileSync(INDEX_PATH, `${JSON.stringify(index, null, 2)}\n`);
  fs.writeFileSync(
    RESOLVED_PATH,
    `${JSON.stringify(
      [...selected.values()].sort((a, b) => a.filename.localeCompare(b.filename)),
      null,
      2,
    )}\n`,
  );

  fs.rmSync(STAGING, { recursive: true, force: true });
  fs.mkdirSync(path.join(STAGING, 'overrides', 'mods'), { recursive: true });
  fs.copyFileSync(
    INDEX_PATH,
    path.join(STAGING, 'modrinth.index.json'),
  );
  fs.copyFileSync(
    BOTCRAFT_JAR,
    path.join(STAGING, 'overrides', 'mods', path.basename(BOTCRAFT_JAR)),
  );

  if (fs.existsSync(OUTPUT_PATH)) fs.rmSync(OUTPUT_PATH, { force: true });
  execFileSync(
    'powershell.exe',
    [
      '-NoProfile',
      '-NonInteractive',
      '-Command',
      `$zip = '${OUTPUT_PATH}.zip'; ` +
        `Compress-Archive -Path '${STAGING}\\*' -DestinationPath $zip -Force; ` +
        `Move-Item -Path $zip -Destination '${OUTPUT_PATH}' -Force`,
    ],
    { stdio: 'inherit' },
  );

  console.log(`Modrinth files: ${files.length}`);
  console.log(`Index: ${INDEX_PATH}`);
  console.log(`Pack: ${OUTPUT_PATH}`);
}

main().catch((error) => {
  console.error(error.stack || error);
  process.exitCode = 1;
});
