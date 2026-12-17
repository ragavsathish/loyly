# Track Notes — `plugins/docs-site/impl/`

Cites: [`../docs/plan.md`](../docs/plan.md), [`../docs/decisions.md`](../docs/decisions.md),
[`../docs/affordances.yaml`](../docs/affordances.yaml), [`../docs/tokens.json`](../docs/tokens.json),
[`../docs/spec.feature`](../docs/spec.feature).

## Runtime & Tool Choices

Tool and language choices live here (never in `../docs/`):

- **Runtime:** Babashka (`bb`) — zero extra dependencies beyond Core Löyly's own CLI runtime.
- **Specification Gate (`gate.clj`):** Executable Babashka verifier enforcing all ten Gherkin scenarios
  (`@docs-site-001`..`@docs-site-010`), including shelling out to `bin/loyly-clj affordances check`
  for contract and DTCG 2025.10 token validation (`@docs-site-001`), inspecting emitted HTML/CSS/JSON,
  checking two-way archive navigation, verifying byte-for-byte determinism via SHA-256 digests, and
  testing fail-loud behaviour on an incomplete repository copy.
- **Deterministic Generator (`generate.clj`):** Pure Babashka generator reading:
  - `plugins/*/plugin.json` (`loyly.plugin.v1` manifests — never hardcoded),
  - `harness/spec.feature` (exact `Scenario:` / `Scenario Outline:` count & `@tag` inventory),
  - `docs/wow/diagrams/*.{jpg,png,svg}` & `docs/*.html` (copied and linked verbatim),
  - `plugins/docs-site/docs/tokens.json` (generates all CSS custom property colours strictly from
    DTCG 2025.10 tokens, `tokensOnly: true`),
  - `plugins/docs-site/docs/affordances.yaml` (emits declared `data-tool` names & screen links),
  - `git rev-parse --short HEAD` (source revision provenance), and
  - optional `--archive-dir <gh-pages-checkout>` (preserves legacy `index.html` at `spec-v2.html`
    with an injected `Overview & Plugins` return link, plus `eval/`, `replay/`, and `.nojekyll`).
  Emits a static bundle plus deterministic `build-manifest.json` (sorted keys, SHA-256 per file,
  zero wall-clock timestamps).

## Commands

```sh
# 1. Validate UX affordance contract & DTCG 2025.10 tokens
bin/loyly-clj affordances check plugins/docs-site/docs/affordances.yaml

# 2. Run the full 10-scenario specification gate
bb plugins/docs-site/impl/gate.clj --repo . [--archive-dir /path/to/gh-pages]

# 3. Generate the static bundle
bb plugins/docs-site/impl/generate.clj --repo . --out /tmp/loyly-site [--archive-dir /path/to/gh-pages]
```
