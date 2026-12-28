// Pi coding-agent Docker tool-routing extension.
// Drop-in Docker alternative to Pi's Gondolin extension: keeps `pi` and provider
// credentials on the host while routing all built-in tools (read, write, edit,
// bash, grep, find, ls) and `!` shell commands into an isolated Linux Docker
// container via docker-vm.ts + @earendil-works/pi-env.
//
// Usage:
//   pi -e plugins/pi-sandbox/pi-docker-extension.ts
//   pi -e plugins/pi-sandbox/pi-docker-extension.ts --docker-image node:22-alpine --docker-network none
//   pi -e plugins/pi-sandbox/pi-docker-extension.ts -e plugins/codescene-health/codescene-tool.ts
import { availableParallelism } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { BACKGROUND_CONTEXT, withAbortSignal, type Context } from '@earendil-works/chord/context';
import type { ExtensionAPI, ExtensionContext } from '@earendil-works/pi-coding-agent';
import {
  type BashOperations,
  type EditOperations,
  type ReadOperations,
  type WriteOperations,
  createBashTool,
  createEditTool,
  createFindTool,
  createGrepTool,
  createLsTool,
  createReadTool,
  createWriteTool,
} from '@earendil-works/pi-coding-agent';
import { Connection, RemoteExecutionEnv } from '@earendil-works/pi-env';
import {
  createRemoteFindOps,
  createRemoteLsOps,
  executeRemoteGrep,
  must,
  resolveGuestUser,
} from './docker-ops.ts';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const GUEST_WORKSPACE = '/workspace';
const EXCLUDE_DIRS = ['node_modules', '.git'];

const IMAGE_MIMES: Record<string, string> = {
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.gif': 'image/gif',
  '.webp': 'image/webp',
};

function toPosix(value: string): string {
  return value.split(path.sep).join(path.posix.sep);
}

function isRelativeWithinCwd(rel: string): boolean {
  if (rel === '') return true;
  return !rel.startsWith('..') && !path.isAbsolute(rel);
}

function toGuestPath(localCwd: string, inputPath: string): string {
  const raw = inputPath.trim();
  const trimmed = raw.startsWith('@') ? raw.slice(1) : raw;
  if (!trimmed) return GUEST_WORKSPACE;
  if (path.isAbsolute(trimmed)) {
    const rel = path.relative(localCwd, trimmed);
    if (isRelativeWithinCwd(rel)) {
      return rel ? path.posix.join(GUEST_WORKSPACE, toPosix(rel)) : GUEST_WORKSPACE;
    }
    return path.posix.resolve('/', toPosix(trimmed));
  }
  return path.posix.resolve(GUEST_WORKSPACE, toPosix(trimmed));
}

function contextForSignal(signal?: AbortSignal): Context {
  return signal ? withAbortSignal(signal, BACKGROUND_CONTEXT) : BACKGROUND_CONTEXT;
}

function createDockerReadOps(env: RemoteExecutionEnv, localCwd: string): ReadOperations {
  return {
    readFile: async (filePath) =>
      Buffer.from(
        must(
          await env.readBinaryFile(toGuestPath(localCwd, filePath), BACKGROUND_CONTEXT),
          'docker pi-env error',
        ),
      ),
    access: async (filePath) => {
      const target = toGuestPath(localCwd, filePath);
      if (!must(await env.exists(target, BACKGROUND_CONTEXT), 'docker pi-env error')) {
        throw new Error(`ENOENT: no such file or directory, access '${target}'`);
      }
    },
    detectImageMimeType: async (filePath) =>
      IMAGE_MIMES[path.posix.extname(toGuestPath(localCwd, filePath)).toLowerCase()] ?? null,
  };
}

function createDockerWriteOps(env: RemoteExecutionEnv, localCwd: string): WriteOperations {
  return {
    writeFile: async (filePath, content) => {
      must(
        await env.writeFile(toGuestPath(localCwd, filePath), content, BACKGROUND_CONTEXT),
        'docker pi-env error',
      );
    },
    mkdir: async (dirPath) => {
      must(
        await env.createDir(
          toGuestPath(localCwd, dirPath),
          { recursive: true },
          BACKGROUND_CONTEXT,
        ),
        'docker pi-env error',
      );
    },
  };
}

function createDockerEditOps(env: RemoteExecutionEnv, localCwd: string): EditOperations {
  const r = createDockerReadOps(env, localCwd);
  const w = createDockerWriteOps(env, localCwd);
  return { readFile: r.readFile, access: r.access, writeFile: w.writeFile };
}

interface DockerExecErrorContext {
  error: { code?: string; message?: string };
  signal?: AbortSignal | undefined;
  timeout?: number | undefined;
}

interface DockerExecSpec {
  localCwd: string;
  cwd: string;
  onData: (data: Buffer) => void;
  timeout?: number | undefined;
}

function throwDockerExecError({ error, signal, timeout }: DockerExecErrorContext): never {
  if (signal?.aborted || error.code === 'aborted') throw new Error('aborted');
  if (error.code === 'timeout') throw new Error(`timeout:${timeout ?? ''}`);
  throw new Error(error.message ?? 'docker exec failed');
}

function buildExecOptions({ localCwd, cwd, onData, timeout }: DockerExecSpec) {
  return {
    cwd: toGuestPath(localCwd, cwd),
    ...(timeout && timeout > 0 ? { timeout } : {}),
    onOutput: (chunk: string) => onData(Buffer.from(chunk, 'utf8')),
  };
}

