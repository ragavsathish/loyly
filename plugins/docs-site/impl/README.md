# Track Notes — `plugins/docs-site/impl/`

Cites: [`../docs/plan.md`](../docs/plan.md), [`../docs/decisions.md`](../docs/decisions.md),
[`../docs/affordances.yaml`](../docs/affordances.yaml), [`../docs/tokens.json`](../docs/tokens.json),
[`../docs/spec.feature`](../docs/spec.feature).

## Tool & Design Choices

- **Runtime:** Babashka (`bb`) — zero dependencies beyond Core Löyly.
- **Shared Assets (`assets/site.css`, `assets/site.js`):** Generated once from
  `docs/tokens.json` (`tokensOnly: true`, light-first Nordic editorial palette
  matching `docs/method-flow.html`, opt-in dark toggle) and linked cleanly by
  all five emitted pages.
- **Greenfield Bundle:** Emits `index.html`, `adopt.html`, `architecture.html`,
  `plugins.html`, `method.html`, `assets/`, `diagrams/`, `guides/`, `.nojekyll`,
  and deterministic `build-manifest.json` (SHA-256 per emitted file). Zero
  legacy `spec-v2.html`, `eval/`, or `replay/` carry-over (D5).
- **Gate (`gate.clj`):** Verifies all ten scenarios (`@docs-site-001`..`@docs-site-010`).
