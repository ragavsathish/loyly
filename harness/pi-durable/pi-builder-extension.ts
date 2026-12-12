// Minimal @earendil-works/{pi-durable,pi-coding-agent,pi-env,chord} builder session shim.
// Policy, prompt text, timeout clamping, receipt lineage validation, and steer
// inbox scanning live in harness/loyly-clj (loyly.builder-host .cljc +
// loyly.node.builder-host .cljs).
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { BACKGROUND_CONTEXT, type Context } from '@earendil-works/chord/context';
import type { Models } from '@earendil-works/pi-ai';
import {
  type GrepToolInput,
  createFindTool,
  createGrepTool,
  createLsTool,
} from '@earendil-works/pi-coding-agent';
import {
  AssistantEntry,
  Harness,
  type ToolRegistration,
  createRegistry,
  defineExtension,
  defineTool,
  section,
} from '@earendil-works/pi-durable';
import type { ExecutionEnv } from '@earendil-works/pi-durable/env';
import { openNodeSqliteStorage } from '@earendil-works/pi-durable/storage/sqlite/node';
import { CodingTools } from '@earendil-works/pi-durable/tools';
import { Connection, RemoteExecutionEnv } from '@earendil-works/pi-env';
import { createCodeHealthReviewTool } from './codescene-tool.ts';
import {
  createRemoteFindOps,
  createRemoteLsOps,
  executeRemoteGrep,
  inspectGuestManifest,
} from './docker-common.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ctx = BACKGROUND_CONTEXT;

type PiResult = { content: Array<{ type: string; text?: string }>; details?: unknown };
type PiTool = {
  name: string;
  description: string;
  parameters: object;
  execute(id: string, params: never, signal?: AbortSignal): Promise<PiResult>;
};

function buildTools(workspace: string, roomRoot?: string): Record<string, ToolRegistration> {
  const wrap = (
    proto: PiTool,
    run: (env: ExecutionEnv, args: never, c: Context) => Promise<PiResult>,
  ): ToolRegistration =>
    defineTool({
      name: proto.name,
      description: proto.description,
      parameters: proto.parameters,
      execute: async (args, api, c) => {
        if (!api.env) throw new Error('no environment');
        const result = await run(api.env, args as never, c);
        return {
          output: result.content.map((item) => ({ type: 'text' as const, text: item.text ?? '' })),
          ...(result.details === undefined
            ? {}
            : { details: JSON.parse(JSON.stringify(result.details)) }),
        };
      },
    });
  return {
    ...Object.fromEntries(
      (CodingTools.tools ?? []).map((tool) => [tool.name, tool as ToolRegistration]),
    ),
    ls: wrap(createLsTool(workspace) as unknown as PiTool, (env, args, c) =>
      (createLsTool(workspace, { operations: createRemoteLsOps(env, c) }) as unknown as PiTool).execute(
        'ls',
        args,
        c.abortSignal,
      ),
    ),
    find: wrap(createFindTool(workspace) as unknown as PiTool, (env, args, c) =>
      (
        createFindTool(workspace, { operations: createRemoteFindOps(env, c) }) as unknown as PiTool
      ).execute('find', args, c.abortSignal),
    ),
    grep: wrap(createGrepTool(workspace) as unknown as PiTool, (env, args, c) => {
      const input = args as unknown as GrepToolInput;
      return executeRemoteGrep(env, path.posix.resolve(workspace, input.path ?? '.'), input, c);
    }),
    code_health_review: createCodeHealthReviewTool(workspace, roomRoot),
  };
}

export async function resolvePiSettingsTools(file: string, workspace: string): Promise<string[]> {
  const { SettingsManager } = await import('@earendil-works/pi-coding-agent');
  const allTools = buildTools(workspace);
  const tools = SettingsManager.inMemory(JSON.parse(readFileSync(file, 'utf8'))).getDefaultTools();
  if (!tools?.length) throw new Error(`${file}: no defaultTools`);
  const unknown = tools.filter((name) => !(name in allTools));
  if (unknown.length) {
    throw new Error(
      `${file}: unknown tools ${unknown.join(', ')} (known: ${Object.keys(allTools).join(', ')})`,
    );
  }
  return tools;
}

