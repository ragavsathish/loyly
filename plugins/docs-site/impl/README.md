# Track Notes — `plugins/docs-site/impl/`

Cites: [`../docs/plan.md`](../docs/plan.md), [`../docs/decisions.md`](../docs/decisions.md),
[`../docs/affordances.yaml`](../docs/affordances.yaml), [`../../../docs/plan/tokens.json`](../../../docs/plan/tokens.json),
[`../docs/spec.feature`](../docs/spec.feature).

## Tool & Design Choices

- **Runtime:** Babashka (`bb`) — zero dependencies beyond Core Löyly.
- **Shared Assets (`assets/site.css`, `assets/site.js`, `tokens.json`):** Generated once from
  the canonical brand file `docs/plan/tokens.json` (`tokensOnly: true`, warm Finnish sauna
  timber, birch paper, kiuas ember, spruce, `Archivo` / `Source Serif 4` / `IBM Plex Mono`,
  opt-in dark toggle) and linked cleanly by all seven emitted pages (D8).
- **Greenfield Bundle:** Emits `index.html` (Living Organism Philosophy & Overview),
  `cycles.html`, `adopt.html`, `architecture.html`, `plugins.html`, `method.html`,
  `from-prototype.html`, `data/cycles.json`, `tokens.json`, `assets/`, `diagrams/`,
  `guides/`, `.nojekyll`, and deterministic `build-manifest.json` (SHA-256 per
  emitted file). Zero legacy `spec-v2.html`, `eval/`, or `replay/` carry-over (D5).
- **Prototype Oracle (`../oracle/driver.clj`):** Read-only lane-agnostic driver
  verifying 10 neutral cases against `../oracle/golden.json` after confirming
  stored-run reproduction (`../oracle/reference.json`).
- **Gate (`gate.clj`):** Verifies all thirteen scenarios (`@docs-site-001`..`@docs-site-013`).
