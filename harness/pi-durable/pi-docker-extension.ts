// Pi coding-agent Docker tool-routing extension.
// Drop-in Docker alternative to Pi's Gondolin extension: keeps `pi` and provider
// credentials on the host while routing all built-in tools (read, write, edit,
// bash, grep, find, ls) and `!` shell commands into an isolated Linux Docker
// container via docker-vm.ts + @earendil-works/pi-env.
//
// Usage:
//   pi -e harness/pi-durable/pi-docker-extension.ts
//   pi -e harness/pi-durable/pi-docker-extension.ts --docker-image node:22-alpine --docker-network none
import { availableParallelism } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { BACKGROUND_CONTEXT, withAbortSignal, type Context } from '@earendil-works/chord/context';
import type { ExtensionAPI, ExtensionContext } from '@earendil-works/pi-coding-agent';
import {
  DEFAULT_MAX_BYTES,
  type BashOperations,
  type EditOperations,
  type FindOperations,
  type GrepToolDetails,
  type GrepToolInput,
  type LsOperations,
  type ReadOperations,
  type WriteOperations,
  createBashTool,
  createEditTool,
  createFindTool,
  createGrepTool,
  createLsTool,
  createReadTool,
  createWriteTool,
  formatSize,
  truncateHead,
  truncateLine,
} from '@earendil-works/pi-coding-agent';
import { Connection, RemoteExecutionEnv } from '@earendil-works/pi-env';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const GUEST_WORKSPACE = '/workspace';

function must<T>(result: { ok: true; value: T } | { ok: false; error: { message?: string } }): T {
  if (!result.ok) throw new Error(result.error.message ?? 'docker pi-env error');
  return result.value;
}

function stripAtPrefix(value: string): string {
  return value.startsWith('@') ? value.slice(1) : value;
}

function toPosix(value: string): string {
  return value.split(path.sep).join(path.posix.sep);
}

function isInsideHostPath(root: string, value: string): boolean {
  const rel = path.relative(root, value);
  return rel === '' || (!rel.startsWith('..') && !path.isAbsolute(rel));
}

function toGuestPath(localCwd: string, inputPath: string): string {
  const trimmed = stripAtPrefix(inputPath.trim());
  if (!trimmed) return GUEST_WORKSPACE;
  if (path.isAbsolute(trimmed)) {
    if (isInsideHostPath(localCwd, trimmed)) {
      const rel = path.relative(localCwd, trimmed);
      return rel ? path.posix.join(GUEST_WORKSPACE, toPosix(rel)) : GUEST_WORKSPACE;
    }
    return path.posix.resolve('/', toPosix(trimmed));
  }
  return path.posix.resolve(GUEST_WORKSPACE, toPosix(trimmed));
}

function matchesToolGlob(relativePath: string, pattern: string): boolean {
  if (pattern.includes('/')) {
    return (
      path.posix.matchesGlob(relativePath, pattern) ||
      path.posix.matchesGlob(relativePath, `**/${pattern}`)
    );
  }
  return path.posix.matchesGlob(path.posix.basename(relativePath), pattern);
}

function contextForSignal(signal?: AbortSignal): Context {
  return signal ? withAbortSignal(signal, BACKGROUND_CONTEXT) : BACKGROUND_CONTEXT;
}

function createDockerReadOps(env: RemoteExecutionEnv, localCwd: string): ReadOperations {
  return {
    readFile: async (filePath) => {
      const bytes = must(
        await env.readBinaryFile(toGuestPath(localCwd, filePath), BACKGROUND_CONTEXT),
      );
      return Buffer.from(bytes);
    },
    access: async (filePath) => {
      const target = toGuestPath(localCwd, filePath);
      const exists = must(await env.exists(target, BACKGROUND_CONTEXT));
      if (!exists) throw new Error(`ENOENT: no such file or directory, access '${target}'`);
    },
    detectImageMimeType: async (filePath) => {
      const ext = path.posix.extname(toGuestPath(localCwd, filePath)).toLowerCase();
      if (ext === '.png') return 'image/png';
      if (ext === '.jpg' || ext === '.jpeg') return 'image/jpeg';
      if (ext === '.gif') return 'image/gif';
      if (ext === '.webp') return 'image/webp';
      return null;
    },
  };
}

