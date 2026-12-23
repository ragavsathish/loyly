import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";

function readJsonOpt(filePath) {
  if (!existsSync(filePath)) return null;
  try {
    return JSON.parse(readFileSync(filePath, "utf8"));
  } catch {
    return null;
  }
}

function querySqliteReadOnly(dbPath, sql) {
  if (!existsSync(dbPath)) return [];
  let db;
  try {
    db = new DatabaseSync(dbPath, { readOnly: true });
    return db.prepare(sql).all();
  } catch {
    return [];
  } finally {
    db?.close();
  }
}

function topTools(names) {
  const counts = new Map();
  for (const n of names) counts.set(n, (counts.get(n) || 0) + 1);
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1] || a[0].localeCompare(b[0]))
    .slice(0, 4)
    .map(([k, v]) => `${k}(${v})`);
}

function parseJsonLine(line) {
  try {
    return JSON.parse(line);
  } catch {
    return null;
  }
}

function num(v) {
  return Number(v || 0);
}

function stepToolNames(step) {
  return Array.isArray(step.tool_calls) ? step.tool_calls.map((tc) => tc?.name).filter(Boolean).map(String) : [];
}

function accumulateStep(acc, step) {
  if (!step) return acc;
  return {
    model: acc.model || String(step.model || ""),
    inputTokens: acc.inputTokens + num(step.input_tokens),
    cacheReadTokens: acc.cacheReadTokens + num(step.cache_read_tokens),
    outputTokens: acc.outputTokens + num(step.output_tokens),
    tools: acc.tools.concat(stepToolNames(step)),
  };
}

function summarizeTranscript(row) {
  const lines = String(row.transcript_jsonl || "").split("\n").filter(Boolean);
  const init = { model: "", inputTokens: 0, cacheReadTokens: 0, outputTokens: 0, tools: [] };
  const s = lines.map(parseJsonLine).reduce(accumulateStep, init);
  return {
    role: String(row.role || "unknown"),
    harness: String(row.harness || ""),
    sessionId: String(row.session_id || "").slice(0, 8),
    model: s.model || "—",
    lines: Number(row.line_count || lines.length),
    toolCalls: s.tools.length,
    topTools: topTools(s.tools),
    inputTokens: s.inputTokens,
    cacheReadTokens: s.cacheReadTokens,
    outputTokens: s.outputTokens,
  };
}

function readSteerInbox(cycleDir) {
  const steerDir = join(cycleDir, "steer");
  if (!existsSync(steerDir)) return [];
  return readdirSync(steerDir)
    .filter((f) => f.endsWith(".md"))
    .sort()
    .map((name) => ({ name, preview: readFileSync(join(steerDir, name), "utf8").slice(0, 160).trim() }));
}

function summarizeScores(scores) {
  const items = Array.isArray(scores?.items) ? scores.items : [];
  return { passed: items.filter((i) => i.verdict === "pass").length, total: items.length };
}

function parseAuditRow(row) {
  const parsed = typeof row.data === "string" ? parseJsonLine(row.data) || {} : {};
  return { id: String(row.id), stage: parsed.stage || "", outcome: parsed.outcome || "", at: parsed.at || "" };
}

function readDurableAuditEntries(cycleDir) {
  const dbPath = join(cycleDir, "cycle.PROTOTYPE.sqlite");
  const rows = querySqliteReadOnly(
    dbPath,
    "SELECT id, kind, data FROM entries WHERE kind = 'loyly.proto.audit.v1' ORDER BY id ASC LIMIT 200",
  );
  return rows.map(parseAuditRow);
}

function summarizeHealth(codeHealth) {
  if (!codeHealth) return null;
  return {
    passed: Boolean(codeHealth.passed),
    files: Number(codeHealth.files_checked || 0),
    min: Number(codeHealth.min_observed || 0),
  };
}

function summarizeOci(oci) {
  return oci ? { image: String(oci.image || ""), pushed: Boolean(oci.pushed) } : null;
}

function resolvePanelOutcome(panel) {
  return String(panel?.outcome || panel?.panel_outcome || "—");
}

function resolveCycleId(phases, scores) {
  return String(phases[0]?.cycle || scores?.cycle || "unknown");
}

/**
 * Read a sanitized, read-only snapshot of a Löyly pi-durable cycle directory.
 */
export function readCycleSnapshot(cycleDir) {
  if (!cycleDir || !existsSync(cycleDir)) {
    return { schema: "loyly.roam-cycle-snapshot.v1", ok: false, error: "cycle directory not found" };
  }
  const phases = querySqliteReadOnly(
    join(cycleDir, "cycle-audit.sqlite"),
    "SELECT id, cycle, phase, actor, status, summary FROM cycle_events ORDER BY id ASC",
  );
  const transcripts = querySqliteReadOnly(
    join(cycleDir, "cycle-transcripts.sqlite"),
    "SELECT session_id, role, harness, line_count, byte_size, captured_at, transcript_jsonl FROM transcripts ORDER BY captured_at ASC",
  );
  const scores = readJsonOpt(join(cycleDir, "scores.json"));
  const panel = readJsonOpt(join(cycleDir, "panel-assessment.json"));
  return {
    schema: "loyly.roam-cycle-snapshot.v1",
    ok: true,
    cycle: resolveCycleId(phases, scores),
    phases,
    roles: transcripts.map(summarizeTranscript),
    durableAudit: readDurableAuditEntries(cycleDir),
    scores: summarizeScores(scores),
    panelOutcome: resolvePanelOutcome(panel),
    codeHealth: summarizeHealth(readJsonOpt(join(cycleDir, "code-health.json"))),
    oci: summarizeOci(readJsonOpt(join(cycleDir, "oci.json"))),
    steerInbox: readSteerInbox(cycleDir),
  };
}
