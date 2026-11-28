// The specialist sees the frozen source read-only. It runs a private copy
// through the same public start.sh seam used by the legacy gate and grader.
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, lstatSync, mkdirSync, readFileSync, readdirSync } from 'node:fs';
import { join } from 'node:path';

export function treeDigest(root, prefix) {
  const digest = createHash('sha256');
  const walk = (dir, current) => {
    for (const name of readdirSync(dir).sort()) {
      const target = join(dir, name);
      const relative = `${current}/${name}`;
      const stat = lstatSync(target);
      if (stat.isDirectory()) walk(target, relative);
      else if (stat.isFile()) {
        digest.update(relative);
        digest.update('\0');
        digest.update(String(stat.mode & 0o777));
        digest.update('\0');
        digest.update(readFileSync(target));
        digest.update('\0');
      } else throw new Error(`candidate has a symlink or special file: ${relative}`);
    }
  };
  walk(root, prefix);
  return digest.digest('hex');
}

export function launchCandidate({ candidate, out, port, env = {}, nodeOptions }) {
  const runtime = join(out, 'runtime');
  if (existsSync(runtime)) throw new Error('specialist runtime already exists');
  mkdirSync(runtime, { recursive: true });
  cpSync(candidate, runtime, { recursive: true, force: false });
  const start = join(runtime, 'start.sh');
  if (!existsSync(start)) throw new Error('candidate has no start.sh');
  return spawn(start, [String(port)], { cwd: runtime,
    env: { ...process.env, ...env, ...(nodeOptions ? {
      NODE_OPTIONS: [process.env.NODE_OPTIONS, nodeOptions].filter(Boolean).join(' '),
    } : {}) }, stdio: ['ignore', 'pipe', 'pipe'] });
}

export async function readDerivedViews(base, fetcher = fetch) {
  const normalize = (body) => {
    const invoicingSignals = body.invoicingSignals ?? body.billingSignals;
    if (!Array.isArray(body.postedList) || !Array.isArray(body.heaterSchedule)
        || !Array.isArray(invoicingSignals))
      throw new Error('derived views have an unexpected shape');
    return { postedList: body.postedList, heaterSchedule: body.heaterSchedule,
      invoicingSignals };
  };
  const combined = await fetcher(`${base}/api/views`);
  if (combined.ok) {
    return normalize(await combined.json());
  }
  if (combined.status !== 404) throw new Error(`derived views HTTP ${combined.status}`);
  const routes = [
    ['postedList', '/api/posted-list'],
    ['heaterSchedule', '/api/heater-schedule'],
    ['invoicingSignals', '/api/invoicing-signals'],
  ];
  const pairs = await Promise.all(routes.map(async ([key, path]) => {
    let response = await fetcher(`${base}${path}`);
    if (key === 'invoicingSignals' && response.status === 404)
      response = await fetcher(`${base}/api/billing-signals`);
    if (!response.ok) throw new Error(`${path} HTTP ${response.status}`);
    const body = await response.json();
    const entries = body.entries ?? body[key] ?? (key === 'invoicingSignals' ? body.billingSignals : undefined);
    if (!Array.isArray(entries)) throw new Error(`${path} has no entries`);
    return [key, entries];
  }));
  return Object.fromEntries(pairs);
}

export async function discoverBookingResource(base, roomNumber = '8', fetcher = fetch) {
  const re = new RegExp(`\\b${roomNumber}\\b`);
  try {
    const schedRes = await fetcher(`${base}/api/schedule`);
    if (schedRes.ok) {
      const sched = await schedRes.json();
      const slots = Array.isArray(sched.slots)
        ? sched.slots
        : (sched.rooms ?? []).flatMap((r) => (r.slots ?? []).map((s) => ({ ...s, resource: s.resource ?? r.resource ?? r.id ?? r.name })));
      const hit = slots.find((s) => re.test(String(s.resource ?? '')));
      if (hit?.resource) return hit.resource;
    }
  } catch { /* fall back to public HTML */ }
  try {
    const html = await (await fetcher(`${base}/`)).text();
    for (const m of html.matchAll(/<option[^>]*value="([^"]*)"[^>]*>([^<]*)<\/option>/gi)) {
      if (re.test(m[1]) || re.test(m[2])) return m[1];
    }
  } catch { /* default below */ }
  return `pukuhuone ${roomNumber}`;
}

export function findSlotInSchedule(schedule, resource, weekday, start) {
  const slots = Array.isArray(schedule?.slots)
    ? schedule.slots
    : (schedule?.rooms ?? []).flatMap((r) =>
        (r.slots ?? []).map((s) => ({ ...s, resource: s.resource ?? r.resource ?? r.id ?? r.name })));
  return slots.find((s) => s.resource === resource && s.weekday === weekday && (s.start === start || s.startTime === start));
}
