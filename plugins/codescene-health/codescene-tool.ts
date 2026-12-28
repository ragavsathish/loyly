// Host-side CodeScene Code Health MCP tool for Pi builder sessions.
// Runs @codescene/codehealth-mcp on the host (where CS_ACCESS_TOKEN lives)
// while strictly fencing file_path inside the builder's mounted room.
import { spawn, spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createInterface } from 'node:readline';

export interface CodeHealthToolSpec {
  name: string;
  description: string;
  parameters: Record<string, unknown>;
  execute: (args: { file_path?: unknown }) => Promise<{
    output: Array<{ type: 'text'; text: string }>;
    details?: { file_path: string; score: string };
  }>;
}

interface McpResponse {
  id?: number;
  result?: { content?: Array<{ text?: string }> };
  error?: { message?: string };
}

interface ReviewFunction {
  title?: string;
  'start-line'?: number;
  'end-line'?: number;
  details?: string;
}

interface ReviewItem {
  category?: string;
  indication?: number;
  description?: string;
  functions?: ReviewFunction[];
}

interface RoomLocation {
  workspace: string;
  roomRoot: string;
  filePath: string;
}

interface McpTarget {
  filePath: string;
  cwd: string;
}

interface ReviewOutcome {
  displayPath: string;
  score: string;
  review: string;
}

const DEFAULT_CERT_PATH = '/etc/ssl/certs/ca-certificates.crt';
const MCP_TIMEOUT_MS = 45_000;

export function resolveRoomFile(loc: RoomLocation): string {
  const root = path.resolve(loc.roomRoot);
  const cleanWorkspace = loc.workspace.replace(/\/+$/, '');
  const stripped = loc.filePath.startsWith(`${cleanWorkspace}/`)
    ? loc.filePath.slice(cleanWorkspace.length + 1)
    : loc.filePath.replace(/^\/+/, '');
  const resolved = path.resolve(root, stripped);
  const inside = resolved === root || resolved.startsWith(`${root}${path.sep}`);
  if (!inside) throw new Error(`code_health_review: path escapes workspace (${loc.filePath})`);
  if (!existsSync(resolved)) throw new Error(`code_health_review: file not found (${loc.filePath})`);
  return resolved;
}

function extractText(resp: McpResponse): string {
  if (resp.error?.message) throw new Error(resp.error.message);
  return (resp.result?.content ?? []).map((c) => c.text ?? '').join('').trim();
}

function formatFn(fn: ReviewFunction): string {
  const span = fn['start-line'] !== undefined ? ` (L${fn['start-line']}-L${fn['end-line']})` : '';
  const detail = fn.details ? ` ${fn.details}` : '';
  return `    * ${fn.title ?? 'fn'}${span}${detail}`;
}

function formatFindingLine(item: ReviewItem): string[] {
  const head = (item.description ?? '').split('\n')[0]?.slice(0, 120) ?? '';
  return [
    `- [${item.indication ?? '?'}] ${item.category ?? 'finding'}: ${head}`,
    ...(item.functions ?? []).map(formatFn),
  ];
}

function formatReviewOutput(out: ReviewOutcome): string {
  const header = `${out.displayPath}: ${out.score}`;
  try {
    const parsed = JSON.parse(out.review) as { review?: ReviewItem[] };
    const findings = (parsed.review ?? []).flatMap(formatFindingLine);
    return findings.length ? [header, ...findings].join('\n') : `${header}\nNo Code Health findings.`;
  } catch {
    return `${header}\n${out.review.slice(0, 500)}`;
  }
}

function buildMcpEnv(): NodeJS.ProcessEnv {
  return {
    ...process.env,
    CS_CERTS: process.env.CS_CERTS ?? process.env.SSL_CERT_FILE ?? DEFAULT_CERT_PATH,
  };
}

