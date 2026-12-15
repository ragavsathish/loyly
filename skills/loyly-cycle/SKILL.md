---
name: loyly-cycle
description: Run or orchestrate a Löyly clean-room regeneration, gating, independent grading, blind review, scoring, and post-score panel cycle from any coding agent using the minimal loyly-clj adapter primitives and canonical harness tools.
---

# Löyly Cycle Skill

Use this skill when running, preparing, or reassessing a Löyly clean-room cycle
from **any** coding agent (Codex, Cursor, Pi, Claude, Antigravity) without
maintaining agent-specific harness adapters.

> **Choose the right weight for the task:** Do **not** force a full clean-room
> rebuild, OCI packaging, or Bayesian posterior on day-to-day product edits
> unless the user explicitly asks for a scored clean-room cycle. See
> [`docs/wow/adopt.md`](../../docs/wow/adopt.md) for the full decision tree.

## Recommended Default for Real Projects: Lean Daily Loop (Incremental, ~60s)

When iterating on an existing codebase or adopting this harness on a new
project, default to **Modules B + D** without clean-room regeneration:

1. **Specs & Affordances (Module B):** Keep behavior in `spec.feature` (or your
   spec format) and UI contracts in `affordances.yaml` + DTCG `tokens.json`;
   validate with `bin/loyly-clj affordances check`.
2. **Incremental edit:** Patch only the target slice/feature directly (no
   `fence.sh` wipe, no full-app regeneration).
3. **Fast verification (Module D):** Run the offline gate (`./harness/verify.sh`),
   parallel specialist probes (`Playwright` UI, concurrency `protocol`,
   `OpenTelemetry`), and/or `bin/loyly-clj measure run` (`hardening` / `ops`).
4. **Skip by default:** Omit full clean-room cycles (`Module C`), OCI 1.1
   provenance (`Module E`), and Bayesian posterior (`Module F`) until a release
   milestone, compliance requirement, or large-scale noisy test suite actually
   needs them.

Use the **6-Phase Clean-Room Lifecycle** below only when running an official
scored clean-room regeneration cycle (proving `docs/plan/` alone reproduces the
whole app from zero).

## Non-Negotiable Principles (Clean-Room Cycles)

1. **Docs are source of truth; `impl/` is disposable.** Never edit `raw/`. Keep
   `docs/wiki/` and `docs/plan/` stack-agnostic (no language/framework/DB names).
2. **Planning and building stay separate.** A fresh builder sees only the fenced
   clean-room cut and writes only under `impl/`.
3. **Builder, grader, blind reviewer, and auditor stay independent.**
   - Builder and black-box grader MUST use **different models**.
   - A blind reviewer (required when item `01-011` is selected) MUST be a fresh
     context-isolated subagent seeing **only** the refusal and question — no
     plan, configuration, candidate code, prior transcript, or inspection tools.
   - An **auditor** (`loyly-auditor`) runs strictly **post-score, read-only**
     in the `audit` phase: it reads all sealed evidence + `measure diff` to
     produce a 1-page Findings Brief + optional draft `Decision D*` for the
     operator, and may never modify `impl/`, `scores.json`, or mint acceptance.
4. **Commit before the cycle, pin one git SHA per repo, and get operator approval.**
   - **Always commit first:** Before preparing or launching any scored cycle,
     commit all pending spec, affordance, UX golden, and harness changes so
     `git status --porcelain` is completely clean. Never run a scored cycle
     against uncommitted edits.
   - **Present only one git SHA per repo + external runtime pins** for operator
     approval (a clean git commit SHA already cryptographically pins every spec,
     affordance, token, golden, instruction, wrapper, and panel file in the tree
     — do not dump per-file SHA-256 lists):
     - Product `source_commit` (7-char SHA in approval, full 40-char SHA in JSON contract) + selected slices/item count
     - Harness `controller_commit` (7-char SHA in approval, full 40-char SHA in JSON contract)
     - External runtime pins outside git: container/VM image digest(s) and builder/grader/blind model IDs
