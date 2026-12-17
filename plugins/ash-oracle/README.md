# Pure-Ash ETS Executable Spec & Differential Oracle (`plugins/ash-oracle/`)

This optional Löyly plugin pairs our stack-free **Allium 3** behavioural models
and **Gherkin** acceptance specs with a **Pure-Ash (`Ash.DataLayer.Ets`)**
executable reference oracle in Elixir.

## Why It Lives in `plugins/` (Not `docs/plan/`)

Core Löyly keeps `docs/wiki/` and `docs/plan/` **100% stack-free** so any fresh
builder can regenerate `impl/` in TypeScript, Clojure, Rust, Go, or Elixir from
neutral domain truth. Ash Framework is Elixir-bound (BEAM + Spark DSL), so it is
kept strictly outside `docs/plan/` as an optional **Role A Differential Oracle**
plugin.

## Three-Layer Division of Labor

| Layer | Artifact | Stack-Free? | Primary Superpower |
| --- | --- | --- | --- |
| **1. Behavioural Model** | `docs/plan/*/allium/*.allium` | Yes | Entities, rules, invariants, surfaces, and guarantees in neutral prose-adjacent syntax |
| **2. Executable Spec / Oracle** | `plugins/ash-oracle/` (Pure Ash ETS + `AshStateMachine` + `Ash.Policy` + `StreamData`) | No (Elixir / BEAM) | Runs invariants, authorization policies, 100-run concurrency races, and `StreamData` property fuzzing **before any `impl/` exists** |
| **3. Black-Box Acceptance** | `docs/plan/*/spec.feature` (Gherkin) | Yes | End-to-end UX/HTTP/DB grading of disposable `impl/` candidates by an independent grader |

## Purity Contract (`check-purity.bb`)

To keep Ash acting as a **declarative specification oracle** rather than an
application implementation, `plugins/ash-oracle/check-purity.bb` statically
enforces:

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
bb plugins/ash-oracle/check-purity.bb
```

### 2. Build & Execute `mix test` in Elixir Docker (`elixir:1.18-otp-27-alpine`)

```bash
docker build -t loyly-ash-oracle:latest plugins/ash-oracle
docker run --rm loyly-ash-oracle:latest
```

### 3. Export Stack-Free Evidence Pack (OpenAPI 3.0 + OTLP + Mermaid + Allure 3)

```bash
mkdir -p /tmp/ash-evidence
docker run --rm -v /tmp/ash-evidence:/out loyly-ash-oracle:latest \
  mix loyly.export_evidence --out /out
```

Produces a digest-pinned, 100% Elixir-free evidence pack for cross-language
regeneration, black-box differential grading, RDM verification, and OCI 1.1 attachment:
- `openapi.json` — OpenAPI 3.0 contract compiled natively by `AshJsonApi.OpenApi`
- `otel-traces.json` — W3C OTLP/JSON execution spans captured live via `Ash.Tracer`
- `oracle-traces.jsonl` — language-neutral command/outcome traces for replay against any target `impl/`
- `diagrams/*.mmd` — 10 Ash-compiled Mermaid class, ER, state-machine, and SAT policy diagrams
- `allure-results/*-result.json` — Allure 3 verdicts tagged `@item-01-001`..`@item-02-008`
- `manifest.json` — SHA-256 index (`loyly.ash-evidence.v1`)
