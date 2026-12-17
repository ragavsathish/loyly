# Oracle Findings — `docs-site` Prototype Run (2026-12-17)

Immutable raw record per `docs/wow/from-prototype.md` §3.

- **Prototype commit:** `db62a67` (with uncommitted Cycles v3 preview)
- **Oracle driver:** `plugins/docs-site/oracle/driver.clj`
- **Neutral cases:** `plugins/docs-site/oracle/cases.json` (10 cases: `case-01`..`case-10`)
- **Normalised keys:** `plugins/docs-site/oracle/normalised-keys.json` (`git_sha`, `absolute_temp_paths`, `elapsed_ms`)
- **Stored-run reproduction check (§2):** `10/10 identical` against `plugins/docs-site/oracle/reference.json`.

## Findings Recorded Before Rebuild

1. **Finding F1 (`case-01`, `case-05`, `plugins/docs-site/impl/generate.clj`):**
   The prototype emits 6 pages (`index.html`, `cycles.html`, `adopt.html`, `architecture.html`, `plugins.html`, `method.html`) and `20` files total, but does not yet render `from-prototype.html` from `docs/wow/from-prototype.md` (`missing_files: ["from-prototype.html"]`, `present: false`, all 9 headings missing, worked example table absent).
2. **Finding F2 (`case-02`, `case-03`, `case-04`):**
   The prototype accurately derives all `8` plugin manifests (`plugins/*/plugin.json`), `54` core + `75` legacy oracle scenarios, `8` diagrams, `3` standalone guides, and all `10` filed cycles (`02..11`, `206` verdicts) with zero invented entries.
3. **Finding F3 (`case-06`..`case-10`):**
   The prototype conforms to light-first DTCG 2025.10 token-only theming (`24` colours, `0` illegal hexes, `forced_dark_media: false`), exposes all `6` WebMCP `data-tool` bindings and required ARIA roles, has `0` broken local links, is byte-for-byte deterministic across two runs, and refuses cleanly with no partial `index.html` when `harness/spec.feature` is missing.

## Spec Actions Required Before Build

- Add `FromPrototype` screen (`/from-prototype.html`) to `docs/affordances.yaml`.
- Record Decision `D7` in `docs/decisions.md` (prototype-as-oracle verification + Markdown-derived `from-prototype.html`).
- Add `@docs-site-012` to `docs/spec.feature` verifying `from-prototype.html` is rendered directly from `docs/wow/from-prototype.md` and linked from `method.html` and `adopt.html`.
- Set `oracle/golden.json` to promise `case-01.missing_files: []`, `case-05.present: true`, `case-05.missing_headings: []`, `case-05.has_worked_example_table: true`, and `case-09.emitted_file_count: 21`, leaving `oracle/reference.json` intact as the prototype's recorded output.
