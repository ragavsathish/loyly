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

function normalizeDerivedViews(body) {
  const invoicingSignals = body?.invoicingSignals ?? body?.billingSignals;
  if (!Array.isArray(body?.postedList) || !Array.isArray(body?.heaterSchedule)
      || !Array.isArray(invoicingSignals))
    return null;
  return { postedList: body.postedList, heaterSchedule: body.heaterSchedule,
    invoicingSignals };
}

export async function readDerivedViews(base, fetcher = fetch) {
  for (const path of ['/api/views', '/api/state']) {
    const combined = await fetcher(`${base}${path}`);
    if (combined.ok) {
      const normalized = normalizeDerivedViews(await combined.json());
      if (normalized) return normalized;
    } else if (combined.status !== 404) {
      throw new Error(`${path} HTTP ${combined.status}`);
    }
  }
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

export async function discoverCandidateApi(base, fetcher = fetch) {
  let bookingsPath = '/api/bookings';
  for (const candidatePath of ['/api/bookings', '/bookings']) {
    try {
      const res = await fetcher(`${base}${candidatePath}`);
      if (res.ok) { bookingsPath = candidatePath; break; }
    } catch { /* try next */ }
  }
  let schedulePath = '/api/schedule';
  for (const candidatePath of ['/api/schedule', '/api/state']) {
    try {
      const res = await fetcher(`${base}${candidatePath}`);
      if (res.ok) {
        const body = await res.json();
        if (Array.isArray(body?.slots) || Array.isArray(body?.rooms) || Array.isArray(body?.schedule)) {
          schedulePath = candidatePath;
          break;
        }
      }
    } catch { /* try next */ }
  }
  return { bookingsPath, schedulePath };
}

export async function releaseBooking(base, bookingsPath, bookingId, household, fetcher = fetch) {
  const attempts = [
    { path: `${bookingsPath}/${bookingId}`, method: 'DELETE' },
    { path: `${bookingsPath}/${bookingId}/cancel`, method: 'POST' },
    { path: `${bookingsPath}/${bookingId}/give-up`, method: 'POST' },
  ];
  let last = { status: 404 };
  for (const { path, method } of attempts) {
    const res = await fetcher(`${base}${path}`, {
      method,
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify({ household }),
    });
    const text = await res.text();
    let parsed = {};
    try { parsed = text ? JSON.parse(text) : {}; } catch { parsed = { body: text }; }
    last = { ...parsed, status: res.status };
    if (res.status !== 404 && res.status !== 405) return last;
  }
  return last;
}

function extractSlots(schedule) {
  if (Array.isArray(schedule?.slots)) return schedule.slots;
  if (Array.isArray(schedule?.schedule)) return schedule.schedule;
  return (schedule?.rooms ?? []).flatMap((r) =>
    (r.slots ?? []).map((s) => ({ ...s, resource: s.resource ?? r.resource ?? r.id ?? r.name })));
}

export async function discoverBookingResource(base, roomNumber = '8', fetcher = fetch) {
  const re = new RegExp(`\\b${roomNumber}\\b`);
  for (const path of ['/api/schedule', '/api/state']) {
    try {
      const schedRes = await fetcher(`${base}${path}`);
      if (schedRes.ok) {
        const slots = extractSlots(await schedRes.json());
        const hit = slots.find((s) => re.test(String(s.resource ?? '')) || re.test(String(s.resourceName ?? '')));
        if (hit?.resource) return hit.resource;
      }
    } catch { /* try next */ }
  }
  try {
    const html = await (await fetcher(`${base}/`)).text();
    for (const m of html.matchAll(/<option[^>]*value="([^"]*)"[^>]*>([^<]*)<\/option>/gi)) {
      if (re.test(m[1]) || re.test(m[2])) return m[1];
    }
  } catch { /* default below */ }
  return `pukuhuone ${roomNumber}`;
}

export function findSlotInSchedule(schedule, resource, weekday, start) {
  return extractSlots(schedule).find(
    (s) => s.resource === resource && s.weekday === weekday && (s.start === start || s.startTime === start),
  );
}
