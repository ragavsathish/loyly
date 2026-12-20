# Oracle Note — Allure-First Confidence & Gap Viewer (`C02..C16` Vibe Prototype)

Recorded: 2026-12-20
Scope: `plugins/senses-allure`, `harness/pi-durable` (`allurerc`, custom Allure 3 plugin), `harness/loyly-clj` (`measure`)
Status: Frozen raw oracle note (never edited after hashing in `raw/run/SHA256SUMS`)

## Verbatim Operator Directives

1. > "I know allure supports this viewers for example playwright trace viewer etc , how to build custom viewer for allure to visualize all of our schema also compare with cycles as allure supports history and we get history from previous cycles"
2. > "lets do vibe first, and then we cycle"
3. > "Show me contact sheet"
4. > "Objective is to bring confidence in and show gaps in cycles"
5. > "Re use allure as much as possible and extend on top"
6. > "Ok"

## Empirical Findings from the 15-Cycle Vibe Oracle (`Cycles 02..16`)

### F1 — Native Allure 3 (`3.33.0`) Already Covers ~90% of Confidence & Gap Visualization
Inspecting `@allurereport/plugin-awesome`, `@allurereport/plugin-dashboard`, `@allurereport/charts-api`, and `@allurereport/plugin-api` proved that Allure 3 natively provides:
- `awesome` `layout: "split"` with built-in test tree, search, history tab, retries, flaky detection, dark/light theme, and sandboxed inline `text/html` attachment preview.
- 10 built-in confidence & gap charts via `@allurereport/charts-api`: `currentStatus`, `statusDynamics`, `statusTransitions` (fixed vs regressed), `testingPyramid` (driven by standard `layer` label), `problemsDistribution` (`by: "environment"`), `stabilityDistribution` (`groupBy: "feature"`), `testBaseGrowthDynamics`, `coverageDiff`, `statusAgePyramid`, and `durationDynamics`.
- `environments` matching our 5 verification pillars (`spec`, `blind-review`, `panel`, `code-health`, `design`). Constraint discovered: Allure 3 rejects `/` in environment `name` (`name must not contain path-like segments`), so names must avoid slashes (e.g. `(L1 & L2)` instead of `(L1/L2)`).
- `categories` classifying release blockers natively (`Release Blocker — Specialist Panel UI/UX`, `Release Blocker — CodeScene Floor`, `Release Blocker — Spec Conformance`, `Blind Review Handoff`).
- `qualityGate` evaluating release-blocking thresholds natively (`maxFailures: 0`, `minTestsCount: 1`).
- `globalAttachments` attaching cycle receipts (`oci.json`, `scores.json`, `panel-assessment.json`, `code-health.json`) at report level.
- Single-file append-only `history.jsonl` (`historyPath` + `appendHistory: true`) matching runs across cycles by `historyId`.

### F2 — Panel Probe `historyId` Drift Defect (`excluded: true` Missing)
Replaying Cycles `02..16` against Allure 3 revealed `new: 27` on Cycle 16 and `"No history information available"` on `loyly.booking-core.01-003.panel-browser-ui-ux` because raw panel results placed volatile per-run parameters (`cycle`, `candidate_sha256`, `exported_spans`, `http_status`) in `parameters[]` without `"excluded": true`.
- Normalizing non-excluded run parameters to `"excluded": true` during replay caused `new` to drop from `27` to `0`, stitched `panel-browser-ui-ux` cleanly across Cycles `12 → 16` (`History 4` tab in Allure `awesome`), and enabled Allure 3's native `flaky: 1` detection.
- Replay MUST record `drifted_param_results` as an explicit telemetry hygiene gap rather than silently hiding raw probe drift.

### F3 — Telemetry MIME & Mermaid Syntax Edge Cases
- Real Cycle 16 telemetry attachments use `"name": "otel-span-jsonl"` and `"type": "application/jsonl"`; viewers must accept `.jsonl`, `application/jsonl`, and `application/x-ndjson`.
- Real Ash Design Compiler `.mmd` files use quoted `erDiagram` entities (`"SiteBundle" {`), `||--||` edges, `classDiagram` blocks, and spaced flowchart pipe labels (`idle --> |deflect_reverse_patch| deflecting`). Offline zero-CDN SVG rendering must parse all of these cleanly.

### F4 — Exact ~10% Extension Surface Needed on Top of Allure 3
Allure 3 cannot compute or render two things natively:
1. **Inline offline zero-CDN schema viewers** (`text/html` preview attachments alongside canonical JSON/YAML/MMD):
   - W3C DTCG `tokens.json` light/dark swatches + spacing/radii
   - Stack-free `affordances.yaml` screen & composed-action matrix
   - OpenAPI 3.1 endpoint & response explorer (`openapi.json`)
   - Offline Ash Mermaid SVG diagrams (`*.mmd`)
   - OpenTelemetry span waterfall (`otel-span-jsonl`, p50/p95/5xx)
   - CodeScene `loyly.code-health.v1` filterable score heatmap
2. **Thin Gap Register & Cross-Cycle Diff Plugin + Ledger (`loylyGaps`)**:
   - Separate authoritative **Gherkin spec counts** (`scores.json` 1:1, e.g. `45/45`) from **Specialist Panel probes** (`3/4`) and **CodeScene / Design gates**.
   - Surface 3 explicit gap buckets: **Release Blockers**, **Evidence & Coverage Blind Spots** (e.g. `OCI pushed: false`, raw probe parameter drift, external L2 cut provenance), and **Confidence Gained vs Prior Cycle** (closed CodeScene files, surprises reduced to zero, recovered specs).
   - Provide Cycle A vs Cycle B per-`historyId` and CodeScene per-file recovery diffs (`30/45 → 56/56`), plus 4 Pillar summary checks in Allure's unified portal via `info().checks`.
   - Zero external CDN fetches (`<script src="http`, `<link href="http`) anywhere in emitted HTML.