5. **Single canonical prompt & schema source.** Always use the files under
   `harness/pi-durable/` rather than copying them per agent:
   - Builder instruction: `harness/pi-durable/builder-instruction.md`
   - Grader instruction: `harness/pi-durable/grader-instruction-01.md` (or `grader-instruction-product.md`)
   - Blind reviewer instruction: `harness/pi-durable/blind-agent-instruction.md`
   - Allure schema: `harness/pi-durable/allure-lifecycle-result.schema.json`
   - Default panel plan: `harness/pi-durable/booking-core.panel.json`

## 6-Phase Pre-Registered Experiment Lifecycle

> **Phase 0 (Upstream Discovery):** Before `prepare`, author stack-agnostic DNA
> from raw interviews, UX goldens, Big-Picture & clean-room Event Storming,
> Event Modeling, Bounded Contexts, C4 Architecture, and disposable Technical
> Discovery `spikes/` — see [`docs/wow/discovery.md`](../../docs/wow/discovery.md).

```text
prepare  →  build  →  grade  →  seal  →  ratify  →  audit
```

| Phase | Pre-Registered Experiment Role | Underlying Formal Spine / Commands |
| --- | --- | --- |
| **`prepare`** | Calibrate the instrument (`instrument` profile + `harness/check.sh`), pre-register & approve pinned contract, sterilize bench (`fence.sh`) | `prepare` |
| **`build`** | Fresh `builder` synthesizes `impl/` and passes offline `unit` gate (max 3 retries) → freeze & barcode `candidateSha256` | `build → gate` |
| **`grade`** | Independent black-box `grader` (`acceptance`) + orthogonal `panel` specialists (`ui-ux`, `protocol`, `telemetry`) + fresh `blind` reviewer (`usability`) + HTTP probe → deterministic scorer files immutable `scores.json` & `panel-assessment.json` | `grade → blind-review → score → panel` |
| **`seal`** | Archive runnable `/app` + raw `/cycle/allure-results/` (no `allure-report/`) into immutable OCI image `:cycle-NN` + `oci.json`, verified by `deploy/smoke` and `post-release/audit-trail` | `cycle-oci build|verify` + `measure` (`vv-minimal`) |
| **`ratify`** | Primary V&V decision on minimal core (`vv-minimal`: `unit`, `acceptance`, `usability`, `ui-ux`, `smoke`, `audit-trail`); fails → fix `docs/plan/` and loop | Primary endpoint sign-off (`done`) |
| **`audit`** | Optional secondary assays (`hardening` / `ops`) run directly against sealed `:cycle-NN` (`scores.json` untouched), then read-only `auditor` produces 1-page Findings Brief + optional draft `Decision D*` for operator to **accept** or **loop** | `measure` (`hardening` / `ops` / `summary` / `diff`) + read-only `loyly-auditor` |

### Option A — Ratified Automated Run (Pi Durable)

For scored production runs, use the ratified Pi durable driver (formal LTS spine
`prepare -> build -> gate -> grade -> blind-review -> score -> panel -> done`):

```sh
bin/loyly-cycle --check /abs/path/to/live-run.json
bin/loyly-cycle --run /abs/path/to/live-run.json
```

For a post-score panel-only reassessment (preserves original filed score & audit):

```sh
bin/loyly-panel-reassess --check /abs/path/to/reassessment.json
bin/loyly-panel-reassess --run /abs/path/to/reassessment.json
```

### Option B — Skill-Driven Agent Orchestration (Minimal Adapter Core)

When orchestrating the 6 phases directly from an agent using subagents/Compose,
enforce every phase boundary with the legacy scripts and the stateless
`bin/loyly-clj` primitives:

1. **`prepare`** — Verify clean instrument, fence clean room, derive checklist:
   ```sh
   ./harness/check.sh --local
   ./harness/fence.sh /abs/path/to/fenced-room
   bb harness/gen_checklist.clj --out /abs/path/to/checklist.json
   ```
   Verify `git status --porcelain` is clean and the committed `source_commit` /
   `controller_commit` SHAs and external runtime pins match before launching any agent.

