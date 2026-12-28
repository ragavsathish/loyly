# Tickets: Slice 05 — Minimal Harness Core, Pi Extensions & Plain-File Plugins

Cites: `harness/specs/05-harness-simplification/plan.md`, `harness/specs/05-harness-simplification/plugin-protocol.md`, `harness/specs/05-harness-simplification/spec.feature`.

Execution rule (`docs/wow/harness.md` §1): Work one ticket at a time in RED -> GREEN -> REFACTOR order inside environments with `bb`, `clj-kondo`, and CodeScene active. Never edit `SHARED` files in `harness/modules.sh`, existing `raw/` files, `docs/wiki/`, or `docs/plan/`. Activate `@simplify-001..005` incrementally as each phase lands — never stub scenarios green.

---

## Phase 1 — Decouple Core Contracts & Organisms

### T-101: Relocate shared schemas & instructions out of `harness/pi-durable/`
- **Cites:** `plan.md` §3 (Phase 1), `decisions.md` `D-006`, `@simplify-004`.
- **Targets:** `harness/schemas/*.schema.json`, `harness/instructions/*-instruction*.md`, `harness/loyly-clj/src/loyly/{drivers,live_contract,grading_room,evidence/validate_schema}.*`, `skills/loyly-cycle/SKILL.md`.
- **Action:** Move schemas and agent instructions from `harness/pi-durable/` into `harness/schemas/` and `harness/instructions/`. Update `drivers/resolve-repo` to detect `harness/schemas` + `harness/modules.sh` rather than requiring `harness/pi-durable/`.
- **Exit gate:** `@simplify-004` passes with `harness/pi-durable/` absent; `bin/loyly-clj spec` green; CodeScene `10.00/10.00`.

### T-102: Move organism-specific logic (`loyly.project.loyly` & Sauna `01-011` blind review) out of Core
- **Cites:** `plan.md` §1.4 & §3 (Phase 1), `decisions.md` `D-004`, `@simplify-001`, `@simplify-002`.
- **Targets:** `harness/project/loyly/`, `harness/project/awp-v2/`, `harness/loyly-clj/src/loyly/{blind_review*,blind_agent*,project/loyly*,evidence/check_room,drivers}.*`, `harness/loyly-clj/scripts/analyze.clj`.
- **Action:** Move Sauna `01-011` blind-review parsing/probing and `loyly.project.loyly` constants out of Core into standalone `harness/project/loyly/` scripts emitting plain `verdicts.json` / `allure-results/*.json` files on disk (no `policy.json` or `blind-probe` RPC in Core). Add `loyly.audit-evidence` to `entry-namespaces` in `scripts/analyze.clj` and remove `loyly.project.loyly` from `barrel-namespaces`.
- **Exit gate:** Zero `loyly.project.loyly` imports in Core; `awp-v2` works cleanly without sauna defaults; `bin/loyly-clj analyze` and CodeScene `10.00/10.00` green.

---

## Phase 2 — Extract Standalone Plugins Over Plain Files & Delete Viewer Bloat

### T-201: Extract leaf plugins (`bayesian-posterior`, `qualitative-qda`, `codescene-health`, `design-compiler`)
- **Cites:** `plan.md` §1.4 & §3 (Phase 2), `plugin-protocol.md` §2 & §4, `@simplify-002`, `@simplify-005`.
- **Targets:** `plugins/{bayesian-posterior,qualitative-qda,codescene-health,design-compiler}/`, `harness/loyly-clj/src/loyly/{posterior*,evidence/qualitative,code_health,evidence/audit,spec_check/*}.*`.
- **Action:** Move each leaf capability and its Gherkin scenarios into `plugins/<id>/` with standalone CLI binaries + `spec.feature` + `test.sh`. Decouple `evidence/audit` from `loyly.code-health` onto plain `code-health.json`; move `@cycle-037` into `plugins/design-compiler/`.
- **Exit gate:** Core has zero `require` edges into leaf plugins; each plugin's `test.sh` passes standalone; `analyze` + CodeScene `10.00/10.00`.

### T-202: Extract `oci-supply-chain` & `senses-allure` and delete redundant custom viewers
- **Cites:** `plan.md` §1.1 & §3 (Phase 2), `decisions.md` `D-008`, `@simplify-002`, `@simplify-005`.
- **Targets:** `plugins/{oci-supply-chain,senses-allure}/`, `harness/loyly-clj/src/loyly/{cycle_oci,oci/*,measure*,probes/*,inline_viewers,mermaid_svg,pidurable_viz,replay_*,render_allure}.*`, `harness/pi-durable/cljs/{allurerc,loyly-allure-plugin,loyly-gap-plugin,panel-otel-instrumentation}.cljs`.
- **Action:** Break `oci <-> study` and `oci <-> measure` cycles over plain JSON/Allure files on disk. Move OCI provenance + scanning into `plugins/oci-supply-chain/` and Allure/probes/Pi Roam viewer into `plugins/senses-allure/`. **Delete** redundant custom HTML/SVG replay & viewer code superseded by Allure 3 native Mermaid v11 (`application/vnd.allure.diagrams.mermaid`) and native `pi --export`.
- **Exit gate:** Zero cross-plugin `require` edges; `awp-v2` `probes-to-allure.clj` + `measure` + `posterior` green; `@simplify-002` and `@simplify-005` pass; CodeScene `10.00/10.00`.