function runCodeSceneMcp(target: McpTarget): Promise<{ score: string; review: string }> {
  return new Promise((resolve, reject) => {
    const child = spawn('npx', ['--yes', '@codescene/codehealth-mcp'], {
      cwd: target.cwd,
      env: buildMcpEnv(),
      stdio: ['pipe', 'pipe', 'ignore'],
    });
    const rl = createInterface({ input: child.stdout });
    const pending = new Map<number, (resp: McpResponse) => void>();
    const cleanup = () => {
      clearTimeout(timer);
      rl.close();
      child.kill();
    };
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error('code_health_review: MCP server timed out'));
    }, MCP_TIMEOUT_MS);
    const call = (id: number, method: string, params?: unknown) =>
      new Promise<McpResponse>((res) => {
        pending.set(id, res);
        child.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', id, method, params })}\n`);
      });

    rl.on('line', (line) => {
      try {
        const msg = JSON.parse(line) as McpResponse;
        if (msg.id !== undefined) pending.get(msg.id)?.(msg);
      } catch {
        // Ignore non-JSON preamble lines from npx.
      }
    });
    child.on('error', (err) => {
      cleanup();
      reject(err);
    });

    (async () => {
      await call(1, 'initialize', {
        protocolVersion: '2024-11-05',
        capabilities: {},
        clientInfo: { name: 'loyly-pi-builder', version: '1.0' },
      });
      child.stdin.write(`${JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' })}\n`);
      const args = { file_path: target.filePath };
      const scoreResp = await call(2, 'tools/call', { name: 'code_health_score', arguments: args });
      const reviewResp = await call(3, 'tools/call', { name: 'code_health_review', arguments: args });
      cleanup();
      resolve({ score: extractText(scoreResp), review: extractText(reviewResp) });
    })().catch((err) => {
      cleanup();
      reject(err);
    });
  });
}

function hasGitAncestor(dir: string): boolean {
  const cur = path.resolve(dir);
  if (existsSync(path.join(cur, '.git'))) return true;
  const parent = path.dirname(cur);
  return parent !== cur && hasGitAncestor(parent);
}

async function reviewFileWithCodeScene(target: McpTarget) {
  if (hasGitAncestor(target.cwd)) return runCodeSceneMcp(target);
  const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'loyly-cs-'));
  try {
    spawnSync('git', ['init', '-q'], { cwd: tmpDir, stdio: 'ignore' });
    const staged = path.join(tmpDir, path.basename(target.filePath));
    copyFileSync(target.filePath, staged);
    return await runCodeSceneMcp({ filePath: staged, cwd: tmpDir });
  } finally {
    rmSync(tmpDir, { recursive: true, force: true });
  }
}

export function createCodeHealthReviewTool(workspace: string, roomRoot?: string): CodeHealthToolSpec {
  return {
    name: 'code_health_review',
    description:
      'Review a source file inside the workspace with CodeScene Code Health MCP. Returns the numeric Code Health score (target 10.0) and specific function-level findings.',
    parameters: {
      type: 'object',
      properties: {
        file_path: {
          type: 'string',
          description: 'Workspace-relative or /workspace/... path to the source file to review.',
        },
      },
      required: ['file_path'],
    },
    execute: async (args) => {
      const filePath = String(args?.file_path ?? '').trim();
      if (!roomRoot) throw new Error('code_health_review: no host room directory bound');
      if (!process.env.CS_ACCESS_TOKEN) {
        return {
          output: [{ type: 'text' as const, text: 'code_health_review unavailable: CS_ACCESS_TOKEN not set' }],
        };
      }
      const resolved = resolveRoomFile({ workspace, roomRoot, filePath });
      const { score, review } = await reviewFileWithCodeScene({
        filePath: resolved,
        cwd: path.resolve(roomRoot),
      });
      const text = formatReviewOutput({ displayPath: filePath, score, review });
      return { output: [{ type: 'text' as const, text }], details: { file_path: filePath, score } };
    },
  };
}

// Opt-in Pi extension entrypoint: `pi -e plugins/codescene-health/codescene-tool.ts`
export default function (pi: { registerTool: (tool: any) => void }) {
  const localCwd = process.cwd();
  const tool = createCodeHealthReviewTool('/workspace', localCwd);
  pi.registerTool({
    name: tool.name,
    description: tool.description,
    parameters: tool.parameters,
    async execute(_id: unknown, params: { file_path?: unknown }) {
      const res = await tool.execute(params);
      return { content: res.output, details: res.details };
    },
  });
}
