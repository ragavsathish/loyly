# Slice 05: Minimal Harness Core, Pi Extensions & Plain-File Plugins

status: implemented

## Goal

Simplify the Löyly harness from `21,531` LOC across four runtimes (`bb`, `nbb`, `squint`, `ts`) down to **three uncomplected layers** guided by Rich Hickey's *Simple Made Easy* and the premise that frontier models no longer need heavy harness babysitting:

1. **Löyly Core (~700 LOC `bb` + untouched 3-repo `SHARED` oracle):** only the irreducible physical boundaries and pure data checks over plain files on disk (`fence`, `firewall`, `checklist`, `score`, `contract`). **Zero** in-core plugin dispatcher, **zero** static plugin hint map, **zero** organism-specific policy/probe RPC, **zero** `.cljs`/`nbb`/Node dependencies.
2. **2 orthogonal Pi extensions (~450 LOC plain TS total, zero Squint double-layer):** `pi-docker-extension.ts` (keys on host, tools fenced in `--network none` Docker) + `codescene-tool.ts` (opt-in `CS_ACCESS_TOKEN` on host, room-fenced file review), composed à la carte via Pi's native `pi -e`. Delete the complected middleman `pi-builder-extension.ts`; keep `pi-extension.ts` (`pi-durable-runner`) strictly optional.
3. **Standalone CLI & Pi Roam plugins (zero Core coupling):** `senses-allure`, `oci-supply-chain`, `bayesian-posterior`, `design-compiler`, `codescene-health`, `qualitative-qda`, optional `pi-durable-runner`, and standalone organism scripts under `harness/project/<id>/` communicating strictly through plain versioned files on disk (`checklist.json`, `scores.json`, `verdicts.json`, `allure-results/*.json`, `oci.json`, `code-health.json`, `posterior.json`).

All existing governance invariants hold throughout: `SHARED` 3-repo oracle (`114/114`) untouched, `INV-1` (`raw/` append-only), `INV-2` (`docs/wiki/` and `docs/plan/` tool-free), `bin/loyly-clj spec` equivalence across core + plugins, static analysis green, and CodeScene `10.00/10.00`.

## References

Per `docs/wow/way-of-working.md` §3 (minimum reference rule), this slice rests on:

- `raw/run/2026-12-28-harness-simplification.md` — initial audit request and three-bucket verification brief.
- `raw/run/2026-12-28-simple-made-easy-and-pi-extensions.md` — operator direction to minimize Core (~700 LOC `bb`), remove model-babysitting/dispatcher bloat, and use composable Pi extensions.
- `docs/wow/way-of-working.md` — no plan entry, no code (§2); minimum reference rule (§3); spec/implementation firewall (§4); pruned-branch decisions (§6).
- `docs/wow/invariants.md` — `INV-1` (`raw/` immutability), `INV-2` (spec firewall in `docs/wiki/` and `docs/plan/`), `INV-5` (tests derive from `spec.feature`).
- `docs/wow/harness.md` — §1 two-phase prompting ("plan only, do not implement anything in this phase") and ratified DONE gates.
- `plugins/README.md` — existing `plugins/<id>/` catalog.
- `harness/specs/cycle.spec.feature` & `harness/project/loyly/cycle.spec.feature` — existing `59/59` executable specification baseline.
- `harness/specs/05-harness-simplification/plugin-protocol.md` — plain-file handoff contracts and Pi extension composition rules.

---

## 1. What Dies vs. What Stays (*Simple Made Easy* + Model Scaling)

Measured on `main` (`2ff891d`): `harness/loyly-clj/src/**` is **114 files / 20,321 LOC** (+ `formal/` **6 files / 1,210 LOC** = **21,531 LOC**), and `harness/pi-durable/**` is **51 files / 7,465 non-lock LOC**.

### 1.1 Delete (Not Move) — Incidental Complexity & Model Babysitting