---

## Phase 3 — Clean Pi Extensions & Delete Complected Middleman

### T-301: Stand up plain-TS `pi-docker-extension.ts` & decoupled `codescene-tool.ts`
- **Cites:** `plan.md` §1.3 & §3 (Phase 3), `plugin-protocol.md` §3, `decisions.md` `D-009`, `@simplify-003`.
- **Targets:** `plugins/pi-sandbox/pi-docker-extension.ts` (+ optional `gondolin-vm.ts`), `plugins/codescene-health/codescene-tool.ts`, `harness/pi-durable/{cljs/docker-*.cljs,docker-*.mjs}`.
- **Action:** Move `pi-docker-extension.ts` to `plugins/pi-sandbox/` as clean plain TS (~250 LOC), **deleting the 1,139 LOC Squint `docker-common`/`docker-vm` `.cljs` + `.mjs` double-layer**. Unwrap `codescene-tool.ts` (~200 LOC plain TS) in `plugins/codescene-health/` so it composes opt-in via `pi -e`.
- **Exit gate:** `pi -e plugins/pi-sandbox/pi-docker-extension.ts` and `pi -e ... -e plugins/codescene-health/codescene-tool.ts` keep host keys isolated while fencing container/room file & shell tools; CodeScene `10.00/10.00`.

### T-302: Delete `pi-builder-extension.ts` middleman & isolate optional `pi-durable-runner`
- **Cites:** `plan.md` §1.1 & §1.3, `decisions.md` `D-009`, `@simplify-003`.
- **Targets:** `harness/pi-durable/{pi-builder-extension.ts,pi-extension.ts}`, `harness/loyly-clj/src/loyly/{builder_host,panel_*,reassess_panel,launch_config,worker_config,grader_shards,node/pi_worker*}.*`, `plugins/pi-durable-runner/`.
- **Action:** **Delete** `pi-builder-extension.ts` (345 LOC) and `loyly.builder-host` babysitting glue (timeout clamping, continuation heuristics, steer-inbox polling). Move optional `pi-extension.ts` (188 LOC durable 5-task SQLite runner) into `plugins/pi-durable-runner/` communicating via `checklist.json` → `verdicts.json`.
- **Exit gate:** `@simplify-003` passes; Core has zero dependency on `pi-durable` or `plugins/pi-durable-runner/`.

---

## Phase 4 — Converge Core to ~700 LOC Pure Babashka

### T-401: Delete `nbb`, `loyly.node.*`, `loyly.platform`, `loyly.demo`, and dual-runtime oracle `.cljc` ports
- **Cites:** `plan.md` §1.1–1.2 & §3 (Phase 4), `decisions.md` `D-003`, `D-005`, `@simplify-001`.
- **Targets:** `harness/loyly-clj/src/loyly/{node/*,platform.cljc,demo.clj,gen_checklist.cljc,score.cljc,scoreboard.cljc,stamp_item_ids.cljc}`, `harness/loyly-clj/{nbb.edn,package*.json}`, `harness/loyly-clj/bin/loyly-clj`.
- **Action:** Keep the 11 `SHARED` files in `harness/modules.sh` byte-identical. Delete all `.cljs` files, `loyly.node.*`, `loyly.platform`, `loyly.demo`, and the 4 dual-runtime `.cljc` oracle ports; replace with a single slim `bb`-only `--root`-capable oracle helper (~150–200 LOC) + `loyly.hjson`. Slim `bin/loyly-clj` to Core commands only (no plugin scanner or static hint map).
- **Exit gate:** `harness/check.sh --local` (`114/114`), `awp-v2 --root` smoke check, zero Node/TS deps in Core.

### T-402: Adjudicate `formal/` overlap & verify ~700 LOC Core budget
- **Cites:** `plan.md` §1.1–1.2, `@simplify-001`, `@simplify-005`.
- **Targets:** `harness/loyly-clj/formal/`, `harness/loyly-clj/src/`, `harness/loyly-clj/scripts/analyze.clj`.
- **Action:** Prune `formal/` checks duplicated by JSON Schema / core gates (recording any pruned proofs in `decisions.md`); verify core `harness/loyly-clj/src/` lands at **~700 LOC** pure `bb` (with `loyly.affordances` cleanly standalone as Module B), core `bin/loyly-clj spec` passes with `plugins/` absent, per-plugin suites pass, `bin/loyly-clj analyze` passes across Core + `plugins/`, and every modified/moved file scores **CodeScene `10.00/10.00`**.
- **Exit gate:** `@simplify-001..005` all green; `114/114` `SHARED` oracle green; Core LOC budget & CodeScene `10.00/10.00` verified.