2. **`build` & `gate`** (max 3 attempts) — Point a fresh builder agent at the
   fenced room with `harness/pi-durable/builder-instruction.md`. After each
   attempt:
   - Check cache hygiene (strip `node_modules`/`.tmp` before digesting):
     ```sh
     bin/loyly-clj adapter candidate /abs/path/to/candidate-input.json
     ```
     Input shape: `{"room": "/abs/path/to/fenced-room", "mode": "sealed"}`
   - Ratify with the independent gate inside the candidate room:
     ```sh
     ./harness/verify.sh
     ```
   - Decide retry vs advance (`"build"`, `"grade"`, or terminal):
     ```sh
     bin/loyly-clj adapter decide /abs/path/to/decide-input.json
     ```
     Input shape:
     ```json
     {
       "attempt": 1,
       "build": {"status": "completed"},
       "gate": {"status": "completed", "result": {"passed": true, "candidateSha256": "<64-hex>"}}
     }
     ```

3. **`grade`** — Build the verified private grading room (copies selected plans,
   candidate `impl/`, `checklist.json`, and `allure-lifecycle-result.schema.json`,
   and writes `.grading-room.json`):
   ```sh
   bin/loyly-clj grading-room prepare /abs/path/to/fenced-room /abs/path/to/checklist.json /abs/path/to/grading-room
   bin/loyly-clj grading-room verify /abs/path/to/grading-room
   ```
   Run an independent black-box grader (**different model** from builder) using
   `harness/pi-durable/grader-instruction-01.md` (or `grader-instruction-product.md`).
   Validate the raw evidence and compute `nextPhase` (`"blind-review"` or `"score"`):
   ```sh
   bin/loyly-clj adapter evidence /abs/path/to/evidence-input.json
   ```
   Input shape includes paths for `room`, `checklist`, `verdicts`, `surprises`,
   `rawAllureDirs` (plus optional `blindAllureDir` and optional `seals` overriding
   `graderTool` / `blindTool`).

4. **`blind-review`** *(required before `score` when `01-011` is selected)* —
   Prepare the isolated packet (reads either `work/blind-review-011.txt` or
   `work/shards/*/blind-review-011.txt`), run a fresh context-isolated subagent
   with `harness/pi-durable/blind-agent-instruction.md`, verify its suggested
   booking over live HTTP against a fresh candidate copy, and file supplemental Allure:
   ```sh
   bin/loyly-clj blind-review prepare <grading-room> <packet-dir>
   # invoke fresh isolated blind subagent on <packet-dir> ONLY
   bin/loyly-clj blind-review probe <packet-dir> <review.json> <grading-room> [<request.json>] <probe-dir>
   bin/loyly-clj blind-review file <packet-dir> <review.json> <grading-room> <probe-dir> <blind-allure-dir>
   ```

5. **`score`** — File immutable verdicts against the derived checklist:
   ```sh
   bb harness/score.clj <CC> --verdicts /abs/path/to/final-verdicts.json
   bb harness/scoreboard.clj <CC>
   ```
   Never drop unreached items; never rewrite `scores.json` after filing.

6. **`panel`** *(strictly AFTER `score`)* — Run specialist probes against the
   frozen candidate using `harness/pi-durable/booking-core.panel.json`, then
   evaluate panel readiness without altering the filed score:
   ```sh
   bin/loyly-clj adapter panel /abs/path/to/panel-input.json
   ```
   Input shape includes `plan`, `checklist`, `verdicts`, `surprises`, `runtime`,
   `rawAllureDirs`, `blindAllureDir`, and `specialistDirs` as an object mapping
   check ID to Allure directory (`{"browser": "...", "protocol": "...", "telemetry": "..."}`).
   A `not-ready` panel outcome remains visible and blocks acceptance, while
   leaving `scores.json` untouched (`original_score_unchanged: true`).

## Room Sandboxing (`docker` | `vm` | `host`) & Per-Project Compose

`docker-compose` is a ratified target runtime alongside `gondolin-qemu-vm`.
Check available isolation backends and execute rooms through one unified contract:

```sh
bin/loyly-clj sandbox detect
bin/loyly-clj sandbox validate-compose harness/project/<project>/compose.yml [service]
bin/loyly-clj sandbox plan /abs/path/to/sandbox-spec.json
bin/loyly-clj sandbox run  /abs/path/to/sandbox-spec.json
```