As models improve, scaffolding written to work around weak instruction-following, multi-runtime glue, and duplicate viewers should be **deleted**, not relocated into plugins:

| Category | Current Footprint | Why Delete |
| --- | --- | --- |
| Multi-runtime polyglot glue (`loyly.node.*`, `loyly.platform` `#?(:clj :cljs)`, `nbb.edn`) | ~2,544 LOC | Four overlapping runtimes (`bb`, `nbb`, `squint`, `ts`) duplicate schema validation (`Malli` + `Ajv`) and process IO. Core needs `bb` alone. |
| Squint `.cljs` → committed `.mjs` double-layer in `harness/pi-durable/` (`docker-common`, `docker-vm`, `docker-panel-run`, `allurerc`, `loyly-*-plugin`, `panel-otel`) | ~3,297 LOC (1,456 `.cljs` + 1,841 `.mjs`) | Compiling CLJS into committed JS to call Node/Docker APIs doubles maintenance with zero domain value. Keep small plain `.ts`/`.mjs` where Node SDKs are actually required. |
| Complected builder middleman (`pi-builder-extension.ts` + `loyly.builder-host` timeout clamping / continuation heuristics / steer-inbox polling) | ~656 LOC | Duplicates `pi-docker-extension.ts`, hardcodes `codescene-tool.ts`, and babysits agent loops. Native `pi -e pi-docker-extension.ts` replaces it. |
| Redundant custom HTML/SVG replay & viewer code (`inline_viewers`, `mermaid_svg`, `replay_*`, `loyly.demo`) | ~1,600 LOC | Allure 3 renders `application/vnd.allure.diagrams.mermaid` natively (Mermaid v11) and Pi provides built-in zero-CDN HTML sharing (`pi --export` / `exportFromFile`). |
| 4 dual-runtime `.cljc` oracle ports (`gen_checklist`, `score`, `scoreboard`, `stamp_item_ids`) + 8 micro-wrappers | ~812 LOC | Once `nbb` is removed from Core, replace the 4 dual-runtime ports with a single slim `bb`-only `--root`-capable oracle helper (~150–200 LOC) atop untouched `SHARED` `harness/*.clj`. |
| Unwired / overlapping scaffolding (`formal/` overlap with JSON Schema — adjudicated in Phase 4) | up to ~1,210 LOC | Keep only properties not already enforced by schema/gate checks, or move out of Core. |

### 1.2 Irreducible Löyly Core (~700 LOC `bb` + untouched `SHARED` oracle)

No matter how smart models get, **physical boundaries and immutable receipts** cannot be left to prompts:

| Responsibility | Files / Role | Target LOC |
| --- | --- | ---: |
| **Clean-room fence & firewall** | Untouched `SHARED` `harness/{fence,check,verify,oracle,modules}.sh` + `harness/*.clj` (byte-identical across 3 repos) + core `grading_room` / room-integrity check | ~150 |
| **Checklist, score & receipt** | Slim `bb`-only `--root` oracle wrapper (`gen-checklist`, `score`, `scoreboard`, `stamp`) + `loyly.hjson` + `score_receipt` | ~220 |
| **Contract & verdict validation** | `live_contract` (spec/raw digest pins) + pure JSON validation of `verdicts.json`, `scores.json`, `code-health.json`, `oci.json` (`evidence/validate_*`, `audit_evidence`) | ~280 |
| **CLI entry** | Thin `bin/loyly-clj` dispatching only Core commands (no plugin scanner, no static plugin hint map) | ~50 |
| **Total new/retained `bb` Core** | **Zero `.cljs`, zero Node/TS, zero plugin imports, zero organism imports** | **~700** |

*(Module B `loyly.affordances` — 294 LOC, zero internal `loyly.*` deps — remains cleanly standalone as a single-file `bb` validator, not braided into the cycle kernel.)*

### 1.3 Two Orthogonal Pi Extensions (~450 LOC Plain TS Total)

