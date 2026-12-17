# Design Compiler (`plugins/design-compiler/`)

This optional Löyly plugin sits at **Level 2** of the three-level clean-room
architecture—compiling stack-free **Allium 3** and **Gherkin** specifications
into machine-checked design documents (`openapi.json`, Mermaid class/ER/state/policy
charts) and grader-side oracle evidence (`otel-traces.json`, `oracle-traces.jsonl`,
Allure 3).

Its first backend is **Pure-Ash ETS** ([`ash/`](ash/)), containerized in Elixir
Docker (`loyly-design-compiler-ash:latest`), leaving room for additional Level 2
design compilers (e.g., Quint or P) under sibling backend folders without changing
the plugin boundary.

![Löyly 3-Level Clean-Room Architecture: Spec → Compiled Design → Cycle Generation](../../docs/wow/diagrams/three-level-spec-design-cycle.jpg)

## The 3-Level Architecture

| Level | Artifact | Location | Role |
| --- | --- | --- | --- |
| **Level 1 — Spec (Requirements)** | **Gherkin (`spec.feature`) + Allium 3 (`allium/*.allium`)** + `docs/wiki/` | Core Löyly (`docs/plan/`, `docs/wiki/`) | **What & Why** — 100% stack-free domain truth, invariants, acceptance scenarios, and human refusal expectations. |
| **Level 2 — Compiled Design Document** | **Design Compiler outputs** partitioned by [`export-design-cut.bb`](export-design-cut.bb) into `builder-design/` (`openapi.json` + `diagrams/*.mmd`) and `grader-oracle/` (`otel-traces.json` + `oracle-traces.jsonl` + Allure 3) | Optional plugin (`plugins/design-compiler/`) | **Machine-Checked Design & Oracle** — Spark + `AshStateMachine` + SAT-verified `Ash.Policy` + `StreamData` prove consistency *before any build runs*; [`check-purity.bb`](check-purity.bb) locks it 1-to-1 to Level 1. |
| **Level 3 — Cycle Generation & Probes** | Disposable **`impl/`** (TS, Clojure, Rust, Go, Elixir) + independent grader + blind judge + **26 runtime probes** (`bin/loyly-clj measure`) + **OCI 1.1** bundle | Core cycle harness (`bin/loyly-cycle`, `bin/loyly-clj`) + [`plugins/senses-allure/`](../senses-allure/) | **Disposable Build & Runtime Physics** — Fresh builder sees Level 1 + `builder-design/` only; grader + probes verify live DB locks, `libfaketime` clocks, UI/a11y, latency, and trace parity against `grader-oracle/`. |

```mermaid
flowchart TD
  L1["Level 1: Stack-Free Spec\n(Gherkin spec.feature + Allium 3)"]
  ASH["Level 2 Compiler: plugins/design-compiler/ash/ (Docker)\n(Pure-Ash ETS + AshStateMachine + SAT Ash.Policy + StreamData)"]
  BD["Builder-Safe Design Cut\n(openapi.json + diagrams/*.mmd)"]
  GO["Grader-Only Oracle Truth\n(otel-traces.json + oracle-traces.jsonl + Allure 3)"]
  BLD["Level 3: Fresh Clean-Room Builder\n(disposable impl/ in TS, Clojure, Rust, Go, Elixir)"]
  GRD["Level 3: Independent Grader +\nBlind Refusal Judge + 26 Runtime Probes"]
  OCI["OCI 1.1 Bundle + RDM Report"]

  L1 -->|"1-to-1 checked by check-purity.bb"| ASH
  ASH -->|"export-design-cut.bb"| BD
  ASH -->|"export-design-cut.bb"| GO
  L1 --> BLD
  BD --> BLD
  BLD -->|"disposable impl/"| GRD
  L1 --> GRD
  GO --> GRD
  GRD --> OCI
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
bb plugins/design-compiler/export-design-cut.bb --out /tmp/loyly-level2-cut
```

Produces two digest-pinned, 100% Elixir-free directories respecting the Löyly fence:
- `builder-design/` (`loyly.level2-design-cut.v1`, safe to mount for fresh builders):
  - `openapi.json` — OpenAPI 3.0 contract compiled natively by `AshJsonApi.OpenApi`
  - `diagrams/*.mmd` — 10 Ash-compiled Mermaid class, ER, state-machine, and SAT policy diagrams
  - `design-manifest.json` — SHA-256 checksums
- `grader-oracle/` (`loyly.level2-oracle-cut.v1`, independent grader only):
  - `otel-traces.json` — W3C OTLP/JSON execution spans captured live via `Ash.Tracer`
  - `oracle-traces.jsonl` — language-neutral command/outcome traces for cross-language replay
  - `allure-results/*-result.json` — Allure 3 verdicts tagged `@item-01-001`..`@item-02-008`
  - `manifest.json` & `design-manifest.json` — SHA-256 checksums
