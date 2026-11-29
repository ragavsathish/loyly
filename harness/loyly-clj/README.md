# loyly-clj — Production Clojure / ClojureScript Harness for Löyly

Production Clojure/ClojureScript implementation of the Löyly harness and formal
examiner under `harness/loyly-clj/`, with top-level entrypoint `bin/loyly-clj`.

- **Primary core (`.cljc`)**: `src/loyly/**.cljc` (54 namespaces) runs identically
  on **Babashka** (`bb`) and **Node ClojureScript** (`nbb`) via `loyly.platform`.
  Includes measure, contracts, digests, hjson, grading-room, blind-review,
  blind-agent, builder-host policy/prompts/receipts/steering, panel
  selection/policy/compile/vm/reassess, shards, evidence, minimal driver-agnostic
  adapter primitives (`candidate`/`decide`/`evidence`/`panel`), replay export,
  Allure rendering, and `project/loyly`.
- **Thin Node adapters (`.cljs`)**: `src/loyly/node/*.cljs` (6 namespaces) wraps
  Node async subprocess/HTTP/ESM execution, Pi durable worker phase wiring,
  builder-host CLI, panel reassessment, replay export, and Allure rendering
  directly on Node via `nbb`.
- **Squint-compiled Clojure ES modules (`harness/pi-durable/cljs/*.cljs` → `*.mjs`)**:
  - `docker-common.cljs` → `docker-common.mjs` — shared Docker hardening/manifest helpers and remote Pi `ls`/`find`/`grep` tool ops.
  - `docker-vm.cljs` → `docker-vm.mjs` — Docker / `pi-env` container daemon bridge (sibling of `gondolin-vm.ts`).
  - `docker-panel-run.cljs` → `docker-panel-run.mjs` — parallel hardened Docker specialist panel runner powered by `dockerode`.
  - `allurerc.cljs`, `loyly-allure-plugin.cljs`, `panel-otel-instrumentation.cljs` → Allure 3 config, receipt plugin, and OpenTelemetry preload.
- **Minimal `@earendil-works/*` TS extensions** (only 4 files in `harness/pi-durable/`):
  - `harness/pi-durable/pi-extension.ts` — `@earendil-works/pi-durable` / `chord` / `pi-ai` SQLite audit reader & cycle task bridge.
  - `harness/pi-durable/pi-builder-extension.ts` — `@earendil-works/pi-coding-agent` / `pi-durable` / `pi-env` builder session & VM tools bridge.
  - `harness/pi-durable/gondolin-vm.ts` — `@earendil-works/gondolin` / `pi-env` VM daemon bridge.
  - `harness/pi-durable/pi-docker-extension.ts` — interactive `pi -e` extension routing all built-in tools and `!` commands via `docker-vm.mjs`.
- **Pulumi deploy & BuildKit OCI module (`harness/deploy/`)**: `harness/deploy/cycle-stack.ts`
  provides a local `file://`-backed Pulumi Automation API stack using `@pulumi/docker`
  (hardened Docker-Compose-as-Code stacks with policy checks, `preview`/`up`/`destroy`)
  and `@pulumi/docker-build` (BuildKit OCI builds via `bin/loyly-clj cycle-oci build` / `deploy`).
- **Portable agent skill**: `skills/loyly-cycle/SKILL.md` replaces agent-specific
  Codex/Cursor adapter stacks so any agent can run the 8-phase cycle against the
  minimal adapter core and the single canonical instruction set in `harness/pi-durable/`.
- **Formal verification (`loyly.formal.*`)**: `formal/src/loyly/formal/*.clj`
  models theory $\mathcal{A}$ (28 Malli sorts, invariants I1–I13) and cycle LTS
  $\mathcal{C}$ (8 canonical phases, invariants C1–C5), pinned to the published JSON Schemas.
- **Shared three-repo oracle tools**: `harness/*.clj` stay untouched for sibling
  parity (`harness/modules.sh`).

## Architecture

