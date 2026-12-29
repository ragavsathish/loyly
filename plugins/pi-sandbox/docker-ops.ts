// Shared plain-TS Docker sandbox hardening helpers and Pi remote tool ops.
// Replaces the former Squint docker-common.cljs/.mjs double-layer.
import { existsSync, readFileSync } from 'node:fs';
import { availableParallelism } from 'node:os';
import * as path from 'node:path';

const TAG_NON_ALNUM = /[^a-z0-9_.-]+/g;
const TAG_EDGE = /^[^a-z0-9]+|[^a-z0-9]+$/g;
const MEM_RE = /^[1-9]\d*[KMGT]?$/i;
const POS_INT_RE = /^[1-9]\d*$/;
const CAP_RE = /^[A-Z][A-Z0-9_]*$/;

const trimmed = (v: unknown): string => (typeof v === 'string' ? v.trim() : '');
const nonEmpty = (v: unknown): boolean => trimmed(v).length > 0;

export interface DockerResourceSpec {
  prefix: string;
  memory?: string;
  cpus?: string;
  pidsLimit?: string;
  defaultMemory: string;
  defaultCpus: number;
}

export interface DockerHardeningOpts {
  containerName: string;
  network: string;
  memory: string;
  cpus: string;
  pidsLimit: string;
  user: string;
  interactive?: boolean;
  workdir?: string;
  capDrop?: string;
  capAdd?: string[];
  readOnlyRoot?: boolean;
}

export interface ContainerTagSpec {
  raw: string;
  maxLen: number;
  fallback: string;
}

export interface RemoteOpsConfig {
  env: any;
  context: any;
  resolvePath?: (p: string) => string;
  exclude?: string[];
}

export interface RemoteGrepRequest {
  env: any;
  root: string;
  params: { pattern: string; literal?: boolean; ignoreCase?: boolean; glob?: string; limit?: number };
  context?: any;
  exclude?: string[];
}

interface EnvResult<T> {
  ok: boolean;
  value?: T;
  error?: { message?: string };
}

interface FieldRule {
  pattern: RegExp;
  value: string;
  label: string;
}

function assertMatches(rule: FieldRule): void {
  if (!rule.pattern.test(rule.value)) throw new Error(`${rule.label} ${rule.value}`);
}

function extractOciImage(parsed: { config?: { oci?: { image?: string } }; oci?: { image?: string } }): string | undefined {
  return trimmed(parsed?.config?.oci?.image) || trimmed(parsed?.oci?.image) || undefined;
}

export function readManifestOciImage(manifestDir?: string): string | undefined {
  const dir = trimmed(manifestDir);
  const manifestPath = dir ? path.join(dir, 'manifest.json') : '';
  if (!manifestPath || !existsSync(manifestPath)) return undefined;
  try {
    return extractOciImage(JSON.parse(readFileSync(manifestPath, 'utf8')));
  } catch {
    return undefined;
  }
}

export function resolveGuestUser(explicit?: string): string {
  const t = trimmed(explicit);
  if (t) return t;
  const hasPosixIds = typeof process.getuid === 'function' && typeof process.getgid === 'function';
  return hasPosixIds ? `${process.getuid()}:${process.getgid()}` : 'root';
}

function isRootAccount(opts: DockerHardeningOpts): boolean {
  return opts.user === 'root' || opts.user === '0' || String(opts.user).startsWith('0:');
}

export function safeContainerTag(spec: ContainerTagSpec): string {
  const clean = String(spec.raw).toLowerCase().replace(TAG_NON_ALNUM, '-').replace(TAG_EDGE, '').slice(0, spec.maxLen);
  return clean || spec.fallback;
}

export function parseDockerResources(opts: DockerResourceSpec) {
  const hostCpus = Math.max(1, availableParallelism());
  const memory = trimmed(opts.memory) || opts.defaultMemory;
  const cpusRaw = trimmed(opts.cpus) || String(Math.min(opts.defaultCpus, hostCpus));
  const pidsLimit = trimmed(opts.pidsLimit) || '512';
  assertMatches({ pattern: MEM_RE, value: memory, label: `${opts.prefix}: invalid memory limit` });
  assertMatches({ pattern: POS_INT_RE, value: cpusRaw, label: `${opts.prefix}: invalid CPU limit` });
  assertMatches({ pattern: POS_INT_RE, value: pidsLimit, label: `${opts.prefix}: invalid pids limit` });
  return { memory: memory.toLowerCase(), cpus: String(Math.min(Number(cpusRaw), hostCpus)), pidsLimit };
}

export function parseDockerCapAdd(raw?: string): string[] {
  const t = trimmed(raw);
  if (!t) return [];
  return t.split(',').map((p) => p.trim().toUpperCase()).filter(Boolean).map((cap) => {
    assertMatches({ pattern: CAP_RE, value: cap, label: 'docker: invalid capability name:' });
    return cap;
  });
}

function appendCapabilityArgs(args: string[], opts: DockerHardeningOpts): void {
  const capDrop = opts.capDrop ?? 'ALL';
  if (nonEmpty(capDrop) && capDrop.toLowerCase() !== 'none') args.push('--cap-drop', capDrop);
  const extraCaps = new Set(opts.capAdd ?? []);
  if (isRootAccount(opts) && capDrop.toUpperCase() === 'ALL') {
    for (const c of ['DAC_OVERRIDE', 'FOWNER', 'CHOWN']) extraCaps.add(c);
  }
  for (const cap of extraCaps) args.push('--cap-add', cap);
}

