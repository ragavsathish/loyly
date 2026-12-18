# Plugin: `docs-site` — Greenfield Spec-Driven Documentation Site

Optional plugin that generates Löyly's clean, greenfield, seven-page
documentation site directly from repository truth — zero legacy pages, zero
hand-copied statistics.

## Pages Emitted

- `index.html` — Philosophy & Overview (interactive Living Organism biological animation of Germline DNA, Weismann Fence, Disposable Cell, Organism Organs, Innate Immunity, Bayesian Brain & OCI 1.1 Fossil Record, plus Biological Vocabulary, cold-sauna premise, Core vs. Plugins map, and reading paths)
- `cycles.html` — Oracle Cycles (generation replay scrubber, stability heatmap, evidence inspector, side-by-side diff)
- `adopt.html` — Adopt À La Carte (60-second lean daily loop, decision tree, modules)
- `architecture.html` — Architecture (System Context, switchable C4 Container plates, lifecycle)
- `plugins.html` — Core & Plugins (core layers + manifest-derived optional extensions)
- `method.html` — Method & Guides (discovery pipeline + standalone editorial essays)
- `from-prototype.html` — From Prototype: The Prototype as the Oracle (rendered live from `docs/wow/from-prototype.md`)

## Usage

```sh
# 1. Validate UX affordance contract & canonical DTCG 2025.10 brand tokens
bin/loyly-clj affordances check plugins/docs-site/docs/affordances.yaml

# 2. Run the 15-scenario publication gate (includes prototype oracle 10/10 check)
bb plugins/docs-site/impl/gate.clj --repo .

# 3. Verify Level 2 Pure-Ash ETS Design Compiler purity & Allium 3 parity (from OCI-extracted /design-compiler/ash)
bb plugins/docs-site/design-compiler/check-purity.bb --ash-dir /path/to/extracted-oci/design-compiler/ash

# 4. Run the read-only prototype oracle verifier standalone
bb plugins/docs-site/oracle/driver.clj --repo . --verify

# 5. Build the clean static site bundle
bb plugins/docs-site/impl/generate.clj --repo . --out /tmp/loyly-site
```