export async function openModelRuntime(model: { provider: string; modelId: string }) {
  const { ModelRuntime } = await import('@earendil-works/pi-coding-agent');
  let models = await ModelRuntime.create({ refreshOnCreate: false });
  if (!models.getModel(model.provider, model.modelId)) {
    models = await ModelRuntime.create({ refreshOnCreate: true });
  }
  if (!models.getModel(model.provider, model.modelId)) {
    throw new Error(`model not found: ${model.provider}/${model.modelId}`);
  }
  if (!(await models.listCredentials()).some((c) => c.providerId === model.provider)) {
    throw new Error(
      `no ${model.provider} login in pi's auth store; log in with pi first (this host never logs in)`,
    );
  }
  return models;
}

export interface BuilderSessionOptions {
  room: string;
  store: string;
  requestId: string;
  content: string;
  environmentPrompt: string;
  workspace: string;
  tools: string[];
  model: { provider: string; modelId: string };
  models: Models;
  clampTimeout: (requested: unknown) => number | null | undefined;
  sandboxBackend?: 'docker' | 'gondolin' | 'auto';
  existingConversationId?: number;
  forkFrom?: { conversationId: number; lastEntryId: number };
  onConversationReady?: (info: {
    conversationId: number;
    parentConversationId: number | null;
    forkEntryId: number | null;
  }) => void;
  onSettledLastEntry?: (lastEntryId: number | null) => void;
  pollSteer?: (
    submitSteer: (input: { content: string; requestId: string }) => Promise<{ id: unknown }>,
  ) => Promise<void>;
  log?: (text: string) => void;
}

export function resolveSandboxBackend(requested?: string): 'docker' | 'gondolin' {
  const raw = (requested ?? process.env.LOYLY_SANDBOX_BACKEND ?? 'auto').trim().toLowerCase();
  if (raw === 'docker') return 'docker';
  if (raw === 'gondolin') return 'gondolin';
  if (raw !== 'auto' && raw !== '') {
    throw new Error(`invalid sandbox backend: ${raw} (expected docker, gondolin, or auto)`);
  }
  if (process.env.LOYLY_DOCKER_IMAGE?.trim()) return 'docker';
  const manifestInfo = inspectGuestManifest(process.env.GONDOLIN_GUEST_DIR);
  if (manifestInfo.hasOciImage && !manifestInfo.hasGondolinAssets) return 'docker';
  if (process.platform === 'linux' && !existsSync('/dev/kvm')) return 'docker';
  return 'gondolin';
}

function createBuilderEnv(opts: BuilderSessionOptions, log: (text: string) => void) {
  const backend = resolveSandboxBackend(opts.sandboxBackend);
  const daemonScript = backend === 'docker' ? 'docker-vm.mjs' : 'gondolin-vm.ts';
  log(`sandbox backend: ${backend} (${daemonScript})`);
  const connection = new Connection({
    command: [process.execPath, path.join(HERE, daemonScript), path.resolve(opts.room)],
    onLog: (text) => log(`[pi-env] ${text.trimEnd()}`),
  });
  const env = new RemoteExecutionEnv({
    connection,
    id: `${backend}:${path.basename(opts.room)}`,
    cwd: opts.workspace,
  });
  return { connection, env };
}

function isPositiveFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value) && value > 0;
}

export function applyClampedTimeout(
  args: unknown,
  clampTimeout: (requested: unknown) => number | null | undefined,
): unknown {
  if (!args || typeof args !== 'object') return args;
  const record = args as Record<string, unknown>;
  const bounded = clampTimeout(record.timeout);
  if (isPositiveFiniteNumber(bounded)) {
    return { ...record, timeout: bounded };
  }
  if ('timeout' in record && !isPositiveFiniteNumber(record.timeout)) {
    const rest = { ...record };
    delete rest.timeout;
    return rest;
  }
  return args;
}

function createClampedTools(opts: BuilderSessionOptions): ToolRegistration[] {
  const allTools = buildTools(opts.workspace, opts.room);
  return opts.tools.map((name) => {
    const tool = allTools[name]!;
    if (name !== 'bash') return tool;
    return {
      ...tool,
      execute: (args: unknown, api: unknown, c: Context) =>
        tool.execute(applyClampedTimeout(args, opts.clampTimeout) as never, api as never, c),
    };
  });
}

async function resumeExistingConversation(harness: Harness, conversationId: number) {
  const existing = await harness.conversation(conversationId as never, ctx);
  if (!existing) throw new Error('Pi conversation receipt names a missing conversation');
  return existing;
}

