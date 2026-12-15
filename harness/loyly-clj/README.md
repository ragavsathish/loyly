# loyly-clj — Production Clojure / ClojureScript Harness for Löyly

Production Clojure/ClojureScript implementation of the Löyly harness and formal
examiner under `harness/loyly-clj/`, with top-level entrypoint `bin/loyly-clj`.

- **Primary core (`.cljc`)**: `src/loyly/**.cljc` (55 namespaces) runs identically
  on **Babashka** (`bb`) and **Node ClojureScript** (`nbb`) via `loyly.platform`.
  Includes measure, contracts, digests, hjson, grading-room, blind-review,
  blind-agent, builder-host policy/prompts/receipts/steering, panel
  selection/policy/compile/vm/reassess, shards, evidence, minimal driver-agnostic
  adapter primitives (`candidate`/`decide`/`evidence`/`panel`), replay export,
  unified Allure 3 emitter (`loyly.allure`), Cycle-as-OCI packaging & OCI 1.1
  referrers (`loyly.cycle-oci`), and `project/loyly`.
- **Node adapters, panel workers & container probes (`.cljs`)**: 15 namespaces
  running directly on Node via `nbb`:
  - `src/loyly/node/*.cljs` (7 namespaces): async subprocess/HTTP/ESM runtime, Pi durable worker phase wiring, builder-host CLI, panel reassessment, native `node:sqlite` helper, and CLI adapters.
  - `src/loyly/panel/*.cljs` (5 namespaces): `browser` (Playwright), `protocol` (100 overlapping races), `telemetry` (OpenTelemetry), `runtime` (profiling), and shared `candidate` helpers.
  - `src/loyly/probes/*.cljs` (3 namespaces): `common`, `pre-build` (17 pre-production + blind-review probes), and `oci` (6 deploy/release OCI probes) — zero embedded JS strings in `.cljc`.
- **Squint-compiled Clojure ES modules (`harness/pi-durable/cljs/*.cljs` → `*.mjs`)**: 6 modules compiled with `squint-cljs`:
  - `docker-common.cljs` → `docker-common.mjs` (+ `docker-common.d.mts`) — shared Docker hardening/manifest helpers and remote Pi `ls`/`find`/`grep` tool ops.
  - `docker-vm.cljs` → `docker-vm.mjs` — Docker / `pi-env` container daemon bridge (sibling of `gondolin-vm.ts`).
  - `docker-panel-run.cljs` → `docker-panel-run.mjs` — parallel hardened Docker specialist panel runner powered by `dockerode`.
  - `allurerc.cljs`, `loyly-allure-plugin.cljs`, `panel-otel-instrumentation.cljs` → Allure 3 config, custom receipt plugin, and OpenTelemetry preload.
- **Minimal `@earendil-works/*` TS extensions** (only 4 files in `harness/pi-durable/`):
  - `harness/pi-durable/pi-extension.ts` — `@earendil-works/pi-durable` / `chord` / `pi-ai` SQLite audit reader & cycle task bridge.
  - `harness/pi-durable/pi-builder-extension.ts` — `@earendil-works/pi-coding-agent` / `pi-durable` / `pi-env` builder session & VM tools bridge.
  - `harness/pi-durable/gondolin-vm.ts` — `@earendil-works/gondolin` / `pi-env` VM daemon bridge.
  - `harness/pi-durable/pi-docker-extension.ts` — interactive `pi -e` extension routing all built-in tools and `!` commands via `docker-vm.mjs`.
- **Optional plugins (`plugins/`)**: non-core extensions live physically under `plugins/` (see `plugins/README.md`):
  - `plugins/oci-supply-chain/deploy/cycle-stack.ts` — local `file://`-backed Pulumi Automation API stack (`@pulumi/docker`, `@pulumi/docker-build`) + `plugins/oci-supply-chain/skills/loyly-oci-scan/SKILL.md`.
  - `plugins/agent-hooks/`, `plugins/bayesian-posterior/scicloj/`, `plugins/c4-diagrams/`, `plugins/codescene-health/`, `plugins/senses-allure/`, `plugins/qualitative-qda/`.