function createDockerWriteOps(env: RemoteExecutionEnv, localCwd: string): WriteOperations {
  return {
    writeFile: async (filePath, content) => {
      must(await env.writeFile(toGuestPath(localCwd, filePath), content, BACKGROUND_CONTEXT));
    },
    mkdir: async (dirPath) => {
      must(
        await env.createDir(
          toGuestPath(localCwd, dirPath),
          { recursive: true },
          BACKGROUND_CONTEXT,
        ),
      );
    },
  };
}

function createDockerEditOps(env: RemoteExecutionEnv, localCwd: string): EditOperations {
  const r = createDockerReadOps(env, localCwd);
  const w = createDockerWriteOps(env, localCwd);
  return { readFile: r.readFile, access: r.access, writeFile: w.writeFile };
}

function createDockerLsOps(env: RemoteExecutionEnv, localCwd: string): LsOperations {
  return {
    exists: async (p) => must(await env.exists(toGuestPath(localCwd, p), BACKGROUND_CONTEXT)),
    stat: async (p) => {
      const info = must(await env.fileInfo(toGuestPath(localCwd, p), BACKGROUND_CONTEXT));
      return { isDirectory: () => info.kind === 'directory' };
    },
    readdir: async (p) =>
      must(await env.listDir(toGuestPath(localCwd, p), BACKGROUND_CONTEXT)).map((e) => e.name),
  };
}

async function listDockerFiles(
  env: RemoteExecutionEnv,
  root: string,
  context: Context,
): Promise<string[]> {
  const listing = must(await env.listFiles(root, { exclude: ['node_modules', '.git'] }, context));
  return listing.entries.filter((entry) => entry.kind === 'file').map((entry) => entry.path);
}

function createDockerFindOps(env: RemoteExecutionEnv, localCwd: string): FindOperations {
  const ls = createDockerLsOps(env, localCwd);
  return {
    exists: ls.exists,
    glob: async (pattern, cwd, options) => {
      const guestCwd = toGuestPath(localCwd, cwd);
      const results: string[] = [];
      for (const relative of await listDockerFiles(env, guestCwd, BACKGROUND_CONTEXT)) {
        if (results.length >= options.limit) break;
        if (matchesToolGlob(relative, pattern)) results.push(path.posix.join(guestCwd, relative));
      }
      return results;
    },
  };
}

async function executeDockerGrep(
  env: RemoteExecutionEnv,
  localCwd: string,
  params: GrepToolInput,
  signal?: AbortSignal,
) {
  const context = contextForSignal(signal);
  const root = toGuestPath(localCwd, params.path ?? '.');
  const rootIsDirectory = must(await env.fileInfo(root, context)).kind === 'directory';
  const files = rootIsDirectory
    ? await listDockerFiles(env, root, context)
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
      if (signal?.aborted) throw new Error('Operation aborted');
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
    return { content: [{ type: 'text' as const, text: 'No matches found' }], details: undefined };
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
    content: [{ type: 'text' as const, text }],
    details: Object.keys(details).length > 0 ? details : undefined,
  };
}

function createDockerBashOps(env: RemoteExecutionEnv, localCwd: string): BashOperations {
  return {
    exec: async (command, cwd, { onData, signal, timeout }) => {
      if (signal?.aborted) throw new Error('aborted');
      const guestCwd = toGuestPath(localCwd, cwd);
      const context = contextForSignal(signal);
      // Do NOT forward host env vars (e.g. LLM API keys) into the container;
      // the container uses its own isolated environment.
      const res = await env.exec(
        command,
        {
          cwd: guestCwd,
          ...(timeout && timeout > 0 ? { timeout } : {}),
          onOutput: (chunk) => onData(Buffer.from(chunk, 'utf8')),
        },
        context,
      );
      if (!res.ok) {
        if (signal?.aborted || res.error.code === 'aborted') throw new Error('aborted');
        if (res.error.code === 'timeout') throw new Error(`timeout:${timeout ?? ''}`);
        throw new Error(res.error.message ?? 'docker exec failed');
      }
      return { exitCode: res.value.exitCode };
    },
  };
}

