# Docs-Site Level 2 Pure-Ash ETS Design Compiler (`plugins/docs-site/design-compiler/`)

This directory provides the **Level 2 Pure-Ash ETS Domain Design Compiler** for
the `plugins/docs-site/` greenfield documentation site, mirroring the exact
conventions, purity contract, and clean-room partitioning of
[`plugins/design-compiler/`](../../design-compiler/README.md).

It compiles the stack-free Allium 3 domain model
([`../docs/allium/docs-site.allium`](../docs/allium/docs-site.allium)) and
Gherkin specification ([`../docs/spec.feature`](../docs/spec.feature)) into
machine-checked, Elixir-free design documents and grader-only oracle evidence
inside Docker (`loyly-docs-site-ash:latest`).

## Architecture & Clean-Room Partitioning

| Output Partition | Schema | Audience | Contents |
| --- | --- | --- | --- |
| **`builder-design/`** | `loyly.level2-design-cut.v1` | Fresh clean-room builder (safe across the fence) | `openapi.json` (compiled natively by `AshJsonApi.OpenApi`), Ash-compiled Mermaid class, ER, state-machine, and SAT policy diagrams (`diagrams/*.mmd`), and `design-manifest.json` (SHA-256 checksums) |
| **`grader-oracle/`** | `loyly.level2-oracle-cut.v1` | Independent grader only (never shown to builder) | `otel-traces.json` (W3C OTLP/JSON execution spans via `Ash.Tracer`), `oracle-traces.jsonl` (language-neutral replay traces), `allure-results/*-result.json` (Allure 3 verdicts tagged `@docs-site-*`), `manifest.json`, and `design-manifest.json` |

## Domain Model (`DocsSiteOracle.Publication`)

Maps 1-to-1 to [`../docs/allium/docs-site.allium`](../docs/allium/docs-site.allium):

- **`SiteBundle`** (`Ash.DataLayer.Ets`, `AshStateMachine`, `Ash.Policy.Authorizer`, `AshJsonApi.Resource`)
  - Lifecycle: `draft -> built -> verified` and `draft | built -> refused`
  - Rules: `BuildGreenfieldBundle` (`:build_greenfield_bundle`), `RefuseMissingSource` (`:refuse_missing_source`)
  - Guarantees: all required sources present and zero legacy paths on build; missing required source refuses cleanly with zero partial landing page (`emitted_page_count == 0`).
- **`SitePage`** (`Ash.DataLayer.Ets`, `Ash.Policy.Authorizer`, `AshJsonApi.Resource`)
  - Models emitted greenfield documentation pages, WebMCP tool bindings, token-only styling, and broken-link checks.
- **`OrganismCanvas`** (`Ash.DataLayer.Ets`, `AshStateMachine`, `Ash.Policy.Authorizer`, `AshJsonApi.Resource`)
  - Lifecycle: `idle -> deflecting | regenerating | evolving -> idle`
  - Rules: `DeflectReversePatch` (`:deflect_reverse_patch`), `RegenerateDisposableCell` (`:regenerate_disposable_cell`), `EvolveSpecOneWay` (`:evolve_spec_one_way`)
  - Guarantees:
    - **Weismann barrier:** `deflect_reverse_patch` never mutates `spec_revision` or `spec_gap_gi`.
    - **Cellular turnover:** `regenerate_disposable_cell` increments `generation` by `1` while keeping `organism_active == true`.
    - **One-way evolution:** `evolve_spec_one_way` increments `spec_revision` by `1` and strictly decreases `spec_gap_gi`.
- **`DiagramPlate`** (`Ash.DataLayer.Ets`, `AshStateMachine`, `Ash.Policy.Authorizer`, `AshJsonApi.Resource`)
  - Lifecycle: `closed -> inspecting -> closed`
  - Rule: `InspectDiagramFullscreen` (`:inspect_diagram_fullscreen`)
  - Guarantees: fullscreen diagram inspection opens only when `src` is non-empty and closes cleanly back to `:closed`.

## Purity Contract (`check-purity.bb`)

[`check-purity.bb`](check-purity.bb) statically verifies:

1. **ETS-only data layer** — every `Ash.Resource` uses `Ash.DataLayer.Ets` only.
2. **Zero server or DB leakage** — forbids `AshPostgres`, `AshPhoenix`, `AshGraphql`,
   `AshOban`, `Ecto.Query`, `Ecto.Repo`, `Phoenix`, `Plug.Router`, `Bandit`, and `Plug.Cowboy`.
3. **Zero inline escape hatches** — forbids anonymous `change fn` and `validate fn` closures.
4. **1-to-1 Allium 3 parity** — parses `plugins/docs-site/docs/allium/docs-site.allium`
   and enforces exact matching Ash resource modules and action atoms for every entity and rule.

## Running Locally (Ash Impl Packaged in Cycle OCI)

> **Git vs. OCI boundary (D14):** The generated Ash Elixir implementation is a
> disposable Level 2 build product — it is **not committed in git**. It is
> packaged inside the sealed Cycle OCI image under `/design-compiler/ash/` and
> compiled into the `loyly-docs-site-ash` OCI image, while git retains only
> stack-free Level 1 Allium 3 (`../docs/allium/docs-site.allium`), the purity
> & export scripts below, and the digest-bound receipts under `../cycles/<CC>/`.

### 1. Run Purity & Allium 3 Parity Linter (Babashka)

```bash
bb plugins/docs-site/design-compiler/check-purity.bb --ash-dir /path/to/extracted-oci/design-compiler/ash
```

### 2. Build & Run ExUnit + StreamData Property Suite in Docker

```bash
docker build -t loyly-docs-site-ash:latest /path/to/extracted-oci/design-compiler/ash
docker run --rm loyly-docs-site-ash:latest
```

### 3. Export Partitioned Level 2 Design Cut (`builder-design/` + `grader-oracle/`)

```bash
bb plugins/docs-site/design-compiler/export-design-cut.bb \
  --image loyly-docs-site-ash:latest \
  --out /tmp/docs-site-level2-cut \
  --allure-out /path/to/cycle/allure-results
```

`--from-dir` also accepts either a raw `mix docs_site.export_evidence` directory or an
already-partitioned cut containing `builder-design/` and `grader-oracle/`.

#### Native Allure 3 Packaging inside Cycle OCI Images (`--allure-out`)

`export-design-cut.bb` emits 3 standard Allure 3 lifecycle records (`api-spec` via
`AshJsonApi.OpenApi`, `formal-verification` via `Ash Design Compiler`, and `tracing` via
`Ash.Tracer`, all under `lifecycle: pre-production` conforming to
`harness/pi-durable/allure-lifecycle-result.schema.json`) with canonical
`{uuid}-attachment.*` files for `openapi.json`, every `diagrams/*.mmd`,
`otel-traces.json`, `oracle-traces.jsonl`, `manifest.json`, and `design-manifest.json`.
They are written into `grader-oracle/allure-results/` (and hashed by
`grader-oracle/design-manifest.json`), and passing `--allure-out <dir>` drops them
straight into a Cycle OCI image's `/cycle/allure-results/` with **zero custom schemas or
custom OCI referrer types**.
