const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');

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
// Slugs intentionally left out of the pack:
// - applied-botanics: NeoForge-compatible, but its required Botania dependency
//   has no NeoForge 1.21.1 release (unsatisfiable required dependency).
// - open-parties-and-claims: crashes the server with an NPE in its party
//   synchronizer as soon as a BotCraft bot player joins (0.34.1, latest).
const EXCLUDED_SLUGS = new Set(['applied-botanics', 'open-parties-and-claims']);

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

// Minimal zip writer: Compress-Archive on Windows stores entry names with
// backslashes, which violates the .mrpack spec (forward slashes required), so
// the pack is written here instead.
let crcTable = null;

function crc32(buf) {
  if (!crcTable) {
    crcTable = new Int32Array(256);
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      crcTable[n] = c;
    }
  }
  let c = -1;
  for (let i = 0; i < buf.length; i++) c = (c >>> 8) ^ crcTable[(c ^ buf[i]) & 0xff];
  return (c ^ -1) >>> 0;
}

/** entries: Map<string, Buffer> keyed by forward-slash paths. */
function writeZip(file, entries) {
  const locals = [];
  const centrals = [];
  let offset = 0;
  for (const [name, data] of entries) {
    const nameBuf = Buffer.from(name, 'utf8');
    const compressed = zlib.deflateRawSync(data);
    const crc = crc32(data);

    const local = Buffer.alloc(30 + nameBuf.length);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4); // version needed
    local.writeUInt16LE(0, 6); // flags
    local.writeUInt16LE(8, 8); // deflate
    local.writeUInt16LE(0, 10); // time
    local.writeUInt16LE(0x21, 12); // date 1980-01-01
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(compressed.length, 18);
    local.writeUInt32LE(data.length, 22);
    local.writeUInt16LE(nameBuf.length, 26);
    nameBuf.copy(local, 30);
    locals.push(local, compressed);

    const central = Buffer.alloc(46 + nameBuf.length);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4); // version made by
    central.writeUInt16LE(20, 6); // version needed
    central.writeUInt16LE(8, 10); // deflate
    central.writeUInt16LE(0x21, 14); // date
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(compressed.length, 20);
    central.writeUInt32LE(data.length, 24);
    central.writeUInt16LE(nameBuf.length, 28);
    central.writeUInt32LE(offset, 42);
    nameBuf.copy(central, 46);
    centrals.push(central);

    offset += local.length + compressed.length;
  }
  const centralSize = centrals.reduce((n, b) => n + b.length, 0);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(entries.size, 8);
  eocd.writeUInt16LE(entries.size, 10);
  eocd.writeUInt32LE(centralSize, 12);
  eocd.writeUInt32LE(offset, 16);
  fs.writeFileSync(file, Buffer.concat([...locals, ...centrals, eocd]));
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

  const zipEntries = new Map();
  zipEntries.set('modrinth.index.json', fs.readFileSync(INDEX_PATH));
  zipEntries.set(
    `overrides/mods/${path.basename(BOTCRAFT_JAR)}`,
    fs.readFileSync(BOTCRAFT_JAR),
  );
  writeZip(OUTPUT_PATH, zipEntries);

  console.log(`Modrinth files: ${files.length}`);
  console.log(`Index: ${INDEX_PATH}`);
  console.log(`Pack: ${OUTPUT_PATH}`);
}

main().catch((error) => {
  console.error(error.stack || error);
  process.exitCode = 1;
});
