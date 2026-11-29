// Shared Docker sandbox primitives and @earendil-works/pi-env remote tool ops.
// Used by docker-vm.ts, docker-panel-run.ts, pi-builder-extension.ts, and
// pi-docker-extension.ts to eliminate duplicated manifest parsing, container
// hardening flags, and remote ls/find/grep tool implementations.
import { existsSync, readFileSync } from 'node:fs';
import { availableParallelism } from 'node:os';
import path from 'node:path';
import type { Context } from '@earendil-works/chord/context';
import {
  DEFAULT_MAX_BYTES,
  type FindOperations,
  type GrepToolDetails,
  type GrepToolInput,
  type LsOperations,
  formatSize,
  truncateHead,
  truncateLine,
} from '@earendil-works/pi-coding-agent';
import type { ExecutionEnv } from '@earendil-works/pi-durable/env';

// ---- Manifest & Docker container helpers -----------------------------------

export function inspectGuestManifest(manifestDir?: string): {
  ociImage?: string;
  hasOciImage: boolean;
  hasGondolinAssets: boolean;
} {
  const dir = manifestDir?.trim();
  if (!dir) return { hasOciImage: false, hasGondolinAssets: false };
  const manifestPath = path.join(dir, 'manifest.json');
  if (!existsSync(manifestPath)) return { hasOciImage: false, hasGondolinAssets: false };
  try {
    const parsed = JSON.parse(readFileSync(manifestPath, 'utf8')) as {
      assets?: Record<string, unknown>;
      config?: { oci?: { image?: unknown } };
      oci?: { image?: unknown };
    };
    const img =
      (typeof parsed?.config?.oci?.image === 'string' && parsed.config.oci.image.trim()) ||
      (typeof parsed?.oci?.image === 'string' && parsed.oci.image.trim()) ||
      '';
    const assets = parsed?.assets;
    const hasGondolinAssets = Boolean(
      assets && typeof assets === 'object' && Object.keys(assets).length > 0,
    );
    return {
      ...(img ? { ociImage: img } : {}),
      hasOciImage: Boolean(img),
      hasGondolinAssets,
    };
  } catch {
    return { hasOciImage: false, hasGondolinAssets: false };
  }
}

export function readManifestOciImage(manifestDir?: string): string | undefined {
  return inspectGuestManifest(manifestDir).ociImage;
}

export function resolveGuestUser(explicit?: string): string {
  const trimmed = explicit?.trim();
  if (trimmed) return trimmed;
  return typeof process.getuid === 'function' && typeof process.getgid === 'function'
    ? `${process.getuid()}:${process.getgid()}`
    : 'root';
}

export function isRootUser(user: string): boolean {
  return user === 'root' || user === '0' || user.startsWith('0:');
}

export function safeContainerTag(raw: string, maxLen: number, fallback: string): string {
  return (
    raw
      .toLowerCase()
      .replace(/[^a-z0-9_.-]+/g, '-')
      .replace(/^[^a-z0-9]+|[^a-z0-9]+$/g, '')
      .slice(0, maxLen) || fallback
  );
}

export function parseDockerResources(opts: {
  prefix: string;
  memory?: string | undefined;
  cpus?: string | undefined;
  pidsLimit?: string | undefined;
  defaultMemory: string;
  defaultCpus: number;
}): { memory: string; cpus: string; pidsLimit: string } {
  const hostCpus = Math.max(1, availableParallelism());
  const memory = opts.memory?.trim() || opts.defaultMemory;
  const cpusRaw = opts.cpus?.trim() || String(Math.min(opts.defaultCpus, hostCpus));
  const pidsLimit = opts.pidsLimit?.trim() || '512';
  if (!/^[1-9]\d*[KMGT]?$/i.test(memory)) {
    throw new Error(`${opts.prefix}: invalid memory limit ${memory}`);
  }
  if (!/^[1-9]\d*$/.test(cpusRaw)) {
    throw new Error(`${opts.prefix}: invalid CPU limit ${cpusRaw}`);
  }
  if (!/^[1-9]\d*$/.test(pidsLimit)) {
    throw new Error(`${opts.prefix}: invalid pids limit ${pidsLimit}`);
  }
  return {
    memory: memory.toLowerCase(),
    cpus: String(Math.min(Number(cpusRaw), hostCpus)),
    pidsLimit,
  };
}