Instead of building a custom Löyly extension/worker framework, use **Pi's native `-e` composition** strictly for Pi-side physical isolation and host-credential tools:

| Extension | Target Location & Size | Role |
| --- | --- | --- |
| **Docker / VM Sandbox** | `plugins/pi-sandbox/pi-docker-extension.ts` (~250 LOC plain TS; optional `gondolin-vm.ts` sibling) | Keeps `pi` and provider API keys on the host while routing `read`, `write`, `edit`, `bash`, `grep`, `find`, `ls` into a `--network none` container. Drops the 1,139 LOC Squint `docker-common`/`docker-vm` double-layer. |
| **CodeScene Host Tool** | `plugins/codescene-health/codescene-tool.ts` (~200 LOC plain TS) | Keeps `CS_ACCESS_TOKEN` on host and jails `file_path` to the mounted room. Decoupled from `pi-builder-extension.ts` so callers compose `pi -e docker -e codescene` opt-in. |
| *(Optional sugar)* | `plugins/pi-sandbox/loyly-pi-extension.ts` (~50 LOC, only if wanted) | Thin `/loyly-*` slash commands shelling out to the `bb` Core — zero logic inside the extension. |
| *(Optional overnight runner)* | `plugins/pi-durable-runner/pi-extension.ts` (188 LOC) | Crash-resumable 5-task SQLite state machine (`Builder/Gate/Grade/Panel/Cycle`) for long overnight runs or Pi Roam. Core has **zero** dependency on it. |

### 1.4 Standalone CLI & Pi Roam Plugins (Plain Files on Disk)

Core **never** imports, discovers, or routes to plugins. Operators or scripts invoke plugins directly, and everything composes via plain files in the cycle directory:

- `plugins/senses-allure/` — Allure 3 generation (native Mermaid v11, `pi-roam-cycle-viewer`, native `pi --export` HTML session sharing, Playwright/OTel probes).
- `plugins/oci-supply-chain/` — OCI 1.1 provenance bundle, secret scanner (`bin/loyly-oci-scan`), transcript capture (`bin/loyly-hook-capture`).
- `plugins/bayesian-posterior/` — Bayesian posterior estimation (`scores.json` → `posterior.json`).
- `plugins/design-compiler/` — Level 2 OpenAPI + Ash Mermaid export (`allure-results/*.json`).
- `plugins/codescene-health/` — `codescene-tool.ts` + `code-health.json` emitter.
- `plugins/qualitative-qda/` — Optional QDA/ICR gate (`icr-summary.json`, `study.qdpx`).
- `plugins/pi-durable-runner/` — Optional crash-resumable `pi-durable` orchestrator (`checklist.json` → `verdicts.json`).
- `harness/project/<id>/` — Standalone organism scripts (e.g. Sauna `01-011` blind-review check, `awp-v2/probes-to-allure.clj`) reading/writing plain verdict or Allure JSON files on disk — **not** a `policy.json` + `blind-probe` RPC protocol inside Core.

---

## 2. Governance & Baseline Protection

1. **Slice Location (`D-002`):** Lives in `harness/specs/05-harness-simplification/` — never `docs/plan/` (`INV-2` stack firewall + `checklist.golden.json` unchanged) and never top-level `harness/` (`harness/modules.sh` unchanged).
2. **Untouched `SHARED` Oracle:** The 11 `SHARED` files in `harness/modules.sh` stay byte-identical across all phases (`114/114` oracle checks).
3. **Two-Phase Discipline (`docs/wow/harness.md` §1):** Phase 0 delivers this minimal spec/PR with zero production code edits. Implementation executes in Phases 1–4 with `bb`, `clj-kondo`, and CodeScene (`10.00/10.00`) active.
4. **Incremental `@simplify-*` Gating (`D-007`):** Only 5 crisp `@simplify-*` scenarios (`@simplify-001..005`), activated as each phase lands — zero stubbing.