Backends:
- **`docker` (ratified default when no KVM):** Native-speed container isolation — supports
  either a single pinned `image` (`docker run --rm --init --network none --cap-drop ALL --pids-limit 256`)
  or a **per-project Compose YAML** following four fixed conventions:
  - **File:** `harness/project/<project>/compose.yml` (or explicit `"compose"` path).
  - **Service:** `app` by default (or explicit `"service"` in the spec).
  - **Network:** Compose `default` network only — harness locks `default: {internal: true}`
    (sidecars talk over Compose DNS with zero internet egress; custom/external networks refused).
  - **Guardrails & mounts:** `privileged`, `cap_add`, `devices`, `ports`, `build:`,
    `network_mode: host`, and host bind mounts are refused; Löyly's override applies
    `init: true`, `cap_drop: [ALL]`, host `uid:gid`, and the phase's `:ro`/`:rw` mounts,
    then tears down with `docker compose down -v --remove-orphans`.
- **`vm`:** Gondolin QEMU VM daemon (`harness/pi-durable/gondolin-vm.ts`).
- **`host`:** Fenced directory only (for fixtures or pre-sandboxed environments).

## Cycle-as-OCI-Image Packaging & Provenance (`loyly.cycle-oci.v1`)

Package a scored cycle into a runnable, audit-bound OCI image (`/app` + raw
`/cycle/allure-results/`, refusing derived `allure-report/`) without committing
`impl/` to git (see `harness/specs/cycle-oci.md`), and attach durable SQLite
provenance as an **OCI 1.1 Referrer** (`loyly.cycle-provenance.v1`):

```sh
bin/loyly-clj cycle-oci plan               /abs/path/to/oci-spec.json
bin/loyly-clj cycle-oci build              /abs/path/to/oci-spec.json
bin/loyly-clj cycle-oci verify             <CC>
bin/loyly-clj cycle-oci push               <CC>
bin/loyly-clj cycle-oci deploy             check|preview|up|outputs|destroy /abs/path/to/deploy-spec.json
bin/loyly-clj cycle-oci attach-provenance  /abs/path/to/provenance-spec.json
bin/loyly-clj cycle-oci verify-provenance  [--require-sessions] /abs/path/to/oci-layout
bin/loyly-clj cycle-oci attach-infra-state /abs/path/to/infra-state-spec.json
bin/loyly-clj cycle-oci verify-infra-state /abs/path/to/oci-layout
bin/loyly-clj cycle-oci attach-study       /abs/path/to/study-spec.json
bin/loyly-clj cycle-oci verify-study       /abs/path/to/oci-layout
bin/loyly-clj cycle-oci scan-secrets       /abs/path/to/file
bin/loyly-oci-scan --format table          oci-dir:/abs/path/to/oci-layout
bin/loyly-clj cycle-oci discover|oras-attach|push-referrers <args...>
```

Before pushing any cycle image or referrer bundle to a registry, run
`bin/loyly-oci-scan` (see [`plugins/oci-supply-chain/skills/loyly-oci-scan/SKILL.md`](../../plugins/oci-supply-chain/skills/loyly-oci-scan/SKILL.md))
to verify zero leaked credentials, unredacted state keys, or host path leaks.

### Non-Durable Subagent Transcript Capture (Claude Code, Codex CLI, Antigravity)

When running this skill with non-durable subagents (instead of `pi-durable`):

1. **Activate at `prepare`:** write the gitignored pointer file so hooks capture
   transcripts only while a cycle is active:
   ```sh
   printf '{"cycle":"<CC>","scratch":"/abs/path/to/cycle-scratch"}\n' > .loyly-active-cycle.json
   ```
2. **Automatic hook capture:** configure `./bin/loyly-hook-capture` using the
   templates in `plugins/agent-hooks/` (`claude.settings.json`, `codex.hooks.json`,
   `antigravity.hooks.json`). On `SubagentStop` / `Stop` / `SessionEnd`, it
   normalizes stdin JSON across all three harnesses, scans/redacts secrets
   (`gitleaks` + structural/regex fallback) and host paths, and upserts into
   `<scratch>/cycle-transcripts.sqlite` via `pod-babashka-go-sqlite3`.
