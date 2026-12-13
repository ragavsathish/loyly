# Harness Architecture & Session Synthesis (2026-12)

> **Scope:** Documents the Löyly harness architecture changes, operational
> guardrails, and verified lessons from the December 2026 working session
> (`8a8acb9..5634318`), grounded in a dual-coder qualitative coding synthesis
> (`Gemini Flash` vs `GPT-6 Luna`, 13/14 codes at `κ = 0.74–1.00`).
>
> - Full dual-coder methodology, ICR table, claims, and verbatim quotes:
>   [`docs/research/2026-12-session-synthesis.md`](../research/2026-12-session-synthesis.md)
> - Immutable QualCoder / REFI-QDA archive (`raw/qda/`):
>   [`raw/qda/2026-12-loyly.qdpx`](../../raw/qda/2026-12-loyly.qdpx) ·
>   [`raw/qda/2026-12-loyly.qdc`](../../raw/qda/2026-12-loyly.qdc) ·
>   [`raw/qda/SHA256SUMS`](../../raw/qda/SHA256SUMS)
> - Pi & Docker runtime reference:
>   [`harness/pi-durable/README.md`](../../harness/pi-durable/README.md)

---

## 1. Core Architectural Posture: Adopt & Customize, Dogfood the Harness

The session established two hard boundaries for harness evolution:

1. **Adopt and customize — never build a generic mega-harness:** Upstream Löyly
   primitives (`harness/` oracle scripts, `harness/loyly-clj/`,
   `harness/pi-durable/`) are adopted per repository and customized to the
   organism's real probes, simulators, and policies rather than abstracted into
   an over-generalized framework. See [`adopt.md`](adopt.md).
2. **No privileged exception layer:** The harness itself (`loyly-clj`,
   `pi-durable`), deterministic offline simulators, and supporting assets follow
   the same specification, static-analysis, and Code Health bar as the
   generated product cells under `impl/`.

---

## 2. Harness Architecture Changes Delivered in This Session

```mermaid
flowchart LR
  H1["1. CodeScene 10 Wave<br/>112 / 112 Harness Files<br/>(46c9a93..41a96ee)"] --> H2["2. Builder Code Health Gate<br/>codescene-tool.ts<br/>Host-side + Ephemeral git<br/>(9d57c33, 5d6d53e, cb86232)"]
  H2 --> H3["3. Runtime Resilience<br/>Model Refresh + Timeout Clamps<br/>(6cf4324, builder_host.cljc)"]
  H3 --> H4["4. Offline Clojure Room<br/>Dockerfile.builder-clj<br/>Pre-warmed /opt/m2<br/>(73d96c7)"]
  H4 --> H5["5. OCI 1.1 Lineage<br/>cycle-02..11 + Dual Referrers<br/>oras discover verified<br/>(5634318)"]
```

### 2.1 CodeScene `10.00` Across the Entire Harness (`46c9a93..41a96ee`)

Six consecutive refactoring waves lifted all **112 / 112 scoreable harness
files** — including `loyly.posterior` (`2.74 -> 10.0`), `loyly.drivers`
(`3.39 -> 10.0`), every `.cljc` core module (`8499cf7`, `15630f3`, `edfb430`),
and every TypeScript and Squint ClojureScript/ESM module in
`harness/pi-durable/` (`41a96ee`, `cb86232`) — to **CodeScene Code Health
`10.00`**.

### 2.2 Sandbox-Fenced Host CodeScene Tool Inside Pi Builder (`9d57c33`, `5d6d53e`, `cb86232`)

[`harness/pi-durable/codescene-tool.ts`](../../harness/pi-durable/codescene-tool.ts)
exposes a host-side `code_health_review` tool directly to the isolated Pi
builder agent while keeping credentials (`CS_ACCESS_TOKEN`) and MCP execution
strictly on the host:

- **Workspace path fencing:** Resolves and rejects any path escaping the
  builder's mounted `impl/` workspace.
- **Non-git clean-room support (`5d6d53e`):** Because fenced clean rooms are
  exported via `git archive` (no `.git` directory), `@codescene/codehealth-mcp`
  previously failed on non-git files. `codescene-tool.ts` stages target files
  into an ephemeral `git init -q` temp directory on the host, runs the MCP
  review, and cleans up the staging directory.
- **Builder prompt integration:**
  [`harness/pi-durable/builder-instruction.md`](../../harness/pi-durable/builder-instruction.md)
  instructs the builder to invoke `code_health_review` on every created or
  edited implementation file and refactor before declaring completion.

### 2.3 Builder Runtime Resilience (`6cf4324`, `pi-builder-extension.ts`)

- **Model catalog refresh fallback (`6cf4324`):** When a pinned provider/model
  identifier (e.g. `openai-codex/gpt-6-luna`) is absent from Pi's initial
  cached registry, [`pi-builder-extension.ts`](../../harness/pi-durable/pi-builder-extension.ts)
  refreshes the model catalog before failing the build.
- **Bash timeout clamping:** Always pass **both**
  `LOYLY_BASH_TIMEOUT_FLOOR_SECONDS=120` and
  `LOYLY_BASH_TIMEOUT_CEILING_SECONDS=300` when driving `builder-host` so
  `loyly.builder-host/clamp-bash-timeout` returns a finite timeout even when a
  model omits `timeout` on a `bash` tool call.

### 2.4 Offline Clojure 1.12 Builder Image (`73d96c7`)

[`harness/pi-durable/Dockerfile.builder-clj`](../../harness/pi-durable/Dockerfile.builder-clj)
builds `loyly-builder-clj:latest` (Java 21 + Clojure CLI 1.12 + Babashka +
Node.js 22 + Squint) with a pre-warmed `/opt/m2` Maven cache and
`_remote.repositories` markers stripped so clean-room Clojure builds succeed
reliably as a non-root user under `--network none`.

