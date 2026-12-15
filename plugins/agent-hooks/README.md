# Cross-Agent Transcript Capture Hooks (Claude Code, Codex CLI, Antigravity)

Subagents in Claude Code, OpenAI Codex CLI, and Google Antigravity are not
durable like `@earendil-works/pi-durable`. These hooks turn each agent's
ephemeral JSONL transcripts into a redacted, durable SQLite archive
(`<scratch>/cycle-transcripts.sqlite`) that attaches directly to a sealed cycle
OCI image as an **OCI 1.1 Referrer** (`loyly.cycle-provenance.v1`).

## 1. Enable hooks in your agent harness

| Harness | Install target | Template |
| --- | --- | --- |
| **Claude Code** | `.claude/settings.json` | `plugins/agent-hooks/claude.settings.json` |
| **OpenAI Codex CLI** | `.codex/hooks.json` (or `~/.codex/hooks.json`) | `plugins/agent-hooks/codex.hooks.json` |
| **Google Antigravity** | `.agents/hooks.json` (or `~/.gemini/antigravity-cli/hooks.json`) | `plugins/agent-hooks/antigravity.hooks.json` |

All three invoke `./bin/loyly-hook-capture`, which exits `0` in `<5ms` when no
cycle is active (zero overhead during normal work).

## 2. Activate during a `loyly-cycle` run

In Phase 1 (`prepare`), write the gitignored marker file:

```sh
printf '{"cycle":"04","scratch":"/tmp/loyly-cycle-04"}\n' > .loyly-active-cycle.json
```

As each subagent (`loyly-builder`, `loyly-grader`, `loyly-blind-reviewer`,
`loyly-auditor`) finishes (`SubagentStop` / `Stop` / `SessionEnd`), the hook:
1. Normalizes stdin JSON (`transcript_path` / `agent_transcript_path` / `transcriptPath`,
   `session_id` / `agent_id` / `conversationId`, `agent_type` / `role`).
2. Scans and redacts secrets via `gitleaks` (150+ provider rules) alongside
   structural/regex fallback patterns (`sk-ant-`, `sk-proj-`, `ghp_`,
   `github_pat_`, `AKIA...`, PEM private keys, `Bearer ...`, `api_key=...`) and
   host path prefixes.
3. Upserts the transcript into `<scratch>/cycle-transcripts.sqlite` (via
   `pod-babashka-go-sqlite3`, falling back to `loyly.node.sqlite` when absent)
   and writes `<scratch>/transcripts/<role>-<session_id>.jsonl`.

## 3. Fallback (no hooks configured) & attach to OCI 1.1 layout

If hooks are not configured in the current environment, capture collected
transcripts explicitly before sealing:

```sh
bin/loyly-clj cycle-oci capture-transcript \
  --scratch /tmp/loyly-cycle-04 \
  --file /path/to/subagent/transcript.jsonl \
  --role loyly-builder --session-id <id> --harness antigravity --event SubagentStop
```

Then snapshot via `VACUUM INTO` and attach to the sealed OCI cycle image:

```sh
bin/loyly-clj cycle-oci attach-provenance /tmp/loyly-cycle-04/provenance-spec.json
bin/loyly-clj cycle-oci verify-provenance /tmp/loyly-cycle-04/oci-layout
rm -f .loyly-active-cycle.json
```
