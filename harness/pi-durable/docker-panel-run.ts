// Parallel Docker specialist panel runner.
// Launches each specialist check from a pinned grading panel plan concurrently
// inside its own hardened, network-isolated Docker container (`--network none`,
// `--cap-drop ALL`, `--security-opt no-new-privileges:true`, read-only
// `/candidate` and `/worker` mounts, private writable `/out`), attaches a
// bound `Docker container execution receipt` to each Allure result, and writes
// the `loyly.panel-vm-run.v1` manifest verified by `loyly.panel-vm`.
import { spawn, spawnSync } from 'node:child_process';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import {
  existsSync,
  lstatSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  writeFileSync,
} from 'node:fs';
import { availableParallelism } from 'node:os';
import { dirname, isAbsolute, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const DEFAULT_HERE = dirname(fileURLToPath(import.meta.url));
const LEGACY_PANEL_PLAN = 'loyly.grading-panel-plan.v1';
const PANEL_VM_RUN = 'loyly.panel-vm-run.v1';
const DEFAULT_PANEL_PLAN = 'booking-core.panel.json';

interface LegacyWorker {
  id: string;
  script: string;
  tool: string;
  item: string;
}

const LEGACY_WORKERS: LegacyWorker[] = [
  { id: 'browser', script: 'panel-browser.mjs', tool: 'Playwright', item: '01-003' },
  { id: 'protocol', script: 'panel-protocol.mjs', tool: 'Node.js', item: '01-010' },
  { id: 'telemetry', script: 'panel-telemetry.mjs', tool: 'OpenTelemetry', item: '01-003' },
];

interface WorkerDescriptor {
  id: string;
  script: string;
  tool: string;
  item: string;
  technique: string;
  feature: string;
  probe?: Record<string, unknown>;
}

interface BundleInfo {
  root: string;
  sha256: string | null;
}

interface ProducerRow {
  id: string;
  tool: string;
  item: string;
  status: string;
  result: string;
  start: number;
  stop: number;
  started: number;
  stopped: number;
  image_digest: string;
  execution_receipt_sha256: string;
  files: Record<string, string>;
}

function sha256(bytes: Buffer | string): string {
  return createHash('sha256').update(bytes).digest('hex');
}

function fileSha(filePath: string): string {
  return sha256(readFileSync(filePath));
}

function treeDigest(root: string, prefix: string): string {
  const digest = createHash('sha256');
  const walk = (dir: string, current: string) => {
    for (const name of readdirSync(dir).sort()) {
      const target = join(dir, name);
      const relative = `${current}/${name}`;
      const st = lstatSync(target);
      if (st.isDirectory()) {
        walk(target, relative);
      } else if (st.isFile()) {
        digest.update(relative);
        digest.update('\0');
        digest.update(String(st.mode & 0o777));
        digest.update('\0');
        digest.update(readFileSync(target));
        digest.update('\0');
      } else {
        throw new Error(`candidate or bundle has a symlink or special file: ${relative}`);
      }
    }
  };
  walk(root, prefix);
  return digest.digest('hex');
}

function parseCliArgs(argv: string[]): {
  original: string;
  image: string;
  out: string;
  planFile?: string;
  piDurable?: string;
} {
  const values: Record<string, string> = {};
  for (let i = 0; i < argv.length; i++) {
    const flag = argv[i];
    if (!flag?.startsWith('--')) {
      throw new Error(`unexpected argument: ${flag ?? ''}`);
    }
    const next = argv[i + 1];
    if (next === undefined || next.startsWith('--')) {
      throw new Error(`missing value for ${flag}`);
    }
    values[flag.slice(2)] = next;
    i++;
  }
  const original = values['original'];
  const image = values['image'];
  const out = values['out'];
  if (!original || !image || !out) {
    throw new Error(
      'usage: docker-panel-run.ts --original <scratch> --image <image-dir> --out <out-dir> [--plan-file <plan>] [--pi-durable <dir>]',
    );
  }
  return {
    original,
    image,
    out,
    ...(values['plan-file'] ? { planFile: values['plan-file'] } : {}),
    ...(values['pi-durable'] ? { piDurable: values['pi-durable'] } : {}),
  };
}

function resolveDockerImage(imageDir: string): {
  imageDigest: string;
  dockerImage: string;
} {
  const manifestPath = join(imageDir, 'manifest.json');
  if (!existsSync(manifestPath)) {
    throw new Error(`panel image manifest missing: ${manifestPath}`);
  }
  const imageDigest = `sha256:${fileSha(manifestPath)}`;
  const parsed = JSON.parse(readFileSync(manifestPath, 'utf8')) as {
    config?: { oci?: { image?: unknown } };
    oci?: { image?: unknown };
  };
  const fromManifest =
    (typeof parsed?.config?.oci?.image === 'string' && parsed.config.oci.image.trim()) ||
    (typeof parsed?.oci?.image === 'string' && parsed.oci.image.trim()) ||
    '';
  const dockerImage =
    process.env.LOYLY_PANEL_DOCKER_IMAGE?.trim() ||
    process.env.LOYLY_DOCKER_IMAGE?.trim() ||
    fromManifest ||
    'node:22-alpine';
  const inspect = spawnSync('docker', ['image', 'inspect', dockerImage], {
    encoding: 'utf8',
    stdio: ['ignore', 'ignore', 'pipe'],
  });
  if (inspect.status !== 0) {
    throw new Error(
      `panel Docker image not available locally (${dockerImage}): ${(inspect.stderr || '').trim()}`,
    );
  }
  return { imageDigest, dockerImage };
}

function runBinding(original: string): { source_commit: string; candidate_sha256: string } {
  const inputPath = join(original, 'score-input.json');
  if (existsSync(inputPath)) {
    return JSON.parse(readFileSync(inputPath, 'utf8')) as {
      source_commit: string;
      candidate_sha256: string;
    };
  }
  const cut = join(original, 'cut', 'project');
  const git = spawnSync('git', ['-C', cut, 'rev-parse', 'HEAD'], { encoding: 'utf8' });
  if (git.status !== 0 || !/^[0-9a-f]{40}$/.test(git.stdout.trim())) {
    throw new Error('panel needs a pinned source cut');
  }
  return {
    source_commit: git.stdout.trim(),
    candidate_sha256: treeDigest(join(original, 'fenced-room', 'impl'), 'impl'),
  };
}

function scoreDigest(original: string): string | null {
  const inputPath = join(original, 'score-input.json');
  if (!existsSync(inputPath)) return null;
  const input = JSON.parse(readFileSync(inputPath, 'utf8')) as { score_cycle?: string };
  const cycle = input.score_cycle ?? '02';
  if (!/^\d\d$/.test(cycle)) {
    throw new Error(`bound score cycle is invalid: ${cycle}`);
  }
  const scorePath = join(original, 'instrument', 'harness', 'cycles', cycle, 'scores.json');
  return existsSync(scorePath) ? fileSha(scorePath) : null;
}

function workerBundle(plan: Record<string, unknown>, here: string): BundleInfo {
  if (plan['schema'] === LEGACY_PANEL_PLAN) {
    return { root: here, sha256: null };
  }
  const bundle = plan['bundle'] as { path?: string; sha256?: string } | undefined;
  if (
    plan['schema'] !== 'harness.grading-panel-plan.v2' ||
    !bundle?.path ||
    !/^[a-z][a-z0-9/-]*$/.test(bundle.path) ||
    !bundle.sha256 ||
    !/^[0-9a-f]{64}$/.test(bundle.sha256)
  ) {
    throw new Error('panel needs a pinned project worker bundle');
  }
  const root = join(here, bundle.path);
  if (treeDigest(root, 'bundle') !== bundle.sha256) {
    throw new Error('project worker bundle differs from the panel plan');
  }
  return { root, sha256: bundle.sha256 };
}

function specialistWorkers(plan: Record<string, unknown>, bundle: BundleInfo): WorkerDescriptor[] {
  const rawChecks = (plan['checks'] as Array<Record<string, unknown>> | undefined) ?? [];
  const checks = rawChecks.filter((check) => check['source'] === 'specialist');
  if (!checks.length || new Set(checks.map((c) => c['id'])).size !== checks.length) {
    throw new Error('panel needs unique specialist checks');
  }
  return checks.map((check) => {
    const id = String(check['id'] ?? '');
    const legacy =
      plan['schema'] === LEGACY_PANEL_PLAN
        ? LEGACY_WORKERS.find((row) => row.id === id)
        : undefined;
    const explicitScript = typeof check['script'] === 'string' ? check['script'] : undefined;
    const script = explicitScript ?? legacy?.script;
    const items = Array.isArray(check['items']) ? (check['items'] as string[]) : [];
    const tool = String(check['tool'] ?? '');
    if (
      !script ||
      !/^[a-z][a-z0-9-]*\.mjs$/.test(script) ||
      !existsSync(join(bundle.root, script)) ||
      !lstatSync(join(bundle.root, script)).isFile() ||
      items.length !== 1 ||
      (!explicitScript && (!legacy || legacy.tool !== tool || legacy.item !== items[0]))
    ) {
      throw new Error(`${id}: specialist script or item differs from the panel plan`);
    }
    const probe = check['probe'] as Record<string, unknown> | undefined;
    return {
      id,
      script,
      tool,
      item: items[0]!,
      technique: String(check['technique'] ?? ''),
      feature: String(check['feature'] ?? plan['feature'] ?? ''),
      ...(probe ? { probe } : {}),
    };
  });
}

function parseResources(): { memory: string; cpus: string; pidsLimit: string; timeoutMs: number } {
  const hostCpus = Math.max(1, availableParallelism());
  const memory =
    process.env.LOYLY_PANEL_VM_MEMORY?.trim() || process.env.LOYLY_VM_MEMORY?.trim() || '2G';
  const cpusRaw =
    process.env.LOYLY_PANEL_VM_CPUS?.trim() ||
    process.env.LOYLY_VM_CPUS?.trim() ||
    String(Math.min(2, hostCpus));
  const pidsLimit = process.env.LOYLY_DOCKER_PIDS_LIMIT?.trim() || '512';
  const timeoutRaw = process.env.LOYLY_PANEL_TIMEOUT_MS?.trim() || '180000';
  if (!/^[1-9]\d*[KMGT]?$/i.test(memory)) {
    throw new Error(`docker-panel: invalid memory limit ${memory}`);
  }
  if (!/^[1-9]\d*$/.test(cpusRaw)) {
    throw new Error(`docker-panel: invalid CPU limit ${cpusRaw}`);
  }
  if (!/^[1-9]\d*$/.test(pidsLimit)) {
    throw new Error(`docker-panel: invalid pids limit ${pidsLimit}`);
  }
  if (!/^[1-9]\d*$/.test(timeoutRaw)) {
    throw new Error(`docker-panel: invalid timeout ${timeoutRaw}`);
  }
  return {
    memory: memory.toLowerCase(),
    cpus: String(Math.min(Number(cpusRaw), hostCpus)),
    pidsLimit,
    timeoutMs: Number(timeoutRaw),
  };
}

const activeContainers = new Set<string>();

function cleanupContainers() {
  for (const name of [...activeContainers]) {
    spawnSync('docker', ['rm', '-f', name], { stdio: 'ignore' });
    activeContainers.delete(name);
  }
}

process.once('SIGTERM', () => {
  cleanupContainers();
  process.exit(143);
});
process.once('SIGINT', () => {
  cleanupContainers();
  process.exit(130);
});

async function runWorker(opts: {
  worker: WorkerDescriptor;
  bundle: BundleInfo;
  here: string;
  dockerImage: string;
  imageDigest: string;
  candidate: string;
  out: string;
  candidateSha256: string;
  resources: { memory: string; cpus: string; pidsLimit: string; timeoutMs: number };
}): Promise<ProducerRow> {
  const { worker, bundle, here, dockerImage, imageDigest, candidate, out, candidateSha256, resources } = opts;
  const dir = join(out, worker.id);
  mkdirSync(dir, { recursive: true });
  writeFileSync(
    join(dir, 'config.json'),
    JSON.stringify({
      candidate_sha256: candidateSha256,
      source_files_sha256: candidateSha256,
      item: worker.item,
      feature: worker.feature,
      tool: worker.tool,
      technique: worker.technique,
      ...(worker.probe ? { probe: worker.probe } : {}),
    }),
  );

  const safeId =
    worker.id
      .toLowerCase()
      .replace(/[^a-z0-9_.-]+/g, '-')
      .replace(/^[^a-z0-9]+|[^a-z0-9]+$/g, '')
      .slice(0, 24) || 'worker';
  const containerName = `loyly-panel-${safeId}-${randomBytes(4).toString('hex')}`;
  const guestUser =
    typeof process.getuid === 'function' && typeof process.getgid === 'function'
      ? `${process.getuid()}:${process.getgid()}`
      : 'root';
  const isRootUser = guestUser === 'root' || guestUser === '0' || guestUser.startsWith('0:');
  const nodePath = bundle.sha256
    ? '/worker/node_modules:/harness/node_modules'
    : '/worker/node_modules';

  const dockerArgs: string[] = [
    'run',
    '--rm',
    '--init',
    '--name',
    containerName,
    '--network',
    'none',
    '--memory',
    resources.memory,
    '--cpus',
    resources.cpus,
    '--pids-limit',
    resources.pidsLimit,
    '--security-opt',
    'no-new-privileges:true',
    '--cap-drop',
    'ALL',
    ...(isRootUser ? ['--cap-add', 'DAC_OVERRIDE', '--cap-add', 'FOWNER', '--cap-add', 'CHOWN'] : []),
    '--user',
    guestUser,
    '-e',
    `NODE_PATH=${nodePath}`,
    '-e',
    'HOME=/tmp',
    '-v',
    `${candidate}:/candidate:ro`,
    ...(bundle.sha256 ? ['-v', `${here}:/harness:ro`] : []),
    '-v',
    `${bundle.root}:/worker:ro`,
    '-v',
    `${dir}:/out:rw`,
    dockerImage,
    'node',
    `/worker/${worker.script}`,
  ];

  const started = Date.now();
  activeContainers.add(containerName);
  const stdoutChunks: Buffer[] = [];
  const stderrChunks: Buffer[] = [];
  let timedOut = false;

  const exitCode = await new Promise<number>((done, fail) => {
    const child = spawn('docker', dockerArgs, {
      cwd: here,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    const timer = setTimeout(() => {
      timedOut = true;
      child.kill('SIGTERM');
      spawnSync('docker', ['rm', '-f', containerName], { stdio: 'ignore' });
    }, resources.timeoutMs);
    child.stdout.on('data', (chunk: Buffer) => stdoutChunks.push(chunk));
    child.stderr.on('data', (chunk: Buffer) => stderrChunks.push(chunk));
    child.on('error', (error) => {
      clearTimeout(timer);
      fail(error);
    });
    child.on('close', (code) => {
      clearTimeout(timer);
      done(code ?? 1);
    });
  }).finally(() => {
    activeContainers.delete(containerName);
  });

  const stopped = Date.now();
  writeFileSync(join(dir, 'vm-stdout.log'), Buffer.concat(stdoutChunks));
  writeFileSync(join(dir, 'vm-stderr.log'), Buffer.concat(stderrChunks));

  if (timedOut) {
    throw new Error(`${worker.id}: Docker panel container timed out after ${resources.timeoutMs}ms`);
  }

  const resultFiles = readdirSync(dir).filter((name) =>
    /^[0-9a-f-]{36}-result\.json$/i.test(name),
  );
  if (resultFiles.length !== 1) {
    throw new Error(
      `${worker.id}: Docker container exited ${exitCode} without one Allure result: ${Buffer.concat(stderrChunks).toString()}`,
    );
  }
  const resultFile = resultFiles[0]!;
  const result = JSON.parse(readFileSync(join(dir, resultFile), 'utf8')) as {
    uuid: string;
    status: string;
    stage: string;
    start: number;
    stop: number;
    attachments?: Array<{ name: string; source: string; type: string }>;
  };

  const cljcValidator = join(here, '..', 'loyly-clj', 'src', 'loyly', 'runtime_profile_evidence.cljc');
  const validatorPath = existsSync(cljcValidator)
    ? cljcValidator
    : join(here, 'runtime-profile-evidence.mjs');
  const packageLock = join(here, 'package-lock.json');

  const receiptName = `${randomUUID()}-attachment.receipt.json`;
  const receipt: Record<string, unknown> = {
    schema: 'loyly.panel-vm-execution.v1',
    worker: worker.id,
    candidate_sha256: candidateSha256,
    imageDigest,
    image_manifest_sha256: imageDigest.slice(7),
    oci_image: dockerImage,
    worker_script_sha256: fileSha(join(bundle.root, worker.script)),
    ...(bundle.sha256 ? { worker_bundle_sha256: bundle.sha256 } : {}),
    worker_support_sha256: fileSha(join(here, 'panel-candidate.mjs')),
    ...(existsSync(packageLock) ? { package_lock_sha256: fileSha(packageLock) } : {}),
    ...(worker.id === 'telemetry' && existsSync(join(here, 'panel-otel-instrumentation.mjs'))
      ? { instrumentation_sha256: fileSha(join(here, 'panel-otel-instrumentation.mjs')) }
      : {}),
    ...(!bundle.sha256 && worker.script === 'panel-runtime.mjs'
      ? {
          profile_validator_sha256: fileSha(validatorPath),
          profile_otel_schema_sha256: fileSha(join(here, 'panel-otel-metrics.schema.json')),
        }
      : {}),
    vm_exit_code: exitCode,
    isolation: 'docker-container',
    mounts: { candidate: 'read-only', worker: 'read-only', output: 'read-write' },
    network: 'none',
    started,
    stopped,
    command: ['node', `/worker/${worker.script}`],
  };

  writeFileSync(join(dir, receiptName), `${JSON.stringify(receipt, null, 2)}\n`);
  result.attachments ??= [];
  result.attachments.push({
    name: 'Docker container execution receipt',
    source: receiptName,
    type: 'application/json',
  });
  writeFileSync(join(dir, resultFile), `${JSON.stringify(result, null, 2)}\n`);

  const files = [resultFile, ...result.attachments.map((attachment) => attachment.source)];
  const hashes = Object.fromEntries(files.map((name) => [name, fileSha(join(dir, name))]));

  return {
    id: worker.id,
    tool: worker.tool,
    item: `@item-${worker.item}`,
    status: result.status,
    result: resultFile,
    start: result.start,
    stop: result.stop,
    started,
    stopped,
    image_digest: imageDigest,
    execution_receipt_sha256: hashes[receiptName]!,
    files: hashes,
  };
}

async function main() {
  const cli = parseCliArgs(process.argv.slice(2));
  const original = resolve(cli.original);
  const image = resolve(cli.image);
  const out = resolve(cli.out);
  const here = resolve(cli.piDurable ?? DEFAULT_HERE);
  const planPath = cli.planFile
    ? isAbsolute(cli.planFile)
      ? cli.planFile
      : join(here, cli.planFile)
    : join(here, DEFAULT_PANEL_PLAN);

  if (existsSync(out)) {
    throw new Error(`panel VM output already exists: ${out}`);
  }

  const { imageDigest, dockerImage } = resolveDockerImage(image);
  const scoreInput = runBinding(original);
  const candidate = join(original, 'fenced-room', 'impl');
  const candidateSha256 = treeDigest(candidate, 'impl');
  if (candidateSha256 !== scoreInput.candidate_sha256) {
    throw new Error('candidate differs from the scored cut');
  }
  const scoreSha256 = scoreDigest(original);
  const schemaFile = join(here, 'allure-lifecycle-result.schema.json');
  const plan = JSON.parse(readFileSync(planPath, 'utf8')) as Record<string, unknown>;
  const bundle = workerBundle(plan, here);
  const workers = specialistWorkers(plan, bundle);
  const resources = parseResources();

  mkdirSync(out, { recursive: true });
  const settled = await Promise.allSettled(
    workers.map((worker) =>
      runWorker({
        worker,
        bundle,
        here,
        dockerImage,
        imageDigest,
        candidate,
        out,
        candidateSha256,
        resources,
      }),
    ),
  );

  const failures = settled
    .filter((row): row is PromiseRejectedResult => row.status === 'rejected')
    .map((row) => String(row.reason));
  if (failures.length > 0) {
    throw new Error(`Docker panel worker failed: ${failures.join('; ')}`);
  }

  const producers = settled
    .filter((row): row is PromiseFulfilledResult<ProducerRow> => row.status === 'fulfilled')
    .map((row) => row.value);

  const overlap =
    Math.min(...producers.map((row) => row.stopped)) -
    Math.max(...producers.map((row) => row.started));
  if (overlap <= 0) {
    throw new Error(`panel Docker containers did not overlap (overlap=${overlap}ms)`);
  }
  if (scoreDigest(original) !== scoreSha256) {
    throw new Error('score changed during Docker panel grading');
  }

  const manifest: Record<string, unknown> = {
    schema: PANEL_VM_RUN,
    source_commit: scoreInput.source_commit,
    candidate_sha256: candidateSha256,
    original_score_sha256: scoreSha256,
    allure_schema_sha256: fileSha(schemaFile),
    plan_sha256: fileSha(planPath),
    image_digest: imageDigest,
    worker_support_sha256: fileSha(join(here, 'panel-candidate.mjs')),
    ...(bundle.sha256 ? { worker_bundle_sha256: bundle.sha256 } : {}),
    parallel_overlap_ms: overlap,
    original_score_unchanged: true,
    score_state: scoreSha256 ? 'filed' : 'pre-score',
    producers,
  };

  writeFileSync(join(out, 'manifest.json'), `${JSON.stringify(manifest, null, 2)}\n`);
  process.stdout.write(
    `${JSON.stringify({
      out,
      image_digest: imageDigest,
      oci_image: dockerImage,
      parallel_overlap_ms: overlap,
      workers: producers.map((p) => ({ id: p.id, status: p.status })),
    })}\n`,
  );
}

main().catch((error) => {
  cleanupContainers();
  process.stderr.write(`docker-panel-run: ${error instanceof Error ? error.message : String(error)}\n`);
  process.exit(1);
});