- **Core portable agent skill**: `skills/loyly-cycle/SKILL.md` replaces agent-specific
  Codex/Cursor adapter stacks so any agent can run the 6-phase / 8-spine cycle
  against the minimal adapter core and the single canonical instruction set in
  `harness/pi-durable/`.
- **Formal verification (`loyly.formal.*`)**: `formal/src/loyly/formal/*.clj` (6 namespaces)
  models theory $\mathcal{A}$ (28 Malli sorts, invariants I1–I13) and cycle LTS
  $\mathcal{C}$ (8 canonical phases, invariants C1–C5), pinned to the published JSON Schemas.
- **Shared three-repo oracle tools**: `harness/*.clj` stay untouched for sibling
  parity (`harness/modules.sh`).

## Architecture

| Layer | Files | Runtime | Role |
| --- | --- | --- | --- |
| Primary cross-platform core | `src/loyly/**/*.cljc` (55 ns) | `bb` and `nbb` | Measure, contracts, digests, hjson, grading-room, blind-review/agent, builder-host policy/receipts/steer, panel selection/policy/compile/vm/reassess, shards, evidence, minimal adapter primitives, replay export, unified Allure 3 (`loyly.allure`), Cycle OCI (`loyly.cycle-oci`), `project/loyly` |
| Node adapters, panel workers & probes | `src/loyly/{node,panel,probes}/*.cljs` (15 ns) | `nbb` (Node) | Async subprocess/HTTP/ESM runtime, Pi durable worker, builder-host, native `node:sqlite`, 5 specialist panel workers, 23 pre-build & OCI container probes |
| Squint-compiled Clojure ESM | `harness/pi-durable/cljs/*.cljs` (6 modules) | Node ESM (`squint-cljs`) | Zero-startup-latency `dockerode` parallel panel runner, `pi-env` Docker daemon bridge, Allure 3 config/plugin, OTel preload |
| Minimal `@earendil-works/*` TS extensions | `harness/pi-durable/{pi-extension,pi-builder-extension,gondolin-vm,pi-docker-extension}.ts` (4 files) | Node TS | Single thin SDK boundary for `@earendil-works/{pi-durable,gondolin,pi-env,pi-coding-agent,pi-ai,chord}` |
| Optional plugins (`plugins/`) | `plugins/{oci-supply-chain,agent-hooks,bayesian-posterior,c4-diagrams,codescene-health,senses-allure,qualitative-qda}/` | Plugin-specific | Pulumi BuildKit/Compose deploy (`cycle-stack.ts`), cross-agent hooks, Scicloj Noj posterior, C4 & OCI-scan skills, CodeScene & QDA manifests |
| Core portable cycle skill | `skills/loyly-cycle/SKILL.md` | Any coding agent | Agent-agnostic core cycle playbook over `bin/loyly-clj` and `harness/` |
| Babashka CLI orchestration | `src/loyly/{drivers,demo,spec_check}.clj` (3 ns) | `bb` | Unified `bin/loyly-clj` front-end + full smoke + executable Gherkin specs |
| Formal examiner | `formal/src/loyly/formal/*.clj` (6 ns) | `bb` (Malli + `test.check`) | Many-sorted theory $\mathcal{A}$, cycle LTS $\mathcal{C}$, schema traceability |

## Libraries

