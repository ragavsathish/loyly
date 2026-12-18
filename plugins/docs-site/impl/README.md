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
- **Modular Source Layout (`10.00/10.00` CodeScene Code Health):**
  - Entrypoint `generate.clj` adds its sibling directory to Babashka's classpath (`babashka.classpath/add-classpath`) and composes focused modules under `docs_site/` (`loader.clj`, `html.clj`, `assets.clj`, `markdown.clj`, `page_home.clj`, `page_cycles.clj`, `pages_editorial.clj`) plus tokenized `assets/styles.css` and modular browser scripts (`assets/core.js`, `assets/cycles.js`, `assets/organism_dom.js`, `assets/organism_sim.js`, concatenated into the single emitted `assets/site.js`).
  - Gate `gate.clj` composes `gate_checks/` (`support.clj`, `core.clj`, `advanced.clj`) to verify all fifteen scenarios (`@docs-site-001`..`@docs-site-015`).
  - Prototype Oracle `../oracle/driver.clj` composes `../oracle/oracle_lib/` (`cli.clj`, `evaluator.clj`) to verify all 10 neutral cases against `../oracle/golden.json` after confirming stored-run reproduction (`../oracle/reference.json`).