| Layer | Files | Runtime | Role |
| --- | --- | --- | --- |
| Primary cross-platform core | `src/loyly/**/*.cljc` | `bb` and `nbb` | Measure, contracts, digests, hjson, grading-room, blind-review/agent, builder-host policy/receipts/steer, panel selection/policy/compile/vm/reassess, shards, evidence, minimal adapter primitives, replay export, Allure rendering, `project/loyly` |
| Thin Node adapters, panel workers & probes | `src/loyly/{node,panel,probes}/*.cljs` | `nbb` (Node) | Async subprocess/HTTP/ESM runtime, Pi durable worker, builder-host, 5 specialist panel workers, 23 pre-build & OCI container probes |
| Squint-compiled Clojure ESM | `harness/pi-durable/cljs/{docker-common,docker-vm,docker-panel-run,allurerc,loyly-allure-plugin,panel-otel-instrumentation}.cljs` | Node ESM (`squint-cljs`) | Zero-startup-latency `dockerode` parallel panel runner, `pi-env` Docker daemon bridge, Allure 3 config/plugin, OTel preload |
| Minimal `@earendil-works/*` TS extensions | `harness/pi-durable/{pi-extension,pi-builder-extension,gondolin-vm,pi-docker-extension}.ts` | Node TS | Single thin SDK boundary for `@earendil-works/{pi-durable,gondolin,pi-env,pi-coding-agent,pi-ai,chord}` |
| Pulumi deploy & OCI build stack | `harness/deploy/cycle-stack.ts` | Node TS (`@pulumi/docker`, `@pulumi/docker-build`) | Local `file://` Automation API for BuildKit OCI builds and hardened Docker-Compose-as-Code stacks (`bin/loyly-clj cycle-oci deploy`) |
| Portable cycle skill | `skills/loyly-cycle/SKILL.md` | Any coding agent | Agent-agnostic 8-phase cycle playbook over `bin/loyly-clj adapter` and `harness/` |
| Babashka CLI orchestration | `src/loyly/drivers.clj`, `src/loyly/demo.clj`, `src/loyly/spec_check.clj` | `bb` | Unified `bin/loyly-clj` front-end + full smoke + executable Gherkin specs |
| Formal examiner | `formal/src/loyly/formal/*.clj` | `bb` (Malli + `test.check`) | Many-sorted theory $\mathcal{A}$, cycle LTS $\mathcal{C}$, schema traceability |

## Libraries

| Concern | `:clj` (Babashka) | `:cljs` (Node `nbb`) |
| --- | --- | --- |
| Compact JSON & string escaping | `cheshire` | `js/JSON` (order-preserving) |
| CLI flag parsing | `babashka.cli` | `node:util` (`parseArgs`) |
| SHA-256 | `org.clj-commons/digest` / `MessageDigest` | `node:crypto` |
| Filesystem | `babashka.fs` | `node:fs`, `node:path`, `node:os` |
| Process / async | `babashka.process` | `node:child_process` + `promesa.core` |
| HTTP | injectable `:fetch-fn` | Node native `js/fetch` (`loyly.node.runtime/fetch-json`) |
| Formal models | `metosin/malli` + `org.clojure/test.check` | structural predicates + injectable Ajv |

**Kept custom (`.cljc`):** pretty JSON write + order-preserving read in
`loyly.hjson` — checklist/score byte shape (`@harness-012`) and key order
(`@harness-029`) are byte-identical across Babashka and Node.

## Usage

Install Node `nbb` once inside `harness/loyly-clj/`:

```sh
cd harness/loyly-clj && npm install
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
bin/loyly-clj sandbox detect|plan|run [<spec.json>]   # docker | vm | host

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

Mirrors `harness/pi-durable` `npm run lint` / `npm run analyze` across `.clj`,
`.cljc`, and `.cljs`:

| TS (`pi-durable`) | `loyly-clj` |
| --- | --- |
| eslint (+ loyly plugin) | `clj-kondo` + `scripts/analyze.clj` product-literal / deep-import rules |
| madge (cycles) | `analyze:deps` |
| knip (unused) | `analyze:dead` (unused namespaces and unused public defs fail) |
| jscpd | `analyze:dupes` (advisory) |
| metrics.mjs | `analyze:metrics` |

```sh
bin/loyly-clj lint
bin/loyly-clj analyze
# or: cd harness/loyly-clj && bb lint && bb analyze
```

Product literals and deep `project.loyly.*` imports are banned outside
`project/loyly/` — import the barrel `loyly.project.loyly` instead.