| Concern | `:clj` (Babashka) | `:cljs` (Node `nbb` / `squint-cljs`) |
| --- | --- | --- |
| JSON parsing & compact encoding | `cheshire.core` | `js/JSON` (order-preserving) |
| CLI flag parsing | `babashka.cli` | `node:util` (`parseArgs`) |
| Schema validation | `metosin/malli` + `org.clojure/test.check` | `ajv/dist/2020.js` + `ajv-formats` against pinned `*.schema.json` |
| HTML DOM parsing | `org.clj-commons/hickory` | `node-html-parser` |
| HTML rendering (replay export) | `hiccup2.core` | string/template fallback |
| SQLite (audit/transcripts/VACUUM) | `babashka/pod-babashka-go-sqlite3` (`node:sqlite` fallback) | Node 22 native `node:sqlite` (`loyly.node.sqlite`) |
| HTTP | `babashka.http-client` (+ injectable `:fetch-fn`) | Node native `js/fetch` |
| Container probes (`loyly.probes.*`) | invoked inside Docker via `nbb` | `autocannon` (bench/load), `fast-check` (stateful property), `acorn` (AST mutation) |
| Secret scanning & OCI 1.1 referrers | `gitleaks` CLI + `oras` CLI (+ offline OCI 1.1 layout) | offline structural redactor + OCI 1.1 layout |
| Allure 3 reporting | `loyly.allure` → `allure` 3.33 CLI | `squint`-compiled `allurerc.mjs` + `loyly-allure-plugin.mjs` (`awesome`, `dashboard`, `log`, `plugin-agent`, `qualityGate`) |
| SHA-256 & filesystem | `org.clj-commons/digest`, `babashka.fs`, `babashka.process` | `node:crypto`, `node:fs`, `node:path`, `node:child_process`, `promesa.core` |

**Kept custom (`.cljc`):** the ~30-line pretty JSON writer in `loyly.hjson` —
guarantees exact 1-space indentation (`@harness-012`) and key order (`@harness-029`)
byte-for-byte across Babashka and Node (parsing uses `cheshire.core` / `JSON.parse`).

## Usage

Install Node dependencies once inside `harness/loyly-clj/` and `harness/pi-durable/`:

```sh
npm --prefix harness/loyly-clj install
npm --prefix harness/pi-durable install
```

Run via the top-level `bin/loyly-clj` entrypoint from the repository root:

```sh
# Measure tools (.cljc)
bin/loyly-clj gen-checklist --out checklist.json
bin/loyly-clj score 01 --verdicts verdicts.json
bin/loyly-clj scoreboard 01
bin/loyly-clj stamp

# Unified cycle CLI (Pi durable live driver + minimal skill-adapter + room sandbox)
bin/loyly-clj cycle list
bin/loyly-clj cycle pi --check <live-run.json>
bin/loyly-clj cycle pi --run <live-run.json>
bin/loyly-clj adapter candidate|decide|evidence|panel <input.json>
bin/loyly-clj grading-room prepare|verify <args...>
bin/loyly-clj sandbox detect|validate-compose|plan|run [<spec.json>]   # docker | vm | host

# Cycle-as-OCI packaging, Pulumi deploy, OCI 1.1 referrers & secret scanning
bin/loyly-clj cycle-oci plan|build|verify|push <spec-or-cycle>
bin/loyly-clj cycle-oci deploy check|preview|up|outputs|destroy <deploy-spec.json>
bin/loyly-clj cycle-oci attach-provenance|verify-provenance <spec-or-layout>
bin/loyly-clj cycle-oci attach-infra-state|verify-infra-state <spec-or-layout>
bin/loyly-clj cycle-oci attach-study|verify-study <spec-or-layout>
bin/loyly-clj cycle-oci capture-transcript --scratch <dir> --file <jsonl> --role <role>
bin/loyly-clj cycle-oci scan-secrets <file>
bin/loyly-oci-scan [--format json|table|sarif] [--fail-on critical|high|medium|low] [--out <file>] <oci-dir:|oci-archive:|docker:|registry:target>
bin/loyly-clj cycle-oci discover|oras-attach|push-referrers <args...>

# Tiered Allure 3 lifecycle measurements, packing, quality gate & rendering
bin/loyly-clj measure list
bin/loyly-clj measure run     <measure-spec.json>
bin/loyly-clj measure summary <dir1> [<dir2> ...]
bin/loyly-clj measure diff    <baseline-dir> <current-dir>
bin/loyly-clj measure pack|unpack <args...>
bin/loyly-clj measure gate    <allure-results-dir>
bin/loyly-clj measure render  --out <report-dir> [--receipt-dir <dir>] <dir1> [...]

# Pi durable backend & builder-host tools (.cljc core + thin .cljs Node adapter)
bin/loyly-clj panel-reassess --check|--run <reassess.json>
bin/loyly-clj worker <scratch> [mode]
bin/loyly-clj builder-host <room> <instruction> <store> <request-id> <pi-settings>
bin/loyly-clj export-replay [scratch...] [--out <html-path>]
bin/loyly-clj render-allure <scored-cycle-scratch>
bin/loyly-clj blind-review prepare|probe|file <paths...>

# Direct Node ClojureScript CLI (nbb -m loyly.node.cli ...)
bin/loyly-clj node smoke
bin/loyly-clj node cycle list

# Formal verification (theory 𝒜 + cycle 𝒞) and executable Gherkin specs
bin/loyly-clj formal
bin/loyly-clj formal --theory
bin/loyly-clj spec

# Babashka end-to-end smoke
bin/loyly-clj demo
```

