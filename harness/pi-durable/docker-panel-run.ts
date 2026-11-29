// Parallel Docker specialist panel runner.
// Receives a pre-resolved execution plan from `loyly.panel-vm` via `--plan-json`,
// launches each specialist check concurrently inside its own hardened,
// network-isolated Docker container (`--network none`, `--cap-drop ALL`,
// `--security-opt no-new-privileges:true`, read-only `/candidate` and `/worker`,
// private writable `/out`), attaches a bound `Docker container execution receipt`
// to each Allure result, and writes the `loyly.panel-vm-run.v1` manifest.
import { spawn, spawnSync } from 'node:child_process';
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { parseArgs } from 'node:util';
import {
  dockerHardeningArgs,
  parseDockerResources,
  readManifestOciImage,
  resolveGuestUser,
  safeContainerTag,
} from './docker-common.ts';

const PANEL_VM_RUN = 'loyly.panel-vm-run.v1';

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

interface ExecutionPlan {
  original: string;
  image: string;
  out: string;
  pi_durable: string;
  source_commit: string;
  candidate_sha256: string;
  score_sha256: string | null;
  score_path: string | null;
  plan_sha256: string;
  allure_schema_sha256: string;
  bundle: BundleInfo;
  workers: WorkerDescriptor[];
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

function fileSha(filePath: string): string {
  return createHash('sha256').update(readFileSync(filePath)).digest('hex');
}

function resolveDockerImage(imageDir: string): { imageDigest: string; dockerImage: string } {
  const manifestPath = join(imageDir, 'manifest.json');
  if (!existsSync(manifestPath)) throw new Error(`panel image manifest missing: ${manifestPath}`);
  const imageDigest = `sha256:${fileSha(manifestPath)}`;
  const dockerImage =
    process.env.LOYLY_PANEL_DOCKER_IMAGE?.trim() ||
    process.env.LOYLY_DOCKER_IMAGE?.trim() ||
    readManifestOciImage(imageDir) ||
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

  const containerName = `loyly-panel-${safeContainerTag(worker.id, 24, 'worker')}-${randomBytes(4).toString('hex')}`;
  const guestUser = resolveGuestUser();
  const nodePath = bundle.sha256 ? '/worker/node_modules:/harness/node_modules' : '/worker/node_modules';

  const dockerArgs: string[] = [
    ...dockerHardeningArgs({
      containerName,
      network: 'none',
      memory: resources.memory,
      cpus: resources.cpus,
      pidsLimit: resources.pidsLimit,
      user: guestUser,
    }),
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
    const child = spawn('docker', dockerArgs, { cwd: here, stdio: ['ignore', 'pipe', 'pipe'] });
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

  const resultFiles = readdirSync(dir).filter((name) => /^[0-9a-f-]{36}-result\.json$/i.test(name));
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

  const files = [resultFile, ...result.attachments.map((a) => a.source)];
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
  const { values } = parseArgs({
    args: process.argv.slice(2),
    options: { 'plan-json': { type: 'string' } },
    strict: true,
  });
  const planJsonPath = values['plan-json'];
  if (!planJsonPath || !existsSync(planJsonPath)) {
    throw new Error('usage: docker-panel-run.ts --plan-json <resolved-plan.json>');
  }

  const plan = JSON.parse(readFileSync(planJsonPath, 'utf8')) as ExecutionPlan;
  const original = resolve(plan.original);
  const image = resolve(plan.image);
  const out = resolve(plan.out);
  const here = resolve(plan.pi_durable);
  if (existsSync(out)) throw new Error(`panel VM output already exists: ${out}`);

  const { imageDigest, dockerImage } = resolveDockerImage(image);
  const timeoutRaw = process.env.LOYLY_PANEL_TIMEOUT_MS?.trim() || '180000';
  if (!/^[1-9]\d*$/.test(timeoutRaw)) {
    throw new Error(`docker-panel: invalid timeout ${timeoutRaw}`);
  }
  const resources = {
    ...parseDockerResources({
      prefix: 'docker-panel',
      memory: process.env.LOYLY_PANEL_VM_MEMORY ?? process.env.LOYLY_VM_MEMORY,
      cpus: process.env.LOYLY_PANEL_VM_CPUS ?? process.env.LOYLY_VM_CPUS,
      pidsLimit: process.env.LOYLY_DOCKER_PIDS_LIMIT,
      defaultMemory: '2G',
      defaultCpus: 2,
    }),
    timeoutMs: Number(timeoutRaw),
  };

  const candidate = join(original, 'fenced-room', 'impl');
  mkdirSync(out, { recursive: true });
  const settled = await Promise.allSettled(
    plan.workers.map((worker) =>
      runWorker({
        worker,
        bundle: plan.bundle,
        here,
        dockerImage,
        imageDigest,
        candidate,
        out,
        candidateSha256: plan.candidate_sha256,
        resources,
      }),
    ),
  );

  const failures = settled
    .filter((row): row is PromiseRejectedResult => row.status === 'rejected')
    .map((row) => String(row.reason));
  if (failures.length > 0) throw new Error(`Docker panel worker failed: ${failures.join('; ')}`);

  const producers = settled
    .filter((row): row is PromiseFulfilledResult<ProducerRow> => row.status === 'fulfilled')
    .map((row) => row.value);
  const overlap =
    Math.min(...producers.map((row) => row.stopped)) -
    Math.max(...producers.map((row) => row.started));
  if (overlap <= 0) {
    throw new Error(`panel Docker containers did not overlap (overlap=${overlap}ms)`);
  }
  const scoreAfter = plan.score_path && existsSync(plan.score_path) ? fileSha(plan.score_path) : null;
  if (scoreAfter !== plan.score_sha256) {
    throw new Error('score changed during Docker panel grading');
  }

  const manifest: Record<string, unknown> = {
    schema: PANEL_VM_RUN,
    source_commit: plan.source_commit,
    candidate_sha256: plan.candidate_sha256,
    original_score_sha256: plan.score_sha256,
    allure_schema_sha256: plan.allure_schema_sha256,
    plan_sha256: plan.plan_sha256,
    image_digest: imageDigest,
    worker_support_sha256: fileSha(join(here, 'panel-candidate.mjs')),
    ...(plan.bundle.sha256 ? { worker_bundle_sha256: plan.bundle.sha256 } : {}),
    parallel_overlap_ms: overlap,
    original_score_unchanged: true,
    score_state: plan.score_sha256 ? 'filed' : 'pre-score',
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