export function dockerHardeningArgs(opts: DockerHardeningOpts): string[] {
  const args = ['run', '--rm'];
  if (opts.interactive) args.push('-i');
  args.push(
    '--init', '--name', opts.containerName, '--network', opts.network,
    '--memory', opts.memory, '--cpus', opts.cpus, '--pids-limit', opts.pidsLimit,
    '--security-opt', 'no-new-privileges:true', '--user', opts.user,
  );
  if (nonEmpty(opts.workdir)) args.push('--workdir', trimmed(opts.workdir));
  appendCapabilityArgs(args, opts);
  if (opts.readOnlyRoot) args.push('--read-only', '--tmpfs', '/tmp:rw,exec,size=256m');
  return args;
}

export function must<T>(result: EnvResult<T>, fallbackMsg: string): T {
  if (!result.ok) throw new Error(result.error?.message ?? fallbackMsg);
  return result.value as T;
}

function matchesGlob(target: { relativePath: string; pattern: string }): boolean {
  if (target.pattern.includes('/')) {
    return path.posix.matchesGlob(target.relativePath, target.pattern)
      || path.posix.matchesGlob(target.relativePath, `**/${target.pattern}`);
  }
  return path.posix.matchesGlob(path.posix.basename(target.relativePath), target.pattern);
}

export async function listRemoteFiles(cfg: RemoteOpsConfig, root: string): Promise<string[]> {
  if (!cfg.env.listFiles) throw new Error('the environment cannot list files');
  const listing = must<any>(await cfg.env.listFiles(root, { exclude: cfg.exclude ?? ['node_modules'] }, cfg.context), 'listFiles failed');
  return listing.entries.filter((e: any) => e.kind === 'file').map((e: any) => e.path);
}

export function createRemoteLsOps(cfg: RemoteOpsConfig) {
  const resolvePath = cfg.resolvePath ?? ((p: string) => p);
  return {
    exists: async (p: string) => must<boolean>(await cfg.env.exists(resolvePath(p), cfg.context), 'exists failed'),
    stat: async (p: string) => {
      const info = must<any>(await cfg.env.fileInfo(resolvePath(p), cfg.context), 'fileInfo failed');
      return { isDirectory: () => info.kind === 'directory' };
    },
    readdir: async (p: string) =>
      must<any[]>(await cfg.env.listDir(resolvePath(p), cfg.context), 'listDir failed').map((e) => e.name),
  };
}

export function createRemoteFindOps(cfg: RemoteOpsConfig) {
  const resolvePath = cfg.resolvePath ?? ((p: string) => p);
  const ls = createRemoteLsOps(cfg);
  return {
    exists: ls.exists,
    glob: async (pattern: string, cwd: string, options: { limit: number }) => {
      const guestCwd = resolvePath(cwd);
      const files = await listRemoteFiles(cfg, guestCwd);
      return files
        .filter((relativePath) => matchesGlob({ relativePath, pattern }))
        .slice(0, options.limit)
        .map((rel) => path.posix.join(guestCwd, rel));
    },
  };
}

function buildLineMatcher(params: RemoteGrepRequest['params']): (line: string) => boolean {
  if (!params.literal) {
    const regex = new RegExp(params.pattern, params.ignoreCase ? 'i' : '');
    return (line) => regex.test(line);
  }
  const needle = params.ignoreCase ? params.pattern.toLowerCase() : params.pattern;
  return (line) => (params.ignoreCase ? line.toLowerCase() : line).includes(needle);
}

interface ScanFileJob {
  rel: string;
  text: string;
  matchLine: (line: string) => boolean;
  remaining: number;
}

function collectMatches(job: ScanFileJob): string[] {
  const out: string[] = [];
  const lines = job.text.replace(/\r\n?/g, '\n').split('\n');
  for (let i = 0; i < lines.length && out.length < job.remaining; i++) {
    if (job.matchLine(lines[i])) out.push(`${job.rel}:${i + 1}: ${lines[i]}`);
  }
  return out;
}

async function resolveGrepTargets(req: RemoteGrepRequest) {
  const info = must<any>(await req.env.fileInfo(req.root, req.context), 'fileInfo failed');
  const isDir = info.kind === 'directory';
  const files = isDir
    ? await listRemoteFiles({ env: req.env, context: req.context, exclude: req.exclude }, req.root)
    : [path.posix.basename(req.root)];
  const glob = req.params.glob;
  return {
    base: isDir ? req.root : path.posix.dirname(req.root),
    files: nonEmpty(glob) ? files.filter((relativePath) => matchesGlob({ relativePath, pattern: glob! })) : files,
  };
}

export async function executeRemoteGrep(req: RemoteGrepRequest) {
  const { base, files } = await resolveGrepTargets(req);
  const limit = Math.max(1, req.params.limit ?? 100);
  const matchLine = buildLineMatcher(req.params);
  const out: string[] = [];
  for (const rel of files) {
    if (out.length >= limit) break;
    const text = await req.env.readTextFile(path.posix.join(base, rel), req.context);
    if (text.ok) out.push(...collectMatches({ rel, text: String(text.value), matchLine, remaining: limit - out.length }));
  }
  return { content: [{ type: 'text', text: out.length ? out.join('\n') : 'No matches found' }], details: null };
}