async function forkPriorConversation(harness: Harness, opts: BuilderSessionOptions) {
  const forkFrom = opts.forkFrom!;
  const source = await harness.conversation(forkFrom.conversationId as never, ctx);
  if (!source) throw new Error('prior Pi conversation is missing');
  const forked = await source.fork(
    forkFrom.lastEntryId as never,
    { ownership: { kind: 'ownerless' } },
    ctx,
  );
  opts.onConversationReady?.({
    conversationId: Number(forked.id),
    parentConversationId: Number(source.id),
    forkEntryId: forkFrom.lastEntryId,
  });
  return forked;
}

async function createRootConversation(harness: Harness, opts: BuilderSessionOptions) {
  const root = await harness.root(ctx, {
    agent: { model: opts.model, thinkingLevel: 'high', cwd: opts.workspace },
  });
  opts.onConversationReady?.({
    conversationId: Number(root.id),
    parentConversationId: null,
    forkEntryId: null,
  });
  return root;
}

async function resolveSessionConversation(harness: Harness, opts: BuilderSessionOptions) {
  if (opts.existingConversationId !== undefined) {
    return resumeExistingConversation(harness, opts.existingConversationId);
  }
  if (opts.forkFrom) return forkPriorConversation(harness, opts);
  return createRootConversation(harness, opts);
}

function startSteerPolling(
  target: Awaited<ReturnType<Harness['root']>>,
  pollSteer?: BuilderSessionOptions['pollSteer'],
): ReturnType<typeof setInterval> | undefined {
  if (!pollSteer) return undefined;
  let busy = false;
  return setInterval(() => {
    if (busy) return;
    busy = true;
    pollSteer(({ content, requestId }) =>
      target.submit(
        { type: 'input', content, requestId, whenBusy: 'steer', whenIdle: 'reject' },
        ctx,
      ),
    ).finally(() => {
      busy = false;
    });
  }, 5000);
}

async function commitSettledAnswer(
  root: Awaited<ReturnType<Harness['root']>>,
  settled: { status: string; type?: string; answer?: unknown },
): Promise<string | undefined> {
  if (settled.status !== 'done' || settled.type !== 'input') return undefined;
  const entry = await root.commit((tx) => tx.entry(AssistantEntry, settled.answer as never), ctx);
  return (entry?.model ?? [])
    .flatMap((m: { content?: unknown }) => (Array.isArray(m.content) ? m.content : []))
    .filter((c: { type?: string }) => c.type === 'text')
    .map((c: { text?: string }) => c.text ?? '')
    .join('\n');
}

async function reportSettledLastEntry(
  root: Awaited<ReturnType<Harness['root']>>,
  onSettledLastEntry?: (lastEntryId: number | null) => void,
) {
  if (!onSettledLastEntry) return;
  const latest = await root.entries({}, 1, undefined, ctx);
  const id = latest.items[0]?.id;
  onSettledLastEntry(id === undefined ? null : Number(id));
}

export async function runBuilderSession(opts: BuilderSessionOptions) {
  const log = opts.log ?? ((text: string) => process.stderr.write(`${text}\n`));
  const { connection, env } = createBuilderEnv(opts, log);
  const registry = createRegistry();
  registry.install(
    defineExtension({
      name: 'loyly-builder',
      tools: createClampedTools(opts),
      sections: [section('environment', () => opts.environmentPrompt, { tag: false })],
    }),
  );
  const harness = await Harness.open(
    await openNodeSqliteStorage(opts.store),
    { models: opts.models, registry, env: () => env },
    ctx,
  );
  let root: Awaited<ReturnType<typeof harness.root>> | undefined;
  let terminated = false;
  const onTerm = () => {
    terminated = true;
    log('SIGTERM: aborting the run');
    root?.abort(ctx).catch((error) => log(`abort: ${String(error)}`));
  };
  process.once('SIGTERM', onTerm);
  let steering: ReturnType<typeof setInterval> | undefined;
  try {
    harness.resume();
    root = await resolveSessionConversation(harness, opts);
    if (terminated) throw new Error('SIGTERM before the submission; nothing submitted');
    const submission = await root.submit(
      { type: 'input', content: opts.content, requestId: opts.requestId },
      ctx,
    );
    log(`submission ${submission.id} request ${opts.requestId}`);
    steering = startSteerPolling(root, opts.pollSteer);
    const settled = await submission.wait(ctx);
    const answer = await commitSettledAnswer(root, settled);
    await reportSettledLastEntry(root, opts.onSettledLastEntry);
    return { settled, answer };
  } finally {
    if (steering) clearInterval(steering);
    process.off('SIGTERM', onTerm);
    await harness.close(ctx);
    connection.close();
  }
}
