import assert from "node:assert/strict";
import { mkdtempSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { readCycleSnapshot } from "../reader.mjs";

test("readCycleSnapshot extracts phases, multi-role transcripts, scores, and steer inbox read-only", () => {
  const dir = mkdtempSync(join(tmpdir(), "loyly-roam-test-"));
  try {
    const auditDb = new DatabaseSync(join(dir, "cycle-audit.sqlite"));
    auditDb.exec("CREATE TABLE cycle_events (id INTEGER PRIMARY KEY, cycle TEXT, phase TEXT, actor TEXT, status TEXT, summary TEXT)");
    auditDb
      .prepare("INSERT INTO cycle_events (cycle, phase, actor, status, summary) VALUES (?, ?, ?, ?, ?)")
      .run("16", "prepare", "coordinator", "passed", "Pinned contract");
    auditDb
      .prepare("INSERT INTO cycle_events (cycle, phase, actor, status, summary) VALUES (?, ?, ?, ?, ?)")
      .run("16", "build-gate", "c16-builder", "passed", "Built Elixir/Ash offline");
    auditDb.close();

    const txDb = new DatabaseSync(join(dir, "cycle-transcripts.sqlite"));
    txDb.exec(
      "CREATE TABLE transcripts (session_id TEXT, role TEXT, harness TEXT, last_event TEXT, sha256 TEXT, line_count INTEGER, byte_size INTEGER, captured_at TEXT, transcript_jsonl TEXT)",
    );
    const jsonl = JSON.stringify({
      model: "gemini-4-neon-high",
      input_tokens: 12000,
      cache_read_tokens: 8000,
      output_tokens: 450,
      tool_calls: [{ name: "run_command" }, { name: "edit_file" }],
    });
    txDb
      .prepare("INSERT INTO transcripts VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")
      .run("d9b0c217-test", "builder", "pi-durable", "done", "abc", 1, jsonl.length, "2026-12-20T00:00:00Z", jsonl);
    txDb.close();

    writeFileSync(join(dir, "scores.json"), JSON.stringify({ cycle: "16", items: [{ id: "01-001", verdict: "pass" }] }));
    writeFileSync(join(dir, "panel-assessment.json"), JSON.stringify({ outcome: "ready" }));
    writeFileSync(join(dir, "code-health.json"), JSON.stringify({ passed: true, files_checked: 56, min_observed: 10.0 }));
    mkdirSync(join(dir, "steer"));
    writeFileSync(join(dir, "steer", "01-note.md"), "Check mobile breakpoint on /manage");

    const snap = readCycleSnapshot(dir);
    assert.equal(snap.ok, true);
    assert.equal(snap.cycle, "16");
    assert.equal(snap.phases.length, 2);
    assert.equal(snap.roles.length, 1);
    assert.equal(snap.roles[0].role, "builder");
    assert.equal(snap.roles[0].toolCalls, 2);
    assert.equal(snap.roles[0].outputTokens, 450);
    assert.equal(snap.scores.passed, 1);
    assert.equal(snap.panelOutcome, "ready");
    assert.equal(snap.codeHealth.min, 10);
    assert.equal(snap.steerInbox.length, 1);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test("readCycleSnapshot returns ok=false cleanly for missing directory", () => {
  const snap = readCycleSnapshot("/nonexistent/loyly/cycle");
  assert.equal(snap.ok, false);
});
