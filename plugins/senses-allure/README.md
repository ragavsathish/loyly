# Plugin: Runtime Senses & Allure 3 Lifecycle Probes

Optional Löyly plugin providing 26 schema-interoperable lifecycle physics probes (`pre-production`, `deploy`, `release`, `post-release`), Playwright/OTel/concurrency specialist panels, and Allure 3 report rendering.

- **Not required for Core Löyly:** Core scoring (`score.clj`) accepts plain `verdicts.json` from any test runner or grader without Allure 3 or Docker probes.
- **Sensory Runtime Image:** [`harness/project/loyly/Dockerfile.senses`](../../harness/project/loyly/Dockerfile.senses) (Node + Chromium + `libfaketime`)
- **CLI Entrypoints:** `bin/loyly-clj measure list|run|summary|diff|pack|unpack|gate|render`
- **Specs:** `@cycle-022`, `@cycle-031`, `@loyly-cycle-005`
