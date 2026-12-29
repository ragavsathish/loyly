# Decisions: Slice 05 — Minimal Harness Core, Pi Extensions & Plain-File Plugins

A decision selects one branch and prunes the rest (`docs/wow/way-of-working.md` §6). Every decision below cites `harness/specs/05-harness-simplification/plan.md`.

---

## D-001: Deliver Phase 0 governance & minimal spec as a PR before any code mutation

- **Cites:** `plan.md` §2–3, `docs/wow/harness.md` §1, `docs/wow/way-of-working.md` §2.
- **Choice:** Land Phase 0 exclusively (immutable `raw/run/` addenda + `SHA256SUMS` + `harness/specs/05-harness-simplification/*`) as a reviewable PR with zero production code mutations.
- **Pruned branch:** Refactoring Clojure/TS production code inside the planning PR. Rejected per `docs/wow/harness.md` §1 (plan and implement in separate runs) and `way-of-working.md` §2 (ratified plan before code).

## D-002: House Slice 05 under `harness/specs/05-harness-simplification/` rather than `docs/plan/` or top-level `harness/`

- **Cites:** `plan.md` §2, `docs/wow/invariants.md` (`INV-2`), `harness/modules.sh`.
- **Choice:** Keep Slice 05 under `harness/specs/05-harness-simplification/`.
- **Pruned branch:** Placing it in `docs/plan/` or top-level `harness/`. Rejected because `docs/plan/` is governed by the `INV-2` stack-free firewall and `harness/gen_checklist.clj` (`checklist.golden.json`), and `harness/modules.sh` restricts top-level files in `harness/`.

## D-003: Converge Core to ~700 LOC pure Babashka (`bb`) — delete `nbb`, `.cljs`, and Squint double-layers

- **Cites:** `plan.md` §1.1–1.2, `@simplify-001`.
- **Choice:** Delete `nbb`, `loyly.node.*`, `loyly.platform` `#?(:clj :cljs)`, and the 3,297 LOC Squint `.cljs` → committed `.mjs` double-layer. Core runs 100% on `bb` (~700 LOC: fence, firewall, checklist, score, receipt, contract validation); Node/TS stays strictly inside plugins/extensions that genuinely wrap Node SDKs (`pi-sandbox`, `codescene-health`, `senses-allure`, `oci-supply-chain`, optional `pi-durable-runner`).
- **Pruned branch:** Keeping a `~2,400–2,700` LOC multi-feature core or dual `:clj`/`:cljs` reader conditionals. Rejected under *Simple Made Easy*: incidental runtime shims and babysitting code grow complexity without improving verification.

## D-004: Move organism-specific checks into standalone `harness/project/<id>/` scripts (NO `policy.json` or `blind-probe` RPC in Core)

- **Cites:** `plan.md` §1.4, `plugin-protocol.md` §2, `@simplify-001`, `@simplify-002`.
- **Choice:** Move `loyly.project.loyly` and Sauna `01-011` blind-review parsing/probing completely out of Core into standalone `harness/project/loyly/` scripts that read/write plain `verdicts.json` and `allure-results/*.json` files on disk — the exact same pattern already used by `harness/project/awp-v2/probes-to-allure.clj`.
- **Pruned branch:** Introducing a Sauna-shaped `policy.json` schema (`booking_slice`, `default_panel_plan`, `blind_review`) plus a stdin/stdout `blind-probe` RPC protocol inside Core (`~500+` LOC). Rejected because teaching Core a custom RPC protocol just for one project's `01-011` scenario still complects Core with Sauna.

## D-005: Keep `SHARED` 3-repo oracle byte-identical and replace 4 dual-runtime `.cljc` ports with one slim `bb` `--root` helper

- **Cites:** `plan.md` §1.1–1.2 & §3 (Phase 4), `harness/modules.sh`, `@simplify-001`.
- **Choice:** Never touch the 11 `SHARED` files in `harness/modules.sh` (`114/114`). Once `nbb` is removed in Phase 4, delete `loyly.demo` and the 4 dual-runtime `.cljc` ports (`gen_checklist`, `score`, `scoreboard`, `stamp_item_ids`), replacing them with a single slim `bb`-only `--root`-capable oracle helper (~150–200 LOC) + `loyly.hjson`.
- **Pruned branch:** Modifying `SHARED` `harness/*.clj` (breaks 3-repo parity) or keeping 4 dual-runtime `.cljc` ports forever.

## D-006: Relocate shared schemas & instructions out of `harness/pi-durable/` into `harness/schemas/` & `harness/instructions/`

