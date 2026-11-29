// Minimal Docker + @earendil-works/pi-env container daemon shim.
// Drop-in sibling of gondolin-vm.ts speaking the exact same `serve --token <hex>`
// stdio framing protocol so @earendil-works/pi-env Connection + RemoteExecutionEnv
// route every Pi tool call into a hardened Linux Docker container.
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
} from './docker-common.ts';

function fail(msg: string, code = 2): never {
  process.stderr.write(`${msg}\n`);
  process.exit(code);
}

const GUEST_DAEMON = '/opt/pi-env/pi-env';
const GUEST_WORKSPACE = process.env.LOYLY_GUEST_WORKSPACE || '/workspace';
const GUEST_USER = resolveGuestUser(process.env.LOYLY_GUEST_USER);
const DOCKER_IMAGE =
  process.env.LOYLY_DOCKER_IMAGE?.trim() ||
  readManifestOciImage(process.env.LOYLY_DOCKER_MANIFEST_DIR || process.env.GONDOLIN_GUEST_DIR) ||
  'node:22-alpine';

const [roomArg, ...daemonArgs] = process.argv.slice(2);
if (!roomArg || daemonArgs[0] !== 'serve') {
  fail('usage: docker-vm.ts <room> serve --token <hex>');
}
const room = resolve(roomArg);
if (!existsSync(room)) fail(`docker-vm: room directory does not exist: ${room}`);

const readonlyInputs = process.env.LOYLY_ROOM_READONLY_INPUTS === '1';
if (readonlyInputs) {
  for (const sub of ['impl', 'plan']) {
    const subPath = join(room, sub);
    if (!existsSync(subPath)) fail(`docker-vm: missing readonly input directory: ${subPath}`);
  }
}

const allowedList: string[] = process.env.LOYLY_ALLOWED_HOSTS
  ? (JSON.parse(process.env.LOYLY_ALLOWED_HOSTS) as string[])
  : [];
const dockerNetwork =
  process.env.LOYLY_DOCKER_NETWORK?.trim() || (allowedList.length === 0 ? 'none' : 'bridge');

let resources: { memory: string; cpus: string; pidsLimit: string };
try {
  resources = parseDockerResources({
    prefix: 'docker-vm',
    memory: process.env.LOYLY_VM_MEMORY,
    cpus: process.env.LOYLY_VM_CPUS,
    pidsLimit: process.env.LOYLY_DOCKER_PIDS_LIMIT,
    defaultMemory: '4G',
    defaultCpus: 4,
  });
} catch (error) {
  fail(error instanceof Error ? error.message : String(error));
}

let capAdd: string[];
try {
  capAdd = parseDockerCapAdd(process.env.LOYLY_DOCKER_CAP_ADD);
} catch (error) {
  fail(error instanceof Error ? error.message : String(error));
}

const daemonPath = packagedDaemon({
  platform: 'linux',
  arch: process.arch === 'arm64' ? 'arm64' : 'x64',
});
const containerName = `loyly-pienv-${safeContainerTag(basename(room), 28, 'room')}-${randomBytes(4).toString('hex')}`;

const dockerArgs: string[] = [
  ...dockerHardeningArgs({
    containerName,
    network: dockerNetwork,
    ...resources,
    user: GUEST_USER,
    interactive: true,
    workdir: GUEST_WORKSPACE,
    capDrop: process.env.LOYLY_DOCKER_CAP_DROP?.trim() ?? 'ALL',
    capAdd,
    readOnlyRoot: process.env.LOYLY_DOCKER_READ_ONLY === '1',
  }),
  '-v',
  `${room}:${GUEST_WORKSPACE}:rw`,
  ...(readonlyInputs
    ? [
        '-v',
        `${join(room, 'impl')}:${GUEST_WORKSPACE}/impl:ro`,
        '-v',
        `${join(room, 'plan')}:${GUEST_WORKSPACE}/plan:ro`,
      ]
    : []),
  '-v',
  `${daemonPath}:${GUEST_DAEMON}:ro`,
  DOCKER_IMAGE,
  GUEST_DAEMON,
  ...daemonArgs,
];

const child = spawn('docker', dockerArgs, { stdio: ['inherit', 'inherit', 'inherit'] });

let cleaning = false;
function forceRemoveContainer() {
  if (cleaning) return;
  cleaning = true;
  spawnSync('docker', ['rm', '-f', containerName], { stdio: 'ignore' });
}

function shutdown(code: number) {
  child.kill('SIGTERM');
  forceRemoveContainer();
  process.exit(code);
}

process.once('SIGTERM', () => shutdown(143));
process.once('SIGINT', () => shutdown(130));
child.on('error', (error) => {
  forceRemoveContainer();
  fail(`docker-vm: ${error.message}`, 1);
});
child.on('exit', (code, signal) => {
  if (signal) {
    forceRemoveContainer();
    process.exit(128);
  }
  process.exit(code ?? 1);
});