export function parseMemoryBytes(spec: string): number {
  const m = /^([1-9]\d*)([kmgt])?$/i.exec(spec.trim());
  if (!m) throw new Error(`invalid memory limit: ${spec}`);
  const units: Record<string, number> = { k: 1024, m: 1024 ** 2, g: 1024 ** 3, t: 1024 ** 4 };
  const mult = m[2] ? (units[m[2].toLowerCase()] ?? 1) : 1;
  return Number(m[1]) * mult;
}

export function parseDockerCapAdd(raw?: string): string[] {
  if (!raw?.trim()) return [];
  return raw
    .split(',')
    .map((c) => c.trim().toUpperCase())
    .filter((c) => c.length > 0)
    .map((c) => {
      if (!/^[A-Z][A-Z0-9_]*$/.test(c)) {
        throw new Error(`docker: invalid capability name: ${c}`);
      }
      return c;
    });
}

export function dockerHardeningArgs(opts: {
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
}): string[] {
  const capDrop = opts.capDrop ?? 'ALL';
  const root = isRootUser(opts.user);
  const extraCaps = new Set<string>(opts.capAdd ?? []);
  if (root && capDrop && capDrop.toUpperCase() === 'ALL') {
    extraCaps.add('DAC_OVERRIDE');
    extraCaps.add('FOWNER');
    extraCaps.add('CHOWN');
  }
  const capAddArgs = [...extraCaps].flatMap((cap) => ['--cap-add', cap]);
  return [
    'run',
    '--rm',
    ...(opts.interactive ? ['-i'] : []),
    '--init',
    '--name',
    opts.containerName,
    '--network',
    opts.network,
    '--memory',
    opts.memory,
    '--cpus',
    opts.cpus,
    '--pids-limit',
    opts.pidsLimit,
    '--security-opt',
    'no-new-privileges:true',
    '--user',
    opts.user,
    ...(opts.workdir ? ['--workdir', opts.workdir] : []),
    ...(capDrop && capDrop.toLowerCase() !== 'none' ? ['--cap-drop', capDrop] : []),
    ...capAddArgs,
    ...(opts.readOnlyRoot ? ['--read-only', '--tmpfs', '/tmp:rw,exec,size=256m'] : []),
  ];
}

// ---- Shared Pi remote ExecutionEnv tool operations -------------------------

export function must<T>(
  result: { ok: true; value: T } | { ok: false; error: { message?: string } },
  fallbackMsg = 'env error',
): T {
  if (!result.ok) throw new Error(result.error.message ?? fallbackMsg);
  return result.value;
}

export function matchesToolGlob(relativePath: string, pattern: string): boolean {
  if (pattern.includes('/')) {
    return (
      path.posix.matchesGlob(relativePath, pattern) ||
      path.posix.matchesGlob(relativePath, `**/${pattern}`)
    );
  }
  return path.posix.matchesGlob(path.posix.basename(relativePath), pattern);
}

export async function listRemoteFiles(
  env: ExecutionEnv,
  root: string,
  context: Context,
  exclude: string[] = ['node_modules'],
): Promise<string[]> {
  if (!env.listFiles) throw new Error('the environment cannot list files');
  const listing = must(await env.listFiles(root, { exclude }, context));
  return listing.entries.filter((entry) => entry.kind === 'file').map((entry) => entry.path);
}

export function createRemoteLsOps(
  env: ExecutionEnv,
  context: Context,
  resolvePath: (p: string) => string = (p) => p,
): LsOperations {
  return {
    exists: async (p) => must(await env.exists(resolvePath(p), context)),
    stat: async (p) => {
      const info = must(await env.fileInfo(resolvePath(p), context));
      return { isDirectory: () => info.kind === 'directory' };
    },
    readdir: async (p) =>
      must(await env.listDir(resolvePath(p), context)).map((entry) => entry.name),
  };
}

