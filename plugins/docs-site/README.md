# Plugin: `docs-site` — Spec-Driven Documentation Site (GitHub Pages)

Optional plugin that treats Löyly's published documentation site (`gh-pages`) as a
**spec-driven, deterministic build product** rather than hand-maintained HTML.

## Layout

| Path | Role |
| --- | --- |
| `raw/2026-12-16-gh-pages-request.md` | Immutable verbatim operator request & ratified choices (INV-1) |
| `docs/plan.md`, `docs/decisions.md` | Stack-free slice plan and numbered pruned branches (`D1–D4`) |
| `docs/tokens.json`, `docs/affordances.yaml` | DTCG 2025.10 colour tokens (`tokensOnly: true`) and UX affordance contract |
| `docs/spec.feature` | 10 executable Gherkin scenarios (`@docs-site-001`..`@docs-site-010`) |
| `impl/README.md` | Track notes naming runtime choices (Babashka) |
| `impl/gate.clj` | Executable 10-scenario publication gate (including `bin/loyly-clj affordances check`) |
| `impl/generate.clj` | Deterministic repo-derived static site generator + `build-manifest.json` |

## Usage

```sh
# Validate UX contract & DTCG tokens
bin/loyly-clj affordances check plugins/docs-site/docs/affordances.yaml

# Run the 10-scenario specification gate
bb plugins/docs-site/impl/gate.clj --repo .

# Build a static bundle preserving an existing gh-pages checkout
bb plugins/docs-site/impl/generate.clj --repo . --archive-dir /path/to/gh-pages --out /tmp/loyly-pages
```