function createDockerBashOps(env: RemoteExecutionEnv, localCwd: string): BashOperations {
  return {
    exec: async (command, cwd, { onData, signal, timeout }) => {
      if (signal?.aborted) throw new Error('aborted');
      const res = await env.exec(
        command,
        buildExecOptions({ localCwd, cwd, onData, timeout }),
        contextForSignal(signal),
      );
      if (!res.ok) throwDockerExecError({ error: res.error, signal, timeout });
      return { exitCode: res.value.exitCode };
    },
  };
}

export default function (pi: ExtensionAPI) {
  const flags: Array<[string, string, 'string' | 'boolean']> = [
    ['docker-image', 'Docker image for routed Pi tools (default: node:22-alpine)', 'string'],
    ['docker-network', 'Docker network mode: none | bridge | <network> (default: bridge)', 'string'],
    ['docker-memory', 'Container memory limit (default: 4G)', 'string'],
    ['docker-cpus', 'Container CPU limit (default: 4)', 'string'],
    ['docker-user', 'Container user (default: host uid:gid)', 'string'],
    ['docker-readonly-root', 'Mount container root filesystem read-only with writable /tmp', 'boolean'],
  ];
  for (const [name, description, type] of flags) pi.registerFlag(name, { description, type });

  const localCwd = process.cwd();
  const resolveGuest = (p: string) => toGuestPath(localCwd, p);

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
    return {
      image: flagStr('docker-image') ?? process.env.LOYLY_DOCKER_IMAGE?.trim() ?? 'node:22-alpine',
      network: flagStr('docker-network') ?? process.env.LOYLY_DOCKER_NETWORK?.trim() ?? 'bridge',
      memory: flagStr('docker-memory') ?? process.env.LOYLY_VM_MEMORY?.trim() ?? '4G',
      cpus:
        flagStr('docker-cpus') ??
        process.env.LOYLY_VM_CPUS?.trim() ??
        String(Math.min(4, Math.max(1, availableParallelism()))),
      user: resolveGuestUser(flagStr('docker-user') ?? process.env.LOYLY_GUEST_USER),
      readonlyRoot:
        pi.getFlag('docker-readonly-root') === true || process.env.LOYLY_DOCKER_READ_ONLY === '1',
    };
  }

  async function startContainer(ctx?: ExtensionContext): Promise<RemoteExecutionEnv> {
    const cfg = resolveConfig();
    activeImage = cfg.image;
    activeNetwork = cfg.network;
    ctx?.ui.setStatus('docker', ctx.ui.theme.fg('accent', `Docker: starting ${cfg.image}`));

    Object.assign(process.env, {
      LOYLY_DOCKER_IMAGE: cfg.image,
      LOYLY_DOCKER_NETWORK: cfg.network,
      LOYLY_VM_MEMORY: cfg.memory,
      LOYLY_VM_CPUS: cfg.cpus,
      LOYLY_GUEST_USER: cfg.user,
      LOYLY_GUEST_WORKSPACE: GUEST_WORKSPACE,
      LOYLY_DOCKER_READ_ONLY: cfg.readonlyRoot ? '1' : '0',
    });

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

  const routeTool = <T extends { execute: (...args: any[]) => any }>(
    localTool: T,
    buildRemote: (activeEnv: RemoteExecutionEnv) => T,
  ) => {
    pi.registerTool({
      ...(localTool as any),
      async execute(id: any, params: any, signal: any, onUpdate: any, ctx: ExtensionContext) {
        return buildRemote(await ensureEnv(ctx)).execute(id, params, signal, onUpdate);
      },
    });
  };

  routeTool(createReadTool(localCwd), (e) =>
    createReadTool(GUEST_WORKSPACE, { operations: createDockerReadOps(e, localCwd) }),
  );
  routeTool(createWriteTool(localCwd), (e) =>
    createWriteTool(GUEST_WORKSPACE, { operations: createDockerWriteOps(e, localCwd) }),
  );
  routeTool(createEditTool(localCwd), (e) =>
    createEditTool(GUEST_WORKSPACE, { operations: createDockerEditOps(e, localCwd) }),
  );
  routeTool(createBashTool(localCwd), (e) =>
    createBashTool(GUEST_WORKSPACE, { operations: createDockerBashOps(e, localCwd) }),
  );
  routeTool(createLsTool(localCwd), (e) =>
    createLsTool(GUEST_WORKSPACE, {
      operations: createRemoteLsOps({ env: e, context: BACKGROUND_CONTEXT, resolvePath: resolveGuest }),
    }),
  );
  routeTool(createFindTool(localCwd), (e) =>
    createFindTool(GUEST_WORKSPACE, {
      operations: createRemoteFindOps({ env: e, context: BACKGROUND_CONTEXT, resolvePath: resolveGuest, exclude: EXCLUDE_DIRS }),
    }),
  );

  pi.registerTool({
    ...createGrepTool(localCwd),
    async execute(...args) {
      const [, params, signal, , ctx] = args;
      const activeEnv = await ensureEnv(ctx);
      return executeRemoteGrep({
        env: activeEnv,
        root: resolveGuest(params.path ?? '.'),
        params,
        context: contextForSignal(signal),
        exclude: EXCLUDE_DIRS,
      });
    },
  });

  pi.on('user_bash', async (_event, ctx) => ({
    operations: createDockerBashOps(await ensureEnv(ctx), localCwd),
  }));

  pi.on('before_agent_start', async (event, ctx) => {
    await ensureEnv(ctx);
    const localLine = `Current working directory: ${localCwd}`;
    const guestLine = `Current working directory: ${GUEST_WORKSPACE} (Docker container ${activeImage}, net=${activeNetwork}; host workspace mounted from ${localCwd})`;
    return {
      systemPrompt: event.systemPrompt.includes(localLine)
        ? event.systemPrompt.replace(localLine, guestLine)
        : `${event.systemPrompt}\n\n${guestLine}`,
    };
  });
}
