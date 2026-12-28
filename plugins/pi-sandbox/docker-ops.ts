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

function assertOk(ok: boolean, msg: string): void {
  if (!ok) throw new Error(msg);
}

export function readManifestOciImage(manifestDir?: string): string | undefined {
  const dir = trimmed(manifestDir);
  if (!dir) return undefined;
  const manifestPath = path.join(dir, 'manifest.json');
  if (!existsSync(manifestPath)) return undefined;
  try {
    const parsed = JSON.parse(readFileSync(manifestPath, 'utf8'));
    const img = trimmed(parsed?.config?.oci?.image) || trimmed(parsed?.oci?.image);
    return img || undefined;
  } catch {
    return undefined;
  }
}

export function resolveGuestUser(explicit?: string): string {
  const t = trimmed(explicit);
  if (t) return t;
  if (typeof process.getuid === 'function' && typeof process.getgid === 'function') {
    return `${process.getuid()}:${process.getgid()}`;
  }
  return 'root';
}

export function isRootUser(user: string): boolean {
  return user === 'root' || user === '0' || String(user).startsWith('0:');
}

export function safeContainerTag(raw: string, maxLen: number, fallback: string): string {
  const clean = String(raw).toLowerCase().replace(TAG_NON_ALNUM, '-').replace(TAG_EDGE, '').slice(0, maxLen);
  return clean || fallback;
}

export interface DockerResourceSpec {
  prefix: string;
  memory?: string;
  cpus?: string;
  pidsLimit?: string;
  defaultMemory: string;
  defaultCpus: number;
}

export function parseDockerResources(opts: DockerResourceSpec) {
  const hostCpus = Math.max(1, availableParallelism());
  const memory = trimmed(opts.memory) || opts.defaultMemory;
  const cpusRaw = trimmed(opts.cpus) || String(Math.min(opts.defaultCpus, hostCpus));
  const pidsLimit = trimmed(opts.pidsLimit) || '512';
  assertOk(MEM_RE.test(memory), `${opts.prefix}: invalid memory limit ${memory}`);
  assertOk(POS_INT_RE.test(cpusRaw), `${opts.prefix}: invalid CPU limit ${cpusRaw}`);
  assertOk(POS_INT_RE.test(pidsLimit), `${opts.prefix}: invalid pids limit ${pidsLimit}`);
  return { memory: memory.toLowerCase(), cpus: String(Math.min(Number(cpusRaw), hostCpus)), pidsLimit };
}

export function parseDockerCapAdd(raw?: string): string[] {
  const t = trimmed(raw);
  if (!t) return [];
  return t
    .split(',')
    .map((p) => p.trim().toUpperCase())
    .filter(Boolean)
    .map((cap) => {
      assertOk(CAP_RE.test(cap), `docker: invalid capability name: ${cap}`);
      return cap;
    });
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

export function dockerHardeningArgs(opts: DockerHardeningOpts): string[] {
  const args = ['run', '--rm'];
  if (opts.interactive) args.push('-i');
  args.push(
    '--init', '--name', opts.containerName, '--network', opts.network,
    '--memory', opts.memory, '--cpus', opts.cpus, '--pids-limit', opts.pidsLimit,
    '--security-opt', 'no-new-privileges:true', '--user', opts.user,
  );
  if (nonEmpty(opts.workdir)) args.push('--workdir', trimmed(opts.workdir));
  const capDrop = opts.capDrop ?? 'ALL';
  if (nonEmpty(capDrop) && capDrop.toLowerCase() !== 'none') args.push('--cap-drop', capDrop);
  const extraCaps = new Set(opts.capAdd ?? []);
  if (isRootUser(opts.user) && capDrop.toUpperCase() === 'ALL') {
    for (const c of ['DAC_OVERRIDE', 'FOWNER', 'CHOWN']) extraCaps.add(c);
  }
  for (const cap of extraCaps) args.push('--cap-add', cap);
  if (opts.readOnlyRoot) args.push('--read-only', '--tmpfs', '/tmp:rw,exec,size=256m');
  return args;
}

export function must<T>(result: { ok: boolean; value?: T; error?: { message?: string } }, fallbackMsg: string): T {
  assertOk(result.ok, result.error?.message ?? fallbackMsg);
  return result.value as T;
}

export function matchesToolGlob(relativePath: string, pattern: string): boolean {
  if (pattern.includes('/')) {
    return path.posix.matchesGlob(relativePath, pattern) || path.posix.matchesGlob(relativePath, `**/${pattern}`);
  }
  return path.posix.matchesGlob(path.posix.basename(relativePath), pattern);
}

export async function listRemoteFiles(env: any, root: string, context: any, exclude = ['node_modules']): Promise<string[]> {
  assertOk(Boolean(env.listFiles), 'the environment cannot list files');
  const listing = must<any>(await env.listFiles(root, { exclude }, context), 'listFiles failed');
  return listing.entries.filter((e: any) => e.kind === 'file').map((e: any) => e.path);
}

export function createRemoteLsOps(env: any, context: any, resolvePath = (p: string) => p) {
  return {
    exists: async (p: string) => must<boolean>(await env.exists(resolvePath(p), context), 'exists failed'),
    stat: async (p: string) => {
      const info = must<any>(await env.fileInfo(resolvePath(p), context), 'fileInfo failed');
      return { isDirectory: () => info.kind === 'directory' };
    },
    readdir: async (p: string) =>
      must<any[]>(await env.listDir(resolvePath(p), context), 'listDir failed').map((e) => e.name),
  };
}

export function createRemoteFindOps(env: any, context: any, resolvePath = (p: string) => p, exclude = ['node_modules']) {
  const ls = createRemoteLsOps(env, context, resolvePath);
  return {
    exists: ls.exists,
    glob: async (pattern: string, cwd: string, options: { limit: number }) => {
      const guestCwd = resolvePath(cwd);
      const files = await listRemoteFiles(env, guestCwd, context, exclude);
      const out: string[] = [];
      for (const rel of files) {
        if (out.length >= options.limit) break;
        if (matchesToolGlob(rel, pattern)) out.push(path.posix.join(guestCwd, rel));
      }
      return out;
    },
  };
}

export async function executeRemoteGrep(env: any, root: string, params: any, context?: any, exclude = ['node_modules']) {
  const info = must<any>(await env.fileInfo(root, context), 'fileInfo failed');
  const files = info.kind === 'directory' ? await listRemoteFiles(env, root, context, exclude) : [path.posix.basename(root)];
  const base = info.kind === 'directory' ? root : path.posix.dirname(root);
  const limit = Math.max(1, params.limit ?? 100);
  const needle = params.ignoreCase ? String(params.pattern).toLowerCase() : String(params.pattern);
  const regex = params.literal ? null : new RegExp(params.pattern, params.ignoreCase ? 'i' : '');
  const matchesLine = (line: string) => (regex ? regex.test(line) : (params.ignoreCase ? line.toLowerCase() : line).includes(needle));
  const out: string[] = [];
  for (const rel of files) {
    if (out.length >= limit) break;
    if (nonEmpty(params.glob) && !matchesToolGlob(rel, params.glob)) continue;
    const text = await env.readTextFile(path.posix.join(base, rel), context);
    if (!text.ok) continue;
    const lines = String(text.value).replace(/\r\n?/g, '\n').split('\n');
    for (let i = 0; i < lines.length && out.length < limit; i++) {
      if (matchesLine(lines[i])) out.push(`${rel}:${i + 1}: ${lines[i]}`);
    }
  }
  return { content: [{ type: 'text', text: out.length ? out.join('\n') : 'No matches found' }], details: null };
}