## Two roads (assurance ↔ formal models)

Gherkin behaviour specs live in `harness/specs/cycle.spec.feature` (language- and
project-agnostic) and `harness/project/loyly/cycle.spec.feature` (Löyly pins),
and are executed with strict 1-to-1 tag coverage via `bin/loyly-clj spec`.

| Symbol | Meaning | Code |
| --- | --- | --- |
| $\mathcal{S}$ | sorts (carriers) | `loyly.formal.models/Registry` (28 sorts) |
| $\mathcal{P}$ | $\mathrm{Valid}_s(x)$ | `loyly.formal.models/valid?` |
| $\mathcal{F}$ | $H$, $\delta$, $\Delta$, $\iota$ | `loyly.digest` + `loyly.formal.trace` |
| $\mathcal{I}$ | I1–I13 | `loyly.formal.props` + `loyly.formal.trace` |
| $Q$ | PHASES (8 canonical) | `loyly.formal.cycle/Q` |
| $q_0$ | prepare | `loyly.formal.cycle/q0` |
| $\to$ | linear succ | `loyly.formal.cycle/succ` |
| $L$ | phase $\mapsto$ model obligations | `loyly.formal.cycle/labeling` |
| $F$ | $\{\mathrm{done}\}$ | `loyly.formal.cycle/F` |
| C1–C5 | cycle invariants | `loyly.formal.cycle/prove-cycle!` |

## Static analysis

Semantic lint, idiom checks, AST dependency/dead-code analysis, and product-boundary
guards across all `.clj`, `.cljc`, and `.cljs` sources (`scripts/analyze.clj`):

| Check | Tool / Task | Mode |
| --- | --- | --- |
| Syntax, unused bindings, unsorted requires, type hints | `clj-kondo` (`lint:kondo`) | Hard gate (0 errors, 0 warnings) |
| Clojure idioms | `noahtheduke/splint` (`lint:splint`) | Advisory summary (`bb lint:splint` for details) |
| Product literals & deep `project.loyly.*` imports | `lint:loyly` | Hard gate |
| Require-graph cycles | `analyze:deps` (`clj-kondo` AST) | Hard gate |
| Unreachable namespaces & unused public vars | `analyze:dead` (`clj-kondo` AST) | Hard gate (`79/79` reachable) |
| Near-duplicate top-level `defn`s | `analyze:dupes` | Advisory |
| File / LOC / branch metrics | `analyze:metrics` | Reporting |

```sh
bin/loyly-clj lint
bin/loyly-clj analyze
# or: cd harness/loyly-clj && bb lint:splint && bb analyze
```

Product literals and deep `project.loyly.*` imports are banned outside
`project/loyly/` — import the barrel `loyly.project.loyly` instead.