export function createRemoteFindOps(
  env: ExecutionEnv,
  context: Context,
  resolvePath: (p: string) => string = (p) => p,
  exclude: string[] = ['node_modules'],
): FindOperations {
  const ls = createRemoteLsOps(env, context, resolvePath);
  return {
    exists: ls.exists,
    glob: async (pattern, cwd, options) => {
      const guestCwd = resolvePath(cwd);
      const results: string[] = [];
      for (const relative of await listRemoteFiles(env, guestCwd, context, exclude)) {
        if (results.length >= options.limit) break;
        if (matchesToolGlob(relative, pattern)) results.push(path.posix.join(guestCwd, relative));
      }
      return results;
    },
  };
}

export async function executeRemoteGrep(
  env: ExecutionEnv,
  root: string,
  params: GrepToolInput,
  context: Context,
  exclude: string[] = ['node_modules'],
): Promise<{ content: Array<{ type: 'text'; text: string }>; details: GrepToolDetails | undefined }> {
  const rootIsDirectory = must(await env.fileInfo(root, context)).kind === 'directory';
  const files = rootIsDirectory
    ? await listRemoteFiles(env, root, context, exclude)
    : [path.posix.basename(root)];
  const base = rootIsDirectory ? root : path.posix.dirname(root);
  const needle = params.ignoreCase ? params.pattern.toLowerCase() : params.pattern;
  const regex = params.literal
    ? null
    : new RegExp(params.pattern, params.ignoreCase ? 'i' : undefined);
  const matchesLine = (line: string) =>
    regex ? regex.test(line) : (params.ignoreCase ? line.toLowerCase() : line).includes(needle);
  const contextLines = params.context && params.context > 0 ? params.context : 0;
  const limit = Math.max(1, params.limit ?? 100);
  const out: string[] = [];
  const details: GrepToolDetails = {};
  let matches = 0;
  let limitReached = false;
  let linesTruncated = false;

  for (const relative of files) {
    if (matches >= limit) break;
    if (params.glob && !matchesToolGlob(relative, params.glob)) continue;
    const text = await env.readTextFile(path.posix.join(base, relative), context);
    if (!text.ok) continue;
    const lines = text.value.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
    for (let i = 0; i < lines.length; i++) {
      if (context.abortSignal?.aborted) throw new Error('Operation aborted');
      if (!matchesLine(lines[i] ?? '')) continue;
      matches++;
      const start = Math.max(0, i - contextLines);
      const end = Math.min(lines.length - 1, i + contextLines);
      for (let j = start; j <= end; j++) {
        const { text: line, wasTruncated } = truncateLine((lines[j] ?? '').replace(/\r/g, ''));
        if (wasTruncated) linesTruncated = true;
        out.push(`${relative}${j === i ? ':' : '-'}${j + 1}${j === i ? ':' : '-'} ${line}`);
      }
      if (matches >= limit) {
        limitReached = true;
        break;
      }
    }
  }
  if (matches === 0) {
    return { content: [{ type: 'text', text: 'No matches found' }], details: undefined };
  }
  const truncation = truncateHead(out.join('\n'), { maxLines: Number.MAX_SAFE_INTEGER });
  const notices: string[] = [];
  if (limitReached) {
    details.matchLimitReached = limit;
    notices.push(`${limit} matches limit reached`);
  }
  if (linesTruncated) {
    details.linesTruncated = true;
    notices.push('long lines truncated');
  }
  if (truncation.truncated) {
    details.truncation = truncation;
    notices.push(`${formatSize(DEFAULT_MAX_BYTES)} limit reached`);
  }
  const text =
    notices.length > 0 ? `${truncation.content}\n\n[${notices.join('. ')}]` : truncation.content;
  return {
    content: [{ type: 'text', text }],
    details: Object.keys(details).length > 0 ? details : undefined,
  };
}