3. **Explicit fallback (if hooks are not configured) & OCI attachment at `seal`:**
   ```sh
   bin/loyly-clj cycle-oci capture-transcript \
     --scratch /abs/path/to/cycle-scratch \
     --file /abs/path/to/subagent/transcript.jsonl \
     --role loyly-builder --session-id <id> --harness antigravity --event SubagentStop
   bin/loyly-clj cycle-oci attach-provenance /abs/path/to/provenance-spec.json
   bin/loyly-clj cycle-oci verify-provenance --require-sessions /abs/path/to/oci-layout
   rm -f .loyly-active-cycle.json
   ```
   Always verify with `--require-sessions` (confirming `"has_session_lineage": true`
   and 3 layers) so Builder & Grader session lineage is never silently omitted.

## Allure 3 Lifecycle Measurements (`loyly.measure-allure.v1` & `loyly.allure`)

Keep first-cycle ratification minimal (Verification & Validation first), then
layer hardening and NFR/operational measurements directly against the **sealed
OCI image** (executed via `loyly.probes.{pre-build,oci}` `.cljs` modules)
without modifying `scores.json`. All selectors and outputs preserve exact
`lifecycle` (`pre-production`, `deploy`, `release`, `post-release`) and
`technique` names from `allure-lifecycle-result.schema.json`:

```sh
bin/loyly-clj measure list
bin/loyly-clj measure run     /abs/path/to/measure-spec.json
bin/loyly-clj measure summary /abs/path/to/allure-results [/abs/path/to/postbuild-results]
bin/loyly-clj measure diff    /abs/path/to/baseline-allure /abs/path/to/current-allure
bin/loyly-clj measure pack    /abs/path/to/allure-results /abs/path/to/bundle.zip
bin/loyly-clj measure unpack  /abs/path/to/bundle.zip /abs/path/to/dest-dir
bin/loyly-clj measure gate    /abs/path/to/allure-results
bin/loyly-clj measure render  --out /abs/path/to/report --receipt-dir /abs/path/to/harness/cycles/<CC> /abs/path/to/allure-results
```

- `"profile": "vv-minimal"` **(default — first-cycle ratification core):**
  `unit`, `smoke`, `audit-trail` (completing the 6-technique minimal V&V core
  alongside grader `acceptance`, blind `usability`, and Playwright `ui-ux`).
- `"profile": "hardening"` *(post-ratification, runs directly against sealed OCI `image` under `--read-only --tmpfs /tmp`)*:
  `coverage`, `mutation` (`acorn` AST), `property-based` (`fast-check`), `fuzz`, `api-spec`,
  `http-record-replay`, `restore-verification`, `recovery-verification`, `chaos`, `logs`.
- `"profile": "ops"` *(post-ratification NFR & release readiness against sealed OCI `image`)*:
  `service-latency`, `benchmark` (`autocannon`), `load` (`autocannon`), `performance`, `profiling`, `metrics`,
  `workload-health`, `network-connectivity`, `network-isolation`,
  `runtime-file-activity`, `runtime-process-activity`, `configuration`,
  `tap-compare`, `promotion-analysis`.
- `"profile": "instrument"` *(harness self-checks, separate from product evidence)*:
  `formal-verification`, `lint`, `type-check`, `regression`.
- Also accepts exact Allure selectors: `"lifecycle": "pre-production|deploy|release|post-release"` or `"techniques": ["unit", "mutation", ...]`.

## Verification & Formal Checks

Before claiming the harness itself is healthy, run all 8 suites:

```sh
bin/loyly-clj analyze                                          # clj-kondo, splint, AST deps/dead-code, product-literal rules
bin/loyly-clj spec                                             # 1-to-1 executable Gherkin specs
bin/loyly-clj formal                                           # theory A (I1-I13) + cycle LTS C (C1-C5)
bin/loyly-clj demo                                             # Babashka end-to-end smoke
bin/loyly-clj node smoke                                       # Node nbb end-to-end smoke
npm --prefix harness/pi-durable run check                      # TypeScript check of minimal Pi/Gondolin shims
npm --prefix plugins/oci-supply-chain/deploy run check         # TypeScript check of optional Pulumi deploy plugin
./harness/check.sh --local                                     # legacy oracle + three-repo adoption check
```

Read `harness/pi-durable/PRODUCTION-CANDIDATE.md` before making any acceptance
claim about a generated app or grading panel.
