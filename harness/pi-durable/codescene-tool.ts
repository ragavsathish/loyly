// Host-side CodeScene Code Health MCP tool for Pi builder sessions.
// Runs @codescene/codehealth-mcp on the host (where CS_ACCESS_TOKEN lives)
// while strictly fencing file_path inside the builder's mounted room.
import { spawn, spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdtempSync, rmSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createInterface } from 'node:readline';
import { type ToolRegistration, defineTool } from '@earendil-works/pi-durable';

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

const DEFAULT_CERT_PATH = '/etc/ssl/certs/ca-certificates.crt';
const MCP_TIMEOUT_MS = 45_000;

export function resolveRoomFile(workspace: string, roomRoot: string, filePath: string): string {
  const root = path.resolve(roomRoot);
  const cleanWorkspace = workspace.replace(/\/+$/, '');
  const stripped = filePath.startsWith(`${cleanWorkspace}/`)
    ? filePath.slice(cleanWorkspace.length + 1)
    : filePath.replace(/^\/+/, '');
  const resolved = path.resolve(root, stripped);
  const inside = resolved === root || resolved.startsWith(`${root}${path.sep}`);
  if (!inside) throw new Error(`code_health_review: path escapes workspace (${filePath})`);
  if (!existsSync(resolved)) throw new Error(`code_health_review: file not found (${filePath})`);
  return resolved;
}

function extractText(resp: McpResponse): string {
  if (resp.error?.message) throw new Error(resp.error.message);
  return (resp.result?.content ?? []).map((c) => c.text ?? '').join('').trim();
}

function formatFindingLine(item: ReviewItem): string[] {
  const head = (item.description ?? '').split('\n')[0]?.slice(0, 120) ?? '';
  const lines = [`- [${item.indication ?? '?'}] ${item.category ?? 'finding'}: ${head}`];
  for (const fn of item.functions ?? []) {
    const span = fn['start-line'] !== undefined ? ` (L${fn['start-line']}-L${fn['end-line']})` : '';
    const detail = fn.details ? ` ${fn.details}` : '';
    lines.push(`    * ${fn.title ?? 'fn'}${span}${detail}`);
  }
  return lines;
}

function formatReviewOutput(displayPath: string, scoreText: string, reviewText: string): string {
  const header = `${displayPath}: ${scoreText}`;
  try {
    const parsed = JSON.parse(reviewText) as { review?: ReviewItem[] };
    const findings = (parsed.review ?? []).flatMap(formatFindingLine);
    return findings.length ? [header, ...findings].join('\n') : `${header}\nNo Code Health findings.`;
  } catch {
    return `${header}\n${reviewText.slice(0, 500)}`;
  }
}

function runCodeSceneMcp(filePath: string, cwd: string): Promise<{ score: string; review: string }> {
  return new Promise((resolve, reject) => {
    const env: NodeJS.ProcessEnv = {
      ...process.env,
      CS_CERTS: process.env.CS_CERTS ?? process.env.SSL_CERT_FILE ?? DEFAULT_CERT_PATH,
    };
    const child = spawn('npx', ['--yes', '@codescene/codehealth-mcp'], {
      cwd,
      env,
      stdio: ['pipe', 'pipe', 'ignore'],
    });
    const rl = createInterface({ input: child.stdout });
    const pending = new Map<number, (resp: McpResponse) => void>();
    const timer = setTimeout(() => {
      child.kill();
      reject(new Error('code_health_review: MCP server timed out'));
    }, MCP_TIMEOUT_MS);

    const cleanup = () => {
      clearTimeout(timer);
      rl.close();
      child.kill();
    };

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
      const scoreResp = await call(2, 'tools/call', {
        name: 'code_health_score',
        arguments: { file_path: filePath },
      });
      const reviewResp = await call(3, 'tools/call', {
        name: 'code_health_review',
        arguments: { file_path: filePath },
      });
      cleanup();
      resolve({ score: extractText(scoreResp), review: extractText(reviewResp) });
    })().catch((err) => {
      cleanup();
      reject(err);
    });
  });
}

function hasGitAncestor(dir: string): boolean {
  let cur = path.resolve(dir);
  while (true) {
    if (existsSync(path.join(cur, '.git'))) return true;
    const parent = path.dirname(cur);
    if (parent === cur) return false;
    cur = parent;
  }
}

async function reviewFileWithCodeScene(resolved: string, roomRoot: string) {
  if (hasGitAncestor(roomRoot)) {
    return runCodeSceneMcp(resolved, path.resolve(roomRoot));
  }
  const tmpDir = mkdtempSync(path.join(os.tmpdir(), 'loyly-cs-'));
  try {
    spawnSync('git', ['init', '-q'], { cwd: tmpDir, stdio: 'ignore' });
    const staged = path.join(tmpDir, path.basename(resolved));
    copyFileSync(resolved, staged);
    return await runCodeSceneMcp(staged, tmpDir);
  } finally {
    rmSync(tmpDir, { recursive: true, force: true });
  }
}

export function createCodeHealthReviewTool(workspace: string, roomRoot?: string): ToolRegistration {
  return defineTool({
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
      const filePath = String((args as { file_path?: unknown }).file_path ?? '').trim();
      if (!roomRoot) throw new Error('code_health_review: no host room directory bound');
      if (!process.env.CS_ACCESS_TOKEN) {
        return {
          output: [{ type: 'text' as const, text: 'code_health_review unavailable: CS_ACCESS_TOKEN not set' }],
        };
      }
      const resolved = resolveRoomFile(workspace, roomRoot, filePath);
      const { score, review } = await reviewFileWithCodeScene(resolved, roomRoot);
      const text = formatReviewOutput(filePath, score, review);
      return { output: [{ type: 'text' as const, text }], details: { file_path: filePath, score } };
    },
  });
}
