# Löyly Plugins — Separating Core Principles from Optional Extensions

This directory draws an explicit, physical boundary between **Core Löyly** and
**optional plug-in capabilities** so adopters and upstream reviewers can tell at
a glance what is essential to the method versus what is layered on top.

![Core Löyly vs Optional plugins/ & RDM Validation](../docs/wow/diagrams/core-vs-plugins-overview.jpg)

## Core Löyly Principles (Not Plugins)

The irreducible core of Löyly lives outside `plugins/` and works with **zero**
plugins installed:

| Core Layer | Paths | Core Principle |
| --- | --- | --- |
| **Immutable Evidence** | `raw/` | Original source material; never edited. |
| **Stack-Free Domain Truth** | `docs/wiki/` | Source-cited domain knowledge with zero language/framework/DB leakage. |
| **Behavior Specifications** | `docs/plan/` | Stamped executable Gherkin scenarios (`spec.feature`) paired with stack-free **Allium 3** behavioural models (`allium/*.allium`) and decisions; `impl/` stays disposable. |
| **Three-Repo Shared Oracle** | `harness/{check,fence,verify,oracle,modules}.sh`, `harness/*.clj`, `harness/spec.feature` | Self-check, clean-room fencing, offline gate, deterministic scoring, and sibling parity check (`harness/modules.sh`). |
| **Core Cycle Harness** | `harness/loyly-clj/`, `harness/pi-durable/`, `bin/loyly-clj`, `bin/loyly-cycle`, `skills/loyly-cycle/` | Clean-room cycle orchestration (`prepare → build → gate → grade → blind-review → score → panel`), Malli formal spine (`I1–I13`, `C1–C5`), and independent evidence audit. |

## Optional Plugins (`plugins/`)

Every plugin below is **strictly optional** and communicates through small,
versioned JSON/Allure/OCI schemas. Skip any or all of them without breaking
Core Löyly.

| Plugin | Folder | What It Adds (Beyond Core Löyly) | Primary Entrypoints / Specs |
| --- | --- | --- | --- |
| **OCI 1.1 Supply Chain & Secret Scanner** | [`plugins/oci-supply-chain/`](oci-supply-chain/) | Pulumi Automation API BuildKit/Compose deploy stack (`deploy/cycle-stack.ts`), Cycle-as-OCI 1.1 referrers (`pi-provenance`, `infra-state`), and Grype-style deep OCI secret scanner (`bin/loyly-oci-scan`, SARIF 2.1.0) + portable skill | `bin/loyly-oci-scan`, `bin/loyly-clj cycle-oci`, `@cycle-020..021`, `@cycle-033` |
| **Cross-Agent Capture Hooks** | [`plugins/agent-hooks/`](agent-hooks/) | Automatic `SubagentStop`/`Stop` transcript capture & secret redaction templates for Claude Code, OpenAI Codex CLI, and Google Antigravity | `bin/loyly-hook-capture`, `claude.settings.json`, `codex.hooks.json`, `antigravity.hooks.json` |
| **Bayesian Posterior (Scicloj)** | [`plugins/bayesian-posterior/`](bayesian-posterior/) | Hierarchical Bayesian calibration (Scicloj Noj / `fastmath` / `tablecloth` / `clay`) separating persistent spec gaps from build flakiness across multi-cycle histories | `bin/loyly-clj posterior-scicloj`, `bin/loyly-clj posterior`, `@cycle-024..026` |
| **C4 Architecture Diagrams** | [`plugins/c4-diagrams/`](c4-diagrams/) | Portable C4 architecture modeling & diagramming skill (`SKILL.md`, `references/c4-guide.md`, `agents/openai.yaml`) for system context, container, component, dynamic, and deployment views | `plugins/c4-diagrams/SKILL.md` |
| **CodeScene Code Health Gate** | [`plugins/codescene-health/`](codescene-health/) | Host-side sandbox-fenced `@codescene/codehealth-mcp` builder tool + ratified `loyly.code-health.v1` minimum-score receipt (`10.00/10.00` discipline) | `harness/pi-durable/codescene-tool.ts`, `loyly.code-health`, `@cycle-029` |
| **Runtime Senses & Allure 3 Probes** | [`plugins/senses-allure/`](senses-allure/) | 26 tiered lifecycle physics probes (`pre-production`, `deploy`, `release`, `post-release`), `Dockerfile.senses` (Chromium + `libfaketime`), and Allure 3 reporting | `bin/loyly-clj measure`, `loyly.probes.*`, `@cycle-022`, `@cycle-031` |
| **Qualitative Discovery & REFI-QDA** | [`plugins/qualitative-qda/`](qualitative-qda/) | Dual-coder qualitative synthesis workflow, inter-coder reliability (Cohen's κ) ICR gate, and OCI 1.1 REFI-QDA (`.qdpx`/`.qdc`) study referrers | `bin/loyly-clj cycle-oci attach-study`, `loyly.evidence.qualitative`, `@cycle-031..032` |
| **Design Compiler (Ash ETS Backend)** | [`plugins/design-compiler/`](design-compiler/) | Level 2 compiled design document & executable oracle: containerized Pure-Ash ETS (`ash/`) emitting OpenAPI 3.0, 140 OTLP spans, 10 Mermaid charts, Allure 3, and clean-room design cuts | `plugins/design-compiler/export-design-cut.bb`, `bb plugins/design-compiler/check-purity.bb`, `@item-01-001..02-008` |
| **Spec-Driven Documentation Site** | [`plugins/docs-site/`](docs-site/) | Greenfield 7-page documentation site led by the interactive Living Organism biological philosophy home page (`index.html`), Level 1 Allium 3 + Level 2 Pure-Ash ETS design compiler, Oracle Cycle Replay, From-Prototype chapter, prototype oracle (`10/10`), and 15-scenario gate (`affordances.yaml`, canonical `docs/plan/tokens.json`) | `bb plugins/docs-site/impl/gate.clj`, `bb plugins/docs-site/design-compiler/check-purity.bb`, `@docs-site-001..015` |

## Plugin Contract (`plugin.json`)

Each plugin directory contains a machine-readable `plugin.json` declaring:
- `schema`: `"loyly.plugin.v1"`
- `id` & `tier`: always `"plugin"` (explicitly distinguished from `"core"`)
- `summary`: one-line boundary statement explaining what it adds beyond Core Löyly
- `owned_paths`: files housed physically inside `plugins/<id>/`
- `core_bindings`: core CLI tasks, namespaces, or schemas this plugin plugs into
- `specs`: Gherkin scenario tags verifying this plugin's contract
- `skills`: portable `SKILL.md` paths shipped by this plugin (if any)

See [`docs/wow/adopt.md`](../docs/wow/adopt.md) for the à-la-carte adoption decision tree.
