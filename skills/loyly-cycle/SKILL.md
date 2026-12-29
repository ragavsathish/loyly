---
name: loyly-cycle
description: Run or orchestrate a Löyly clean-room regeneration, gating, independent grading, blind review, scoring, and optional plugin assays from any coding agent (Pi, Antigravity, Claude Code, Codex, Cursor) using the pure-Babashka Core CLI and standalone plain-file plugins.
---

# Löyly Cycle Skill

Use this skill when running, preparing, or auditing a Löyly clean-room cycle
from **any** coding agent (Pi `1.12+`, Antigravity, Claude Code, Codex, Cursor).
Core (`bin/loyly-clj`) is a minimal pure-Babashka (`bb`) instrument with zero
agent lock-in; optional plugins under `plugins/` communicate strictly through
plain versioned files on disk (`checklist.json`, `live-run.json`,
`verdicts.json`, `scores.json`, `score-receipt.json`, `code-health.json`,
`allure-results/*.json`, `oci.json`).

> **Choose the right weight for the task:** Do **not** force a full clean-room
> rebuild, OCI seal, or Bayesian posterior on day-to-day product edits unless
> the user explicitly asks for a scored clean-room cycle. See
> [`docs/wow/adopt.md`](../../docs/wow/adopt.md).

## Recommended Default for Real Projects: Lean Daily Loop (~60s)

1. **Specs & Affordances (Module B):** Keep behavior in `docs/plan/*/spec.feature`
   and UI contracts in `affordances.yaml` + DTCG `tokens.json`; validate with
   `bin/loyly-clj affordances check`.
2. **Incremental edit:** Patch the target slice directly (no `fence.sh` wipe).
3. **Fast verification:** Run `./harness/verify.sh` and optionally
   `plugins/senses-allure/bin/loyly-measure run <spec.json>`.
4. **Skip by default:** Omit clean-room rebuilds, OCI sealing, and Bayesian
   posterior until a scored cycle or release milestone needs them.

## Non-Negotiable Principles (Clean-Room Cycles)

1. **Docs are source of truth; `impl/` is disposable.** Never edit `raw/`. Keep
   `docs/wiki/` and `docs/plan/` stack-agnostic (no language/framework/DB names).
2. **Planning and building stay separate.** A fresh builder sees only the fenced
   clean-room cut (`harness/fence.sh`) and writes only under `impl/`.
3. **Builder, grader, blind reviewer, and auditor stay independent.**
   - Builder and black-box grader MUST use **different models**.
   - A blind reviewer (required when item `01-011` is selected) MUST be a fresh
     context-isolated subagent seeing **only** the refusal and question — no
     plan, candidate code, prior transcript, or inspection tools.
   - An auditor runs strictly **post-score, read-only** and may never modify
     `impl/` or `scores.json`.
4. **Commit before the cycle and pin one git SHA per repo.**
   - Ensure `git status --porcelain` is clean before `prepare`.
   - Pin product `source_commit`, harness `controller_commit`, container image
     digests, and distinct builder/grader/blind model IDs in `live-run.json`,
     and validate with `bin/loyly-clj check-live <live-run.json>`.
5. **Single canonical contract & instruction source:**
   - Schemas: `harness/schemas/` (`live-run.schema.json`,
     `panel-plan.schema.json`, `evidence-audit.schema.json`,
     `allure-lifecycle-result.schema.json`, `panel-summary.schema.json`,
     `panel-otel-metrics.schema.json`)
   - Instructions & panel plans: `harness/instructions/`
     (`builder-instruction.md`, `grader-instruction-01.md`,
     `grader-instruction-product.md`, `blind-agent-instruction.md`,
     `booking-core.panel.json`, `slot-lifecycle.panel.json`,
     `full-sauna.panel.json`, `whole-product.panel.json`)

## 6-Phase Pre-Registered Experiment Lifecycle

```text
prepare  →  build  →  grade  →  seal  →  ratify  →  audit
```

### 1. `prepare` — Calibrate instrument, pin contract, sterilize clean room

```sh
./harness/check.sh --local
bin/loyly-clj gen-checklist --out /abs/path/to/cycle-dir/checklist.json
bin/loyly-clj check-live /abs/path/to/cycle-dir/live-run.json
./harness/fence.sh /abs/path/to/fenced-room
```

### 2. `build` & `gate` — Isolated candidate synthesis + offline verification

Run a fresh builder against `/abs/path/to/fenced-room` using
`harness/instructions/builder-instruction.md`.

**Recommended with Pi `1.12+` (native providers incl. `google-ai-ultra`, Anthropic, OpenAI):**

```sh
# Keys stay on host; all file/bash tools execute inside --network none Docker.
# Add -e plugins/codescene-health/codescene-tool.ts opt-in for host-fenced CodeScene 10.00 gating.
pi --provider google-ai-ultra --model <gemini-neon|gemini-helium> \
   -e plugins/pi-sandbox/pi-docker-extension.ts \
   -e plugins/codescene-health/codescene-tool.ts \
   --docker-image <pinned-image:tag> --docker-network none
```