---

## 3. Sequenced Execution Plan (4 Compact Phases)

| Phase | Scope | Hard Exit Gate |
| --- | --- | --- |
| **Phase 0 (This PR)** | Freeze `raw/run/` addendum + `SHA256SUMS`; publish minimal `harness/specs/05-harness-simplification/` plan, file contracts, 5 `@simplify-*` scenarios, tickets, decisions. Zero code changes. | `shasum -a 256 -c raw/run/SHA256SUMS`, `harness/check.sh --local` (`114/114`), `bin/loyly-clj spec` (`59/59`), `INV-2` zero new hits |
| **Phase 1 (Decouple Organisms & Core Contracts)** | Move shared schemas/instructions out of `harness/pi-durable/` into `harness/schemas/` and `harness/instructions/`; move Sauna `01-011` blind-review & `loyly.project.loyly` out of Core into standalone `harness/project/loyly/` scripts emitting plain verdict/Allure files; register `loyly.audit-evidence` in `scripts/analyze.clj`. | Zero `loyly.project.loyly` imports in Core; `harness/schemas/` & `harness/instructions/` self-contained (`@simplify-004`); `awp-v2` smoke check green; `analyze` + CodeScene `10.00/10.00` |
| **Phase 2 (Extract Standalone Plugins Over Plain Files)** | Extract `bayesian-posterior`, `qualitative-qda`, `codescene-health`, `design-compiler` (`@cycle-037`), `oci-supply-chain`, and `senses-allure` into `plugins/<id>/` with standalone CLI binaries + `spec.feature`/`test.sh`, breaking `oci <-> study` and `oci <-> measure` cycles via plain JSON/Allure files on disk. Delete redundant custom HTML/SVG replay viewers in favor of Allure 3 native Mermaid + `pi --export`. | Core `spec` green with `plugins/` absent; per-plugin `test.sh` + `spec --all` green (`@simplify-002`, `@simplify-005`); zero Core `require`s into `plugins/`; CodeScene `10.00/10.00` |
| **Phase 3 (Clean Pi Extensions & Delete Middleman)** | Move `pi-docker-extension.ts` (plain TS, deleting 1,139 LOC Squint `docker-common`/`docker-vm` double-layer) → `plugins/pi-sandbox/`; decouple `codescene-tool.ts` → `plugins/codescene-health/` for opt-in `pi -e`; **delete `pi-builder-extension.ts` & `loyly.builder-host` babysitting**; move optional `pi-extension.ts` → `plugins/pi-durable-runner/`. | `pi -e plugins/pi-sandbox/pi-docker-extension.ts -e plugins/codescene-health/codescene-tool.ts` works à la carte (`@simplify-003`); zero Squint double-layer; CodeScene `10.00/10.00` |
| **Phase 4 (Converge Core to ~700 LOC `bb`-Only)** | Delete `nbb`, `loyly.node.*`, `loyly.platform`, `loyly.demo`, and the 4 dual-runtime `.cljc` oracle ports; replace with slim `bb`-only `--root` oracle wrapper atop untouched `SHARED` `harness/*.clj`; slim `bin/loyly-clj` to Core commands only; adjudicate/prune overlapping `formal/` checks. | Core `harness/loyly-clj/src/` ~700 LOC pure `bb` (`@simplify-001`), zero Node/TS deps in Core, `114/114` `SHARED` oracle untouched, `spec` + `spec --all` + `analyze` + CodeScene `10.00/10.00` green |

## Acceptance

- Executable specs: `harness/specs/05-harness-simplification/spec.feature` (`@simplify-001..005`).
- File contracts & Pi extensions: `harness/specs/05-harness-simplification/plugin-protocol.md`.
- Tickets: `harness/specs/05-harness-simplification/tickets.md`.
- Decisions: `harness/specs/05-harness-simplification/decisions.md` (`D-001..D-009`).
