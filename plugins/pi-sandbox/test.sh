#!/usr/bin/env bash
set -euo pipefail
DIR="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$DIR/../.." && pwd)"
node --input-type=module -e "
import fs from 'node:fs';
import { pathToFileURL } from 'node:url';
const ops = await import(pathToFileURL('$DIR/docker-ops.ts').href);
const res = ops.parseDockerResources({ prefix: 'test', memory: '2G', cpus: '2', defaultMemory: '4G', defaultCpus: 4 });
if (res.memory !== '2g' || res.pidsLimit !== '512') throw new Error('bad resources');
const args = ops.dockerHardeningArgs({
  containerName: 'loyly-test', network: 'none', memory: res.memory, cpus: res.cpus,
  pidsLimit: res.pidsLimit, user: '1000:1000', interactive: true, workdir: '/workspace',
  capDrop: 'ALL', readOnlyRoot: true,
});
for (const expected of ['--network', 'none', '--cap-drop', 'ALL', '--read-only', 'no-new-privileges:true']) {
  if (!args.includes(expected)) throw new Error('missing hardening flag: ' + expected);
}
if (ops.safeContainerTag({ raw: 'My Room/01!', maxLen: 28, fallback: 'room' }) !== 'my-room-01') throw new Error('bad container tag');
const extSrc = fs.readFileSync('$DIR/pi-docker-extension.ts', 'utf8');
if (extSrc.includes('squint-cljs') || extSrc.includes('docker-common.mjs')) {
  throw new Error('pi-docker-extension.ts still references Squint double-layer');
}
if (fs.existsSync('$REPO/harness/pi-durable/pi-builder-extension.ts')) {
  throw new Error('pi-builder-extension.ts should be deleted');
}
console.log('  ok    @simplify-003 (plain-TS Pi sandbox hardening & decoupling)');
console.log('pi-sandbox plugin OK (1/1)');
"
