# Plugin: Runtime Senses & Allure 3 Lifecycle Probes

Optional Löyly plugin providing 26 schema-interoperable lifecycle physics probes (`pre-production`, `deploy`, `release`, `post-release`), Playwright/OTel/concurrency specialist panels, and Allure 3 report rendering.

- **Not required for Core Löyly:** Core scoring (`score.clj`) accepts plain `verdicts.json` from any test runner or grader without Allure 3 or Docker probes.
- **Sensory Runtime Image:** [`harness/project/loyly/Dockerfile.senses`](../../harness/project/loyly/Dockerfile.senses) (Node + Chromium + `libfaketime`)
- **CLI Entrypoints:** `bin/loyly-clj measure list|run|summary|diff|pack|unpack|gate|render|history-replay`
- **Allure-First Confidence & Gaps:** Reuses native Allure 3 (`awesome` split view, `@allurereport/charts-api` 5-layer pyramid & pillar blocker heatmap, 5 pillar environments, release-blocker categories, `history.jsonl`, `qualityGate`) extended thinly with zero-CDN inline schema viewers (`inline_viewers.cljc`) and `loyly-gap-plugin.cljs` (grounded in `raw/run/oracle-allure-confidence-viewer.md`).
- **Specs:** `@cycle-022`, `@cycle-031`, `@cycle-034`, `@cycle-035`, `@loyly-cycle-005`
