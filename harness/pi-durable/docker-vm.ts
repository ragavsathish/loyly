// Minimal Docker + @earendil-works/pi-env container daemon shim.
// Drop-in sibling of gondolin-vm.ts speaking the exact same `serve --token <hex>`
// stdio framing protocol so @earendil-works/pi-env Connection + RemoteExecutionEnv
// route every Pi tool call (read, write, edit, bash, grep, find, ls) into a
// hardened Linux Docker container instead of a QEMU/libkrun Gondolin VM.
import { spawn, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { availableParallelism } from 'node:os';
import { basename, join, resolve } from 'node:path';
import { packagedDaemon } from '@earendil-works/pi-env';

function readManifestOciImage(manifestDir?: string): string | undefined {
  const dir = manifestDir?.trim();
  if (!dir) return undefined;
  const manifestPath = join(dir, 'manifest.json');
  if (!existsSync(manifestPath)) return undefined;
  try {
    const parsed = JSON.parse(readFileSync(manifestPath, 'utf8')) as {
      config?: { oci?: { image?: unknown } };
      oci?: { image?: unknown };
    };
    const img =
      (typeof parsed?.config?.oci?.image === 'string' && parsed.config.oci.image.trim()) ||
      (typeof parsed?.oci?.image === 'string' && parsed.oci.image.trim()) ||
      '';
    return img || undefined;
  } catch {
    return undefined;
  }
}

const GUEST_DAEMON = '/opt/pi-env/pi-env';
const GUEST_WORKSPACE = process.env.LOYLY_GUEST_WORKSPACE || '/workspace';
const defaultUser =
  typeof process.getuid === 'function' && typeof process.getgid === 'function'
    ? `${process.getuid()}:${process.getgid()}`
    : 'root';
const GUEST_USER = process.env.LOYLY_GUEST_USER?.trim() || defaultUser;
const DOCKER_IMAGE =
  process.env.LOYLY_DOCKER_IMAGE?.trim() ||
  readManifestOciImage(process.env.LOYLY_DOCKER_MANIFEST_DIR || process.env.GONDOLIN_GUEST_DIR) ||
  'node:22-alpine';

const [roomArg, ...daemonArgs] = process.argv.slice(2);
if (!roomArg || daemonArgs[0] !== 'serve') {
  process.stderr.write('usage: docker-vm.ts <room> serve --token <hex>\n');
  process.exit(2);
}
const room = resolve(roomArg);
if (!existsSync(room)) {
  process.stderr.write(`docker-vm: room directory does not exist: ${room}\n`);
  process.exit(2);
}

const readonlyInputs = process.env.LOYLY_ROOM_READONLY_INPUTS === '1';
if (readonlyInputs) {
  for (const sub of ['impl', 'plan']) {
    const subPath = join(room, sub);
    if (!existsSync(subPath)) {
      process.stderr.write(`docker-vm: missing readonly input directory: ${subPath}\n`);
      process.exit(2);
    }
  }
}

const allowedList: string[] = process.env.LOYLY_ALLOWED_HOSTS
  ? (JSON.parse(process.env.LOYLY_ALLOWED_HOSTS) as string[])
  : [];

const dockerNetwork =
  process.env.LOYLY_DOCKER_NETWORK?.trim() || (allowedList.length === 0 ? 'none' : 'bridge');

const hostCpus = Math.max(1, availableParallelism());
const vmMemory = process.env.LOYLY_VM_MEMORY?.trim() || '4G';
const vmCpusRaw = process.env.LOYLY_VM_CPUS?.trim() || String(Math.min(4, hostCpus));
const pidsLimit = process.env.LOYLY_DOCKER_PIDS_LIMIT?.trim() || '512';
if (!/^[1-9]\d*[KMGT]?$/i.test(vmMemory)) {
  process.stderr.write(`docker-vm: invalid LOYLY_VM_MEMORY=${vmMemory}\n`);
  process.exit(2);
}
if (!/^[1-9]\d*$/.test(vmCpusRaw)) {
  process.stderr.write(`docker-vm: invalid LOYLY_VM_CPUS=${vmCpusRaw}\n`);
  process.exit(2);
}
if (!/^[1-9]\d*$/.test(pidsLimit)) {
  process.stderr.write(`docker-vm: invalid LOYLY_DOCKER_PIDS_LIMIT=${pidsLimit}\n`);
  process.exit(2);
}
const vmCpus = String(Math.min(Number(vmCpusRaw), hostCpus));

const dockerMem = vmMemory.toLowerCase();
const capDrop = process.env.LOYLY_DOCKER_CAP_DROP?.trim() ?? 'ALL';
const isRootUser = GUEST_USER === 'root' || GUEST_USER === '0' || GUEST_USER.startsWith('0:');
const readOnlyRoot = process.env.LOYLY_DOCKER_READ_ONLY === '1';

const hostArch = process.arch === 'arm64' ? 'arm64' : 'x64';
const daemonPath = packagedDaemon({ platform: 'linux', arch: hostArch });

const safeTag =
  basename(room)
    .toLowerCase()
    .replace(/[^a-z0-9_.-]+/g, '-')
    .replace(/^[^a-z0-9]+|[^a-z0-9]+$/g, '')
    .slice(0, 28) || 'room';
const containerName = `loyly-pienv-${safeTag}-${randomBytes(4).toString('hex')}`;

const dockerArgs: string[] = [
  'run',
  '--rm',
  '-i',
  '--init',
  '--name',
  containerName,
  '--network',
  dockerNetwork,
  '--memory',
  dockerMem,
  '--cpus',
  vmCpus,
  '--pids-limit',
  pidsLimit,
  '--security-opt',
  'no-new-privileges:true',
  '--user',
  GUEST_USER,
  '--workdir',
  GUEST_WORKSPACE,
  ...(capDrop && capDrop.toLowerCase() !== 'none'
    ? [
        '--cap-drop',
        capDrop,
        ...(isRootUser && capDrop.toUpperCase() === 'ALL'
          ? ['--cap-add', 'DAC_OVERRIDE', '--cap-add', 'FOWNER', '--cap-add', 'CHOWN']
          : []),
      ]
    : []),
  ...(readOnlyRoot ? ['--read-only', '--tmpfs', '/tmp:rw,exec,size=256m'] : []),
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

const child = spawn('docker', dockerArgs, {
  stdio: ['inherit', 'inherit', 'inherit'],
});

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
  process.stderr.write(`docker-vm: ${error.message}\n`);
  forceRemoveContainer();
  process.exit(1);
});

child.on('exit', (code, signal) => {
  if (signal) {
    forceRemoveContainer();
    process.exit(128);
  }
  process.exit(code ?? 1);
});