- **Cites:** `plan.md` §3 (Phase 1), `@simplify-004`.
- **Choice:** Move shared `*.schema.json` and `*-instruction*.md` files into `harness/schemas/` and `harness/instructions/` first in Phase 1, and update `drivers/resolve-repo` so Core has zero dependency on `harness/pi-durable/`.
- **Pruned branch:** Leaving core contracts buried inside `harness/pi-durable/`. Rejected because contract validation must work with any agent or runner.

## D-007: No in-core plugin dispatcher or static hint map — compose via plain files on disk and keep 5 crisp `@simplify-*` scenarios

- **Cites:** `plan.md` §1.4 & §2, `plugin-protocol.md` §1–2, `@simplify-001`, `@simplify-002`, `@simplify-005`.
- **Choice:** Plugins are standalone CLIs (`plugins/<id>/bin/*`) and Pi extensions (`pi -e ...`) exchanging versioned files on disk (`checklist.json`, `scores.json`, `verdicts.json`, `allure-results/*.json`, `oci.json`, `code-health.json`, `posterior.json`). Core `bin/loyly-clj` serves Core commands only, with **zero** manifest scanner and **zero** hardcoded plugin hint map. Gate the simplification with 5 crisp `@simplify-001..005` scenarios activated per phase.
- **Pruned branch:** Building a custom `loyly.plugin.v1` command dispatcher, duplicate-command resolver, static plugin-name hint map inside `bin/loyly-clj`, and 10 meta-scenarios. Rejected under *Simple Made Easy*: a static hint map inside Core re-complects Core with every plugin's name and CLI shape, and plain executables + files on disk already compose cleanly without a middleman.

## D-008: Delete redundant custom HTML/SVG replay viewers in favor of Allure 3 native Mermaid v11 + `pi --export`

- **Cites:** `plan.md` §1.1 & §3 (Phase 2), `plugin-protocol.md` §2.
- **Choice:** Delete custom HTML/SVG viewer and replay scaffolding (`inline_viewers`, `mermaid_svg`, `replay_*`) when extracting `senses-allure`, relying on Allure 3's native `application/vnd.allure.diagrams.mermaid` renderer, `plugins/senses-allure/pi-roam-cycle-viewer/`, and Pi's built-in zero-CDN `pi --export` / `exportFromFile` HTML session sharing.
- **Pruned branch:** Moving ~1,565 LOC of custom HTML/SVG viewer code intact into `plugins/senses-allure/`. Rejected because moving bloat does not simplify it when native upstream viewers already exist.

## D-009: Keep 2 orthogonal plain-TS Pi extensions (`pi-docker-extension`, `codescene-tool`), delete `pi-builder-extension`, keep `pi-durable` optional

- **Cites:** `plan.md` §1.3, `plugin-protocol.md` §3, `raw/run/2026-12-28-simple-made-easy-and-pi-extensions.md`, `@simplify-003`.
- **Choice:**
  1. Keep `pi-docker-extension.ts` (~250 LOC plain TS in `plugins/pi-sandbox/`, dropping the 1,139 LOC Squint `docker-common`/`docker-vm` double-layer) — irreducible physical fence keeping provider API keys on the host while routing file/shell tools into `--network none` Docker.
  2. Keep `codescene-tool.ts` (~200 LOC plain TS in `plugins/codescene-health/`) — irreducible credential fence (`CS_ACCESS_TOKEN` on host, room-fenced `resolveRoomFile`), unwrapped from `pi-builder-extension.ts` so callers compose `pi -e docker -e codescene` opt-in.
  3. **Delete `pi-builder-extension.ts` (345 LOC)** and `loyly.builder-host` babysitting glue (duplicate remote ops, hardcoded CodeScene tool, timeout clamping, continuation heuristics, steer-inbox polling).
  4. Keep `pi-extension.ts` (188 LOC `pi-durable` 5-task SQLite runner) strictly optional in `plugins/pi-durable-runner/` with zero Core dependency.
  5. Keep Löyly Core agent-agnostic (`bb` over disk files), never complected into Pi (at most an optional ~50 LOC `/loyly-*` slash-command wrapper if wanted).
- **Pruned branch:** Rewriting Löyly Core itself inside Pi, keeping `pi-builder-extension.ts`, or requiring `pi-durable` in Core. Rejected because Core must stay usable by any agent (Pi, Claude Code, Antigravity) while Pi's native `-e` flags already solve Pi-side composition cleanly.
