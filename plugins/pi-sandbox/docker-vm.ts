// Minimal plain-TS Docker + @earendil-works/pi-env container daemon shim.
// Drop-in sibling of gondolin-vm.ts speaking `serve --token <hex>` over stdio.
import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { packagedDaemon } from '@earendil-works/pi-env';
import {
  dockerHardeningArgs,
  parseDockerCapAdd,
  parseDockerResources,
  readManifestOciImage,
  resolveGuestUser,
  safeContainerTag,
} from './docker-ops.ts';

function fail(msg: string, code = 2): never {
  process.stderr.write(`${msg}\n`);
  process.exit(code);
}

const env = process.env;
const GUEST_DAEMON = '/opt/pi-env/pi-env';
const GUEST_WORKSPACE = env.LOYLY_GUEST_WORKSPACE?.trim() || '/workspace';
const GUEST_USER = resolveGuestUser(env.LOYLY_GUEST_USER);
const DOCKER_IMAGE =
  env.LOYLY_DOCKER_IMAGE?.trim() ||
  readManifestOciImage(env.LOYLY_DOCKER_MANIFEST_DIR?.trim() || env.GONDOLIN_GUEST_DIR?.trim()) ||
  'node:22-alpine';

const [roomArg, ...daemonArgs] = process.argv.slice(2);
if (!roomArg || daemonArgs[0] !== 'serve') {
  fail('usage: docker-vm.ts <room> serve --token <hex>');
}

const room = resolve(roomArg);
if (!existsSync(room)) fail(`docker-vm: room directory does not exist: ${room}`);

const readonlyInputs = env.LOYLY_ROOM_READONLY_INPUTS === '1';
if (readonlyInputs) {
  for (const sub of ['impl', 'plan']) {
    const subPath = join(room, sub);
    if (!existsSync(subPath)) fail(`docker-vm: missing readonly input directory: ${subPath}`);
  }
}

const allowedHosts: unknown[] = env.LOYLY_ALLOWED_HOSTS?.trim() ? JSON.parse(env.LOYLY_ALLOWED_HOSTS) : [];
const network = env.LOYLY_DOCKER_NETWORK?.trim() || (allowedHosts.length === 0 ? 'none' : 'bridge');

let resources: ReturnType<typeof parseDockerResources>;
let capAdd: string[];
try {
  resources = parseDockerResources({
    prefix: 'docker-vm',
    memory: env.LOYLY_VM_MEMORY,
    cpus: env.LOYLY_VM_CPUS,
    pidsLimit: env.LOYLY_DOCKER_PIDS_LIMIT,
    defaultMemory: '4G',
    defaultCpus: 4,
  });
  capAdd = parseDockerCapAdd(env.LOYLY_DOCKER_CAP_ADD);
} catch (err) {
  fail(err instanceof Error ? err.message : String(err));
}

const daemonPath = packagedDaemon({ platform: 'linux', arch: process.arch === 'arm64' ? 'arm64' : 'x64' });
const containerName = `loyly-pienv-${safeContainerTag({ raw: basename(room), maxLen: 28, fallback: 'room' })}-${randomBytes(4).toString('hex')}`;
const dockerArgs = dockerHardeningArgs({
  containerName,
  network,
  memory: resources.memory,
  cpus: resources.cpus,
  pidsLimit: resources.pidsLimit,
  user: GUEST_USER,
  interactive: true,
  workdir: GUEST_WORKSPACE,
  capDrop: env.LOYLY_DOCKER_CAP_DROP?.trim() ?? 'ALL',
  capAdd,
  readOnlyRoot: env.LOYLY_DOCKER_READ_ONLY === '1',
});

dockerArgs.push('-v', `${room}:${GUEST_WORKSPACE}:rw`);
if (readonlyInputs) {
  dockerArgs.push('-v', `${join(room, 'impl')}:${GUEST_WORKSPACE}/impl:ro`, '-v', `${join(room, 'plan')}:${GUEST_WORKSPACE}/plan:ro`);
}
dockerArgs.push('-v', `${daemonPath}:${GUEST_DAEMON}:ro`, DOCKER_IMAGE, GUEST_DAEMON, ...daemonArgs);

const child = spawn('docker', dockerArgs, { stdio: ['inherit', 'inherit', 'inherit'] });
let cleaning = false;
const forceRemove = () => {
  if (cleaning) return;
  cleaning = true;
  spawnSync('docker', ['rm', '-f', containerName], { stdio: 'ignore' });
};
const shutdown = (code: number) => {
  child.kill('SIGTERM');
  forceRemove();
  process.exit(code);
};

process.once('SIGTERM', () => shutdown(143));
process.once('SIGINT', () => shutdown(130));
child.on('error', (error) => {
  forceRemove();
  fail(`docker-vm: ${error.message}`, 1);
});
child.on('exit', (code, signal) => {
  if (signal) {
    forceRemove();
    process.exit(128);
  }
  process.exit(code ?? 1);
});
