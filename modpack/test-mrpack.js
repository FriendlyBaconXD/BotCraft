// Validates the generated Modrinth pack before publishing:
//   1. .mrpack is a readable zip with modrinth.index.json and the BotCraft jar override
//   2. index metadata is well formed (formatVersion, game, dependencies, unique paths, env flags)
//   3. every download URL still resolves and matches its declared sha1/sha512/size
//   4. optionally installs the server-compatible mods into a run/mods folder
//
// Usage:
//   node modpack/test-mrpack.js                      full check (downloads + hashes)
//   node modpack/test-mrpack.js --offline            structure only
//   node modpack/test-mrpack.js --install-server <dir>  also copy server mods into <dir>
const fs = require('node:fs');
const path = require('node:path');
const zlib = require('node:zlib');
const crypto = require('node:crypto');

const ROOT = path.resolve(__dirname, '..');
const PACK = path.join(ROOT, 'BotCraft-1.21.1-NeoForge.mrpack');
const CACHE = path.join(process.env.TEMP || process.env.TMP || 'C:\\Windows\\Temp', 'botcraft-mrpack-cache');

// ---- minimal zip reader (stored/deflated entries, no external deps) ----
function readZip(file) {
  const buf = fs.readFileSync(file);
  let eocd = -1;
  for (let i = buf.length - 22; i >= Math.max(0, buf.length - 22 - 65535); i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) throw new Error('not a zip: end of central directory not found');
  const count = buf.readUInt16LE(eocd + 10);
  const cdOffset = buf.readUInt32LE(eocd + 16);
  const entries = new Map();
  let p = cdOffset;
  for (let n = 0; n < count; n++) {
    if (buf.readUInt32LE(p) !== 0x02014b50) throw new Error('bad central directory entry');
    const method = buf.readUInt16LE(p + 10);
    const compSize = buf.readUInt32LE(p + 20);
    const nameLen = buf.readUInt16LE(p + 28);
    const extraLen = buf.readUInt16LE(p + 30);
    const commentLen = buf.readUInt16LE(p + 32);
    const localOffset = buf.readUInt32LE(p + 42);
    const name = buf.toString('utf8', p + 46, p + 46 + nameLen);
    const lNameLen = buf.readUInt16LE(localOffset + 26);
    const lExtraLen = buf.readUInt16LE(localOffset + 28);
    const dataStart = localOffset + 30 + lNameLen + lExtraLen;
    const raw = buf.subarray(dataStart, dataStart + compSize);
    let data = null;
    if (method === 0) data = raw;
    else if (method === 8) data = zlib.inflateRawSync(raw);
    if (data) entries.set(name, data);
    p += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

const sha1 = (b) => crypto.createHash('sha1').update(b).digest('hex');
const sha512 = (b) => crypto.createHash('sha512').update(b).digest('hex');

function fail(msg) {
  errors.push(msg);
  console.error(`FAIL  ${msg}`);
}

function ok(msg) {
  console.log(`ok    ${msg}`);
}

const errors = [];

async function download(url, dest) {
  const res = await fetch(url, { headers: { 'User-Agent': 'BotCraft-modpack-tester/1.0' } });
  if (!res.ok) throw new Error(`HTTP ${res.status} for ${url}`);
  const data = Buffer.from(await res.arrayBuffer());
  fs.writeFileSync(dest, data);
  return data;
}

async function main() {
  const offline = process.argv.includes('--offline');
  const installIdx = process.argv.indexOf('--install-server');
  const installDir = installIdx >= 0 ? process.argv[installIdx + 1] : null;

  if (!fs.existsSync(PACK)) throw new Error(`missing pack: ${PACK} (run node modpack/build-mrpack.js)`);
  console.log(`Pack: ${PACK} (${(fs.statSync(PACK).size / 1024).toFixed(0)} KB)`);

  const entries = readZip(PACK);
  const indexRaw = entries.get('modrinth.index.json');
  if (!indexRaw) throw new Error('modrinth.index.json missing from mrpack');
  ok('mrpack contains modrinth.index.json');

  const overrides = [...entries.keys()].filter((n) => n.startsWith('overrides/mods/') && n.endsWith('.jar'));
  const botcraftJars = overrides.filter((n) => /botcraft-1\.21\.1-neoforge-\d+\.\d+\.\d+\.jar$/.test(n));
  if (botcraftJars.length !== 1) fail(`expected exactly one BotCraft jar in overrides/mods, found ${JSON.stringify(overrides)}`);
  else ok(`BotCraft jar bundled: ${botcraftJars[0]} (${(entries.get(botcraftJars[0]).length / 1024).toFixed(0)} KB)`);

  const index = JSON.parse(indexRaw.toString('utf8'));
  if (index.formatVersion !== 1) fail(`formatVersion is ${index.formatVersion}, expected 1`);
  else ok('formatVersion 1');
  if (index.game !== 'minecraft') fail(`game is ${index.game}`);
  if (!/^\d+\.\d+\.\d+/.test(index.versionId || '')) fail(`bad versionId ${index.versionId}`);
  if (index.dependencies?.minecraft !== '1.21.1') fail(`dependencies.minecraft = ${index.dependencies?.minecraft}`);
  else ok('dependencies: minecraft 1.21.1, neoforge ' + index.dependencies.neoforge);
  if (!index.dependencies?.neoforge) fail('dependencies.neoforge missing');
  if (!Array.isArray(index.files) || index.files.length === 0) fail('no files listed');

  const seen = new Set();
  for (const file of index.files || []) {
    if (!file.path?.startsWith('mods/') || !file.path.endsWith('.jar')) fail(`bad path ${file.path}`);
    if (seen.has(file.path)) fail(`duplicate path ${file.path}`);
    seen.add(file.path);
    if (!file.hashes?.sha1 || !file.hashes?.sha512) fail(`missing hashes for ${file.path}`);
    if (!Array.isArray(file.downloads) || !file.downloads.length) fail(`no downloads for ${file.path}`);
    for (const side of ['client', 'server']) {
      if (!['required', 'optional', 'unsupported'].includes(file.env?.[side])) {
        fail(`bad env.${side} for ${file.path}: ${file.env?.[side]}`);
      }
    }
  }
  ok(`${index.files.length} files, all paths unique and env flags valid`);

  if (offline) {
    summary(index, 0, 0);
    return finish();
  }

  fs.mkdirSync(CACHE, { recursive: true });
  let verified = 0;
  let bytes = 0;
  const queue = [...index.files];
  const workers = Array.from({ length: 8 }, async () => {
    while (queue.length) {
      const file = queue.shift();
      const name = file.path.slice('mods/'.length);
      const cached = path.join(CACHE, `${file.hashes.sha1}-${name}`);
      let data = null;
      if (fs.existsSync(cached)) {
        data = fs.readFileSync(cached);
        if (sha1(data) !== file.hashes.sha1) data = null; // stale cache entry
      }
      if (!data) {
        try {
          data = await download(file.downloads[0], cached);
        } catch (e) {
          fail(`${name}: ${e.message}`);
          continue;
        }
      }
      if (sha1(data) !== file.hashes.sha1) fail(`${name}: sha1 mismatch`);
      else if (sha512(data) !== file.hashes.sha512) fail(`${name}: sha512 mismatch`);
      else if (file.fileSize && data.length !== file.fileSize) fail(`${name}: size ${data.length} != ${file.fileSize}`);
      else {
        verified++;
        bytes += data.length;
      }
    }
  });
  await Promise.all(workers);
  ok(`downloaded and hash-verified ${verified}/${index.files.length} files (${(bytes / 1048576).toFixed(1)} MB)`);

  if (installDir) {
    fs.mkdirSync(installDir, { recursive: true });
    let installed = 0;
    for (const file of index.files) {
      if (file.env?.server === 'unsupported') continue; // client-only mod
      const name = file.path.slice('mods/'.length);
      const cached = path.join(CACHE, `${file.hashes.sha1}-${name}`);
      fs.copyFileSync(cached, path.join(installDir, name));
      installed++;
    }
    // bundled BotCraft jar override
    for (const jar of botcraftJars) {
      fs.writeFileSync(path.join(installDir, path.basename(jar)), entries.get(jar));
    }
    ok(`installed ${installed} server mods (+ BotCraft) into ${installDir}`);
  }

  summary(index, verified, bytes);
  return finish();
}

function summary(index, verified, bytes) {
  console.log('---');
  console.log(`files: ${index.files?.length ?? 0}, verified: ${verified}, bytes: ${bytes}`);
}

function finish() {
  if (errors.length) {
    console.error(`\n${errors.length} problem(s) found`);
    process.exitCode = 1;
  } else {
    console.log('\nPACK OK');
  }
}

main().catch((e) => {
  console.error(e.stack || e);
  process.exitCode = 1;
});