export default function (pi: ExtensionAPI) {
  pi.registerFlag('docker-image', {
    description: 'Docker image for routed Pi tools (default: node:22-alpine)',
    type: 'string',
  });
  pi.registerFlag('docker-network', {
    description: 'Docker network mode: none | bridge | <network> (default: bridge)',
    type: 'string',
  });
  pi.registerFlag('docker-memory', {
    description: 'Container memory limit (default: 4G)',
    type: 'string',
  });
  pi.registerFlag('docker-cpus', {
    description: 'Container CPU limit (default: 4)',
    type: 'string',
  });
  pi.registerFlag('docker-user', {
    description: 'Container user (default: host uid:gid)',
    type: 'string',
  });
  pi.registerFlag('docker-readonly-root', {
    description: 'Mount container root filesystem read-only with writable /tmp',
    type: 'boolean',
  });

  const localCwd = process.cwd();
  const localRead = createReadTool(localCwd);
  const localWrite = createWriteTool(localCwd);
  const localEdit = createEditTool(localCwd);
  const localBash = createBashTool(localCwd);
  const localGrep = createGrepTool(localCwd);
  const localFind = createFindTool(localCwd);
  const localLs = createLsTool(localCwd);

  let connection: Connection | undefined;
  let env: RemoteExecutionEnv | undefined;
  let starting: Promise<RemoteExecutionEnv> | undefined;
  let activeImage = 'node:22-alpine';
  let activeNetwork = 'bridge';

  function resolveConfig() {
    const flagStr = (name: string) => {
      const v = pi.getFlag(name);
      return typeof v === 'string' && v.trim() ? v.trim() : undefined;
    };
    const defaultUser =
      typeof process.getuid === 'function' && typeof process.getgid === 'function'
        ? `${process.getuid()}:${process.getgid()}`
        : 'root';
    const image = flagStr('docker-image') ?? process.env.LOYLY_DOCKER_IMAGE?.trim() ?? 'node:22-alpine';
    const network = flagStr('docker-network') ?? process.env.LOYLY_DOCKER_NETWORK?.trim() ?? 'bridge';
    const memory = flagStr('docker-memory') ?? process.env.LOYLY_VM_MEMORY?.trim() ?? '4G';
    const cpus =
      flagStr('docker-cpus') ??
      process.env.LOYLY_VM_CPUS?.trim() ??
      String(Math.min(4, Math.max(1, availableParallelism())));
    const user = flagStr('docker-user') ?? process.env.LOYLY_GUEST_USER?.trim() ?? defaultUser;
    const readonlyRoot =
      pi.getFlag('docker-readonly-root') === true || process.env.LOYLY_DOCKER_READ_ONLY === '1';
    return { image, network, memory, cpus, user, readonlyRoot };
  }

  async function startContainer(ctx?: ExtensionContext): Promise<RemoteExecutionEnv> {
    const cfg = resolveConfig();
    activeImage = cfg.image;
    activeNetwork = cfg.network;
    ctx?.ui.setStatus('docker', ctx.ui.theme.fg('accent', `Docker: starting ${cfg.image}`));

    process.env.LOYLY_DOCKER_IMAGE = cfg.image;
    process.env.LOYLY_DOCKER_NETWORK = cfg.network;
    process.env.LOYLY_VM_MEMORY = cfg.memory;
    process.env.LOYLY_VM_CPUS = cfg.cpus;
    process.env.LOYLY_GUEST_USER = cfg.user;
    process.env.LOYLY_GUEST_WORKSPACE = GUEST_WORKSPACE;
    process.env.LOYLY_DOCKER_READ_ONLY = cfg.readonlyRoot ? '1' : '0';

    const conn = new Connection({
      command: [process.execPath, path.join(HERE, 'docker-vm.ts'), path.resolve(localCwd)],
      onLog: (text) => process.stderr.write(`[pi-docker] ${text}`),
    });
    const remote = new RemoteExecutionEnv({
      connection: conn,
      id: `docker:${path.basename(localCwd)}`,
      cwd: GUEST_WORKSPACE,
    });
    const info = await conn.info();
    connection = conn;
    env = remote;
    ctx?.ui.setStatus(
      'docker',
      ctx.ui.theme.fg('accent', `Docker: ${cfg.image} (${cfg.network}, ${info.arch})`),
    );
    ctx?.ui.notify(
      `Docker sandbox ready (${cfg.image}, net=${cfg.network}). ${localCwd} mounted at ${GUEST_WORKSPACE}.`,
      'info',
    );
    return remote;
  }

  async function ensureEnv(ctx?: ExtensionContext): Promise<RemoteExecutionEnv> {
    if (env) return env;
    if (!starting) {
      starting = startContainer(ctx).finally(() => {
        starting = undefined;
      });
    }
    return starting;
  }

  pi.on('session_start', async (_event, ctx) => {
    await ensureEnv(ctx);
  });

  pi.on('session_shutdown', async (_event, ctx) => {
    const activeConn = connection;
    const activeEnv = env;
    connection = undefined;
    env = undefined;
    starting = undefined;
    if (!activeConn) return;
    ctx.ui.setStatus('docker', ctx.ui.theme.fg('muted', 'Docker: stopping'));
    try {
      await activeEnv?.cleanup(BACKGROUND_CONTEXT).catch(() => {});
      activeConn.close();
    } finally {
      ctx.ui.setStatus('docker', undefined);
    }
  });

  pi.registerCommand('docker', {
    description: 'Show Docker tool-routing sandbox status',
    handler: async (_args, ctx) => {
      await ensureEnv(ctx);
      ctx.ui.notify(
        [
          `Docker image: ${activeImage}`,
          `Network: ${activeNetwork}`,
          `Host workspace: ${localCwd}`,
          `Guest workspace: ${GUEST_WORKSPACE}`,
        ].join('\n'),
        'info',
      );
    },
  });

  pi.registerTool({
    ...localRead,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createReadTool(GUEST_WORKSPACE, {
        operations: createDockerReadOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localWrite,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createWriteTool(GUEST_WORKSPACE, {
        operations: createDockerWriteOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localEdit,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createEditTool(GUEST_WORKSPACE, {
        operations: createDockerEditOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localBash,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createBashTool(GUEST_WORKSPACE, {
        operations: createDockerBashOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localLs,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createLsTool(GUEST_WORKSPACE, {
        operations: createDockerLsOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localFind,
    async execute(id, params, signal, onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      const tool = createFindTool(GUEST_WORKSPACE, {
        operations: createDockerFindOps(activeEnv, localCwd),
      });
      return tool.execute(id, params, signal, onUpdate);
    },
  });

  pi.registerTool({
    ...localGrep,
    async execute(_id, params, signal, _onUpdate, ctx) {
      const activeEnv = await ensureEnv(ctx);
      return executeDockerGrep(activeEnv, localCwd, params, signal);
    },
  });

  pi.on('user_bash', async (_event, ctx) => {
    const activeEnv = await ensureEnv(ctx);
    return { operations: createDockerBashOps(activeEnv, localCwd) };
  });

  pi.on('before_agent_start', async (event, ctx) => {
    await ensureEnv(ctx);
    const localLine = `Current working directory: ${localCwd}`;
    const guestLine = `Current working directory: ${GUEST_WORKSPACE} (Docker container ${activeImage}, net=${activeNetwork}; host workspace mounted from ${localCwd})`;
    const systemPrompt = event.systemPrompt.includes(localLine)
      ? event.systemPrompt.replace(localLine, guestLine)
      : `${event.systemPrompt}\n\n${guestLine}`;
    return { systemPrompt };
  });
}