Verify the built candidate inside the clean room (boots `impl/start.sh 8901`,
checks `APP_MARKER`, runs `harness/probe.sh`, runs `impl/test.sh`):

```sh
(cd /abs/path/to/fenced-room && ./harness/verify.sh)
```

### 3. `grade` & `blind-review` — Independent black-box grading + `01-011`

Stage a clean grading room (`docs/` + running app + `checklist.json`, zero
`impl/` source exposed to the grader):

```sh
bin/loyly-clj grading-room prepare /abs/path/to/fenced-room /abs/path/to/cycle-dir/checklist.json /abs/path/to/grading-room
bin/loyly-clj grading-room verify /abs/path/to/grading-room
```

Run an independent **distinct-model** grader (e.g., Pi on a different model
family or `agy -p --sandbox`) with `harness/instructions/grader-instruction-product.md`
to produce `verdicts.json` and `surprises.json`.

For Löyly Sauna item `01-011`, run the fresh blind reviewer
(`harness/instructions/blind-agent-instruction.md`) and organism checks under
`harness/project/loyly/` (`bb --config harness/project/loyly/bb.edn ...`).

### 4. `score` & `audit-evidence` — Immutable Core scoring

```sh
bin/loyly-clj score <CC> --verdicts /abs/path/to/final-verdicts.json
bin/loyly-clj scoreboard <CC>
bin/loyly-clj audit-evidence /abs/path/to/evidence-audit-input.json
```

Never drop unreached items (`INV-6`); never rewrite `scores.json` after filing.

### 5. `seal` & `ratify` — Optional standalone plugins over plain files

Compose only the plugins the cycle needs:

- **Runtime Senses & Allure 3 (`plugins/senses-allure/`):**
  ```sh
  plugins/senses-allure/bin/loyly-measure list
  plugins/senses-allure/bin/loyly-measure run /abs/path/to/measure-spec.json
  plugins/senses-allure/bin/loyly-measure summary /abs/path/to/allure-results
  plugins/senses-allure/bin/loyly-measure diff /abs/path/to/base-allure /abs/path/to/curr-allure
  plugins/senses-allure/bin/loyly-measure gate /abs/path/to/allure-results
  plugins/senses-allure/bin/loyly-measure render --out /abs/path/to/report --receipt-dir harness/cycles/<CC> /abs/path/to/allure-results
  ```
- **OCI 1.1 Supply Chain Seal & Secret Scan (`plugins/oci-supply-chain/`):**
  ```sh
  plugins/oci-supply-chain/bin/loyly-oci plan|build|verify|push /abs/path/to/oci-spec.json
  plugins/oci-supply-chain/bin/loyly-oci attach-provenance|verify-provenance /abs/path/to/spec.json
  bin/loyly-oci-scan --format table oci-dir:/abs/path/to/oci-layout
  ```
  For cross-agent transcript capture (`Claude Code`, `Codex`, `Antigravity`),
  write `.loyly-active-cycle.json` (`{"cycle":"<CC>","scratch":"..."}`) and
  wire `./bin/loyly-hook-capture` using templates in `plugins/agent-hooks/`.
- **Bayesian Posterior via Scicloj `cmdstan-clj` / Stan NUTS (`plugins/bayesian-posterior/`):**
  ```sh
  STAN_HOME=/path/to/cmdstan plugins/bayesian-posterior/bin/loyly-posterior \
    --cycles-dir harness/cycles --model harness/project/loyly/model.json \
    --html /abs/path/to/posterior.html
  ```
  Add `--sbc` for Simulation-Based Calibration parameter recovery checks, or
  build `plugins/bayesian-posterior/Dockerfile` if CmdStan is not installed locally.
- **Level 2 Design Compiler (`plugins/design-compiler/`):**
  `bb plugins/design-compiler/check-purity.bb` and `plugins/design-compiler/export-design-cut.bb`.
- **Optional Crash-Resumable Orchestrator (`plugins/pi-durable-runner/`):**
  Use `plugins/pi-durable-runner/pi-extension.ts` (`pi -e ...`) only when
  unattended multi-hour SQLite checkpointing or Pi Roam timeline replay is needed.

## Verification & Harness Health Checks

```sh
./harness/check.sh --local                 # 3-repo SHARED oracle + adoption check (114/114)
bin/loyly-clj spec                         # Core + Slice 05 executable Gherkin specs (35/35)
bin/loyly-clj formal                       # Malli formal spine (I1-I13, C1-C5)
bin/loyly-clj lint:splint                  # Core Clojure style/idiom check
bin/loyly-clj analyze                      # Static AST dead-code & duplication check
harness/project/loyly/test.sh              # Standalone Löyly organism kit tests
plugins/<id>/test.sh                       # Per-plugin acceptance suites
```

Read `plugins/pi-durable-runner/PRODUCTION-CANDIDATE.md` before making any
production acceptance claim about a generated app or grading panel.
