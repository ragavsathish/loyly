# Plugin: `docs-site` — Greenfield Spec-Driven Documentation Site

Optional plugin that generates Löyly's clean, greenfield, five-page
documentation site directly from repository truth — zero legacy pages, zero
hand-copied statistics.

## Pages Emitted

- `index.html` — Overview (story, premise, Core vs. Plugins map, reading paths)
- `adopt.html` — Adopt À La Carte (60-second lean daily loop, decision tree, modules)
- `architecture.html` — Architecture (System Context, switchable C4 Container plates, lifecycle)
- `plugins.html` — Core & Plugins (core layers + manifest-derived optional extensions)
- `method.html` — Method & Guides (discovery pipeline + standalone editorial essays)

## Usage

```sh
# 1. Validate UX affordance contract & DTCG 2025.10 tokens
bin/loyly-clj affordances check plugins/docs-site/docs/affordances.yaml

# 2. Run the 10-scenario publication gate
bb plugins/docs-site/impl/gate.clj --repo .

# 3. Build the clean static site bundle
bb plugins/docs-site/impl/generate.clj --repo . --out /tmp/loyly-site
```
