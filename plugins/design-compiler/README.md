# Design Compiler (`plugins/design-compiler/`)

This optional Löyly plugin provides the **domain/logic half of Level 2** inside
Löyly's **Human-Centered Design (HCD / ISO 9241-210)** clean-room architecture—
compiling stack-free **Allium 3** and **Gherkin** specifications into
machine-checked design documents (`openapi.json`, Mermaid class/ER/state/policy
charts) and grader-side oracle evidence (`otel-traces.json`, `oracle-traces.jsonl`,
Allure 3).

Its first backend is **Pure-Ash ETS** ([`ash/`](ash/)), containerized in Elixir
Docker (`loyly-design-compiler-ash:latest`), leaving room for additional Level 2
domain compilers (e.g., Quint or P) under sibling backend folders without
changing the plugin boundary.

![Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)](../../docs/wow/diagrams/three-level-spec-design-cycle.jpg)

## How It Fits Löyly's Human-Centered Architecture (ISO 9241-210)

**Ash compiles the *system/domain design*, not the *human/interaction design*.**
Full HCD connects four tiers in an iterative loop:

| Tier | ISO 9241-210 HCD Phase | Artifacts & Owners | Role |
| --- | --- | --- | --- |
| **Level 0 — HCD Discovery** | Understand & specify context of use | `raw/interviews/`, `raw/ux-goldens/`, `raw/sources/` + [`plugins/qualitative-qda/`](../qualitative-qda/) (REFI-QDA + Cohen's κ) | Grounds every requirement in immutable human/user evidence before specification begins. |
| **Level 1 — Stack-Free Spec** | Specify user & domain requirements | `docs/wiki/`, Event Modeling, **Gherkin (`spec.feature`)**, **Allium 3 (`allium/*.allium` surfaces & guarantees)**, `affordances.yaml` | **What & Why** — 100% stack-free user needs, domain invariants, acceptance scenarios, and refusal expectations. |
| **Level 2 — Dual Design** | Produce design solutions | • **Human / Interaction Design:** `raw/ux-goldens/`, `affordances.yaml`, W3C DTCG `tokens.json`, WebMCP<br>• **Domain Design Compiler (`plugins/design-compiler/`):** Pure-Ash ETS partitioned by [`export-design-cut.bb`](export-design-cut.bb) into `builder-design/` (`openapi.json` + `diagrams/*.mmd`) and `grader-oracle/` (`otel-traces.json` + `oracle-traces.jsonl` + Allure 3) | Pairs human ergonomics with machine-checked state machines, SAT-verified policies, and `StreamData` invariants *before any build runs*; [`check-purity.bb`](check-purity.bb) locks Ash 1-to-1 to Level 1. |
| **Level 3 — Cycle & HCD Evaluation** | Evaluate designs against user & runtime requirements | Disposable **`impl/`** (TS, Clojure, Rust, Go, Elixir) + independent grader + **Blind Refusal Judge** + **WCAG 2.2 AA / Playwright** + **26 runtime probes** (`bin/loyly-clj measure`) + **OCI 1.1** + human acceptance | Fresh builder sees Level 1 + Interaction Design + `builder-design/` only; technical probes and HCD evaluation verify real physics & usability and feed insights back into **Level 0 / Level 1**. |

```mermaid
flowchart TD
  L0["Level 0: HCD Discovery (ISO 9241-210)\nraw/interviews · ux-goldens · plugins/qualitative-qda/"]
  L1["Level 1: Stack-Free Spec\nGherkin spec.feature · Allium 3 surfaces · affordances.yaml"]
  UX["Level 2A: Human / Interaction Design\nux-goldens · W3C DTCG tokens.json · WebMCP"]
  ASH["Level 2B: Domain Design Compiler (plugins/design-compiler/ash/)\nPure-Ash ETS · AshStateMachine · SAT Ash.Policy · StreamData"]
  BD["Builder-Safe Design Cut\n(openapi.json + 10 Mermaid .mmd)"]
  GO["Grader-Only Oracle Truth\n(140 OTLP spans + JSONL traces + Allure 3)"]
  BLD["Level 3: Fresh Clean-Room Builder\n(disposable impl/ in TS, Clojure, Rust, Go, Elixir)"]
  GRD["Level 3: Technical + HCD Evaluation\nGrader · Blind Refusal Judge · WCAG 2.2 AA · 26 Probes"]
  OCI["OCI 1.1 Bundle + RDM Report + User Acceptance"]

  L0 --> L1
  L1 --> UX
  L1 -->|"1-to-1 checked by check-purity.bb"| ASH
  ASH -->|"export-design-cut.bb"| BD
  ASH -->|"export-design-cut.bb"| GO
  L1 --> BLD
  UX --> BLD
  BD --> BLD
  BLD -->|"disposable impl/"| GRD
  L1 --> GRD
  GO --> GRD
  GRD --> OCI
  OCI -. "HCD iteration feedback" .-> L0
```

## Why It Lives in `plugins/` (Not `docs/plan/`)

Core Löyly keeps `docs/wiki/` and `docs/plan/` **100% stack-free** so any fresh
builder can regenerate `impl/` in TypeScript, Clojure, Rust, Go, or Elixir from
neutral domain truth. Ash Framework is Elixir-bound (BEAM + Spark DSL), so the
`.ex` compiler backend stays strictly outside `docs/plan/` inside
`plugins/design-compiler/ash/`, and only its **Elixir-free compiled outputs**
cross the clean-room fence.

## Purity Contract (`check-purity.bb`)

To keep the Ash backend acting as a **declarative design compiler & oracle**
rather than an application server, [`check-purity.bb`](check-purity.bb)
statically enforces:

1. **ETS-only data layer** — every `Ash.Resource` uses `Ash.DataLayer.Ets` only.
2. **Zero runtime server or DB leakage** — forbids `AshPostgres`, `AshPhoenix`,
   `AshGraphql`, `AshOban`, `Ecto.Query`, `Ecto.Repo`, `Phoenix`, `Plug.Router`,
   `Bandit`, and `Plug.Cowboy` (`AshJsonApi` is used strictly as a compile-time
   OpenAPI 3.0 contract projection with no HTTP server).
3. **Zero inline escape hatches** — forbids anonymous `change fn` / `validate fn`
   closures inside resource definitions.
4. **1-to-1 Allium 3 parity** — parses `booking-core.allium` and
   `slot-lifecycle.allium` and verifies every core entity (`DressingRoom`,
   `StandingSlot`, `Occurrence`, `WaitingQueueEntry`, `ScarcityNotice`) and all
   11 behavioural rules have matching Ash resources and actions.

## Running Locally

### 1. Run Purity & Allium 3 Parity Linter (Babashka, zero Docker/Elixir needed)

```bash
bb plugins/design-compiler/check-purity.bb
```

### 2. Build & Execute `mix test` in Elixir Docker (`elixir:1.18-otp-27-alpine`)

```bash
docker build -t loyly-design-compiler-ash:latest plugins/design-compiler/ash
docker run --rm loyly-design-compiler-ash:latest
```

### 3. Export Partitioned Level 2 Design Cut (`builder-design/` + `grader-oracle/`)

```bash
bb plugins/design-compiler/export-design-cut.bb \
  --out /tmp/loyly-level2-cut \
  --allure-out /path/to/cycle/allure-results
```

`--from-dir` also accepts either a raw `mix loyly.export_evidence` directory or an
already-partitioned cut containing `builder-design/` and `grader-oracle/`.

Produces two digest-pinned, 100% Elixir-free directories respecting the Löyly fence:
- `builder-design/` (`loyly.level2-design-cut.v1`, safe to mount for fresh builders):
  - `openapi.json` — OpenAPI 3.0 contract compiled natively by `AshJsonApi.OpenApi`
  - `diagrams/*.mmd` — 10 Ash-compiled Mermaid class, ER, state-machine, and SAT policy diagrams
  - `design-manifest.json` — SHA-256 checksums
- `grader-oracle/` (`loyly.level2-oracle-cut.v1`, independent grader only):
  - `otel-traces.json` — W3C OTLP/JSON execution spans captured live via `Ash.Tracer`
  - `oracle-traces.jsonl` — language-neutral command/outcome traces for cross-language replay
  - `allure-results/*-result.json` + `{uuid}-attachment.*` — scenario verdicts plus 3 standard Allure 3 lifecycle records (`api-spec`, `formal-verification`, `tracing` under `lifecycle: pre-production`)
  - `manifest.json` & `design-manifest.json` — SHA-256 checksums (hashing all emitted Allure results and attachments)

#### Native Allure 3 Packaging inside Cycle OCI Images (`--allure-out`)

Passing `--allure-out <dir>` writes the 3 schema-validated Allure 3 design-compiler records
(`allure-lifecycle-result.schema.json`) and their canonical `{uuid}-attachment.*` payloads
(`openapi.json`, every `diagrams/*.mmd`, `otel-traces.json`, `oracle-traces.jsonl`,
`manifest.json`, and `design-manifest.json`) directly alongside existing cycle results—for
example into `/cycle/allure-results/` inside a Cycle OCI image—with **zero custom schemas
or custom OCI referrer types**.