### 2.5 OCI 1.1 Cycle Lineage & Provenance Referrers (`5634318`)

All cycles `ghcr.io/ragavsathish/loyly:cycle-02` through `cycle-11` are pushed
to GHCR with dual OCI 1.1 referrers bound to the image manifest digest and
verified with `oras discover`:

- `application/vnd.loyly.pi-provenance.v1` (pinned commits, scores, Pi SQLite
  audit & session trail)
- `application/vnd.loyly.infra-state.v1` (sanitized builder/grader runtime
  environment & image digests)

---

## 3. Four-Stage Verification & Promotion Pattern (Cross-Repo Field Finding)

Operating the harness across 20 cycles on the companion organism (`kipina`)
surfaced two structural harness lessons directly applicable to every Löyly
adoption:

1. **Four-stage adversarial loop (`Builder → Independent Grader → Fresh Blind Refusal Reviewer → Independent Evidence Auditor`):**
   Headline checklist passes (`20/20`) can still mask concurrency races,
   stubbed UI handlers, or missing schema mappings recorded in `surprises.md`.
   Requiring a fresh blind refusal reviewer plus an independent evidence
   auditor to inspect raw logs and artifacts turned silent escapes into
   actionable probe updates before promotion.
2. **Incremental promotion beats repeated cold rebuilds of already-verified slices:**
   Once a slice passes all four stages and earns explicit operator acceptance,
   promoting it into the verified baseline before cutting the next slice avoids
   regression churn in previously solved slices.

---

## 4. Qualitative Synthesis & Epistemic Hygiene

Applying the QualCoder v2 dual-coder workflow (`Gemini Flash` vs `GPT-6 Luna`,
46 excerpts: 24 human operator turns + 22 system/git/OCI records) reinforced
three documentation and governance rules for the harness:

- **Single-operator transparency (Rules 1 & 3):** In a single-operator session
  (`Y = 1`), operator preferences are recorded as design intent (`record only`
  when backed by commits/digests, never claimed as multi-stakeholder consensus).
- **Human vs. system separation (Rule 4):** Operator turns and machine-emitted
  verification records are stored and analyzed in separate tracks.
- **REFI-QDA auditability:** Full study archives (`agreement.md`, `evidence.md`,
  `synthesis.md`, codebook, and coded excerpts) are archived immutably under
  `raw/qda/` (with `SHA256SUMS`) so external reviewers can inspect or extend the study.

---

## 5. Tier 1 & Tier 2 Harness Improvements Landed (`@cycle-027`..`@cycle-032`) & Remaining Open Items

**Landed & verified (`53/53` Gherkin scenarios, CodeScene `10.00`):**
- **`@cycle-027` Bash timeout bridge (`pi-builder-extension.ts` + `loyly.builder-host`):** Fixed the CLJS `nil` → JS `null` rewrite leak in `applyClampedTimeout` so `null`/`undefined` rewrites never inject `{ timeout: null }` into Pi's `bash` tool, and hardened `clamp-bash-timeout` to clamp `NaN`, `Infinity`, and non-positive values safely to `floor`.
- **`@cycle-028` Independent Evidence Auditor (`loyly.evidence.audit` + `bin/loyly-clj audit-evidence` + `evidence-audit.schema.json`):** First-class `loyly.evidence-audit.v1` receipt and Markdown report inspecting verdict evidence substance, unresolved surprises, blind-review usability, and optional Code Health receipts while preserving `original_score_unchanged: true`.
- **`@cycle-029` Ratified Code Health Gate Receipt (`loyly.code-health` + `codescene-tool.ts`):** Pure `loyly.code-health.v1` evaluator/validator enforcing a configurable minimum score floor across authored candidate files plus executable workspace path-fencing verification.
- **`@cycle-030` Generation Mode Contract (`live-run.schema.json` + `formal/models.clj` + `loyly.live-contract`):** Formalized `generation_mode` (`"clean-room"` vs `"incremental-slice"`) and pinned prior `baseline_seed` validation across both JSON Schema (Ajv) and formal Malli models.
- **`@cycle-031` Read-Only Non-Root `tmpfs` & OCI 1.1 Qualitative Study Referrers (`loyly.measure.exec` + `loyly.oci.study` + `cycle-oci attach-study|verify-study`):** Enforced `mode=1777` on `/tmp` and extra writable data `tmpfs` mounts, and added `application/vnd.loyly.qualitative-study.v1` OCI 1.1 referrers packing `.qdpx` + `.qdc` + `study-meta.json`.
- **`@cycle-032` Qualitative ICR Gate & Discovery Integration (`loyly.evidence.qualitative` + `docs/wow/discovery.md`):** Codified Local Practice Rules 1–6 in Discovery and added pure dual-coder independence, per-code Cohen's `κ ≥ 0.61`, and Rule 3 single-operator claim checks.

**Remaining open items:**
1. **Cycle 11 acceptance gate (`PRODUCTION-CANDIDATE.md`):**
   `ghcr.io/ragavsathish/loyly:cycle-11` scored `23/23` and pushed cleanly with
   OCI 1.1 referrers, but its specialist panel remains
   `panel_outcome: "not-ready"` — see
   [`harness/pi-durable/PRODUCTION-CANDIDATE.md`](../../harness/pi-durable/PRODUCTION-CANDIDATE.md).
2. **Qualitative codebook `E~` sharpening:**
   In the `2026-12-loyly` study, `E~` (`MIXED`) scored `κ = 0.31` because open
   questions were conflated with mixed empirical results; restricting `E~`
   strictly to mixed empirical results lifts all 14 codes to `κ ≥ 0.74`.
