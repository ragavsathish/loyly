# Decisions — Spec-Driven Documentation Site

Each decision records a branch chosen and the alternative pruned, grounded in
`../raw/2026-12-16-gh-pages-request.md`, `../raw/2026-12-17-greenfield-redo.md`,
and `plan.md`.

## D1 — Standalone Optional Plugin on a Dedicated Branch

- **Decision:** House the documentation site specification, UX contract, design
  tokens, gate, and generator inside an optional plugin on a dedicated branch.
- **Pruned branch:** Modifying the core specification suite or active review
  branch.
- **Why:** Keeps the core specification baseline and external tool-validation
  pin untouched while holding the published site to full spec-first discipline.

## D2 — Repo-Derived Publication Facts (Zero Invented Copy)

- **Decision:** Derive the extension catalog, executable scenario count,
  diagram plates, standalone guides, and build provenance directly from
  repository files during generation; fail loudly with no partial output if any
  required source is missing.
- **Pruned branch:** Hand-authored static pages with copied counts and plugin
  summaries.
- **Why:** Prevents multi-representation drift between the repository and its
  published site (INV-1).

## D3 — Superseded by D5 (Legacy Archive Preservation Pruned)

- **Superseded:** Carrying prior event-model, evaluation, and playback pages
  forward created navigation clutter and mixed incompatible layouts. Replaced
  by D5 per `../raw/2026-12-17-greenfield-redo.md`.

## D4 — Light-First Editorial Theme from DTCG 2025.10 (`tokens.json`)

- **Decision:** Use a light-first Nordic paper/slate palette matching the
  standalone editorial essays, expressed strictly in DTCG 2025.10
  (`tokens.json`, `tokensOnly: true`), with an opt-in dark palette toggle.
- **Pruned branch:** Auto-dark dense developer-dashboard styling that clashed
  with light diagram plates.
- **Why:** Gives calm, legible prose and lets architecture plates sit naturally
  on pure paper surfaces without visual jars.

## D5 — Greenfield Multi-Page Documentation Site (Zero Legacy Pages)

- **Decision:** Publish five focused pages (`index.html`, `adopt.html`,
  `architecture.html`, `plugins.html`, `method.html`) plus `diagrams/` and
  `guides/` on a clean greenfield branch with zero legacy `spec-v2.html`,
  `eval/`, or `replay/` files.
- **Pruned branch:** Single-page mega-scroll hub mixing PR status scorecards
  with legacy event-model and replay archives.
- **Why:** Each audience (new reader, adopter, architect, plugin evaluator) gets
  a calm, dedicated page with clear hierarchy and generous whitespace.

## D6 — Native Interactive Oracle Cycle Replay UX (`cycles.html`) Over Static Report Dumps

- **Decision:** Derive an interactive generation explorer (`cycles.html` +
  `data/cycles.json`) directly from every filed cycle record (`scores.json` and
  `oci.json`), offering a Play/Pause generation scrubber, delta-vs-previous
  breakdown, expandable item grader evidence, an item-by-generation stability
  heatmap, and a side-by-side generation diff.
- **Pruned branch:** Embedding raw iframe dumps of per-cycle reports with
  incompatible themes and no cross-generation comparison.
- **Why:** The core value of disposable clean-room regeneration is comparing
  generations side by side — seeing which requirements carried across every
  rebuild, which tripped once, and why — in the same calm editorial grammar as
  the rest of the site.

## D7 — Dogfood Prototype-as-Oracle on `docs-site` & Render `from-prototype.html` Directly From Markdown

- **Decision:** Keep a read-only neutral oracle (`oracle/cases.json`,
  `oracle/reference.json`, `oracle/golden.json`, `oracle/driver.clj`) checked
  against stored runs before judging the rebuild, record findings in
  `raw/run/oracle-docs-site.md` + `raw/SHA256SUMS`, and render
  `from-prototype.html` directly from `docs/wow/from-prototype.md`.
- **Pruned branch:** Hardcoding a second HTML copy of `from-prototype.md` or
  skipping stored-run oracle verification.
- **Why:** Practises `docs/wow/from-prototype.md` on Löyly's own site and
  prevents drift between `docs/wow/from-prototype.md` and the published web
  chapter.

## D8 — Single Canonical Brand `tokens.json` (`docs/plan/tokens.json`)

- **Decision:** Retire the plugin-local slate-teal `tokens.json` and bind the
  documentation site, all nine architecture diagrams, and both sauna slices
  (`01-booking-core`, `02-slot-lifecycle`) to one canonical Figma-importable
  DTCG 2025.10 brand file (`docs/plan/tokens.json` — warm Finnish sauna timber
  `#190F0A`, birch paper `#F7F0EB`/`#FFFDFB`, kiuas ember `#C94C18`, spruce
  `#1F6B46`, OKLCH sources, dark sauna-timber mode, radii, spacing, and
  typography). Publish `tokens.json` directly in the emitted site bundle.
- **Pruned branch:** Maintaining a separate slate-teal theme for `docs-site`
  while the product slices used warm sauna timber and ember.
- **Why:** Eliminates multi-representation brand drift (INV-1) so app, docs
  site, Figma variables, and every diagram share one authoritative brand.

## D9 — Living Organism Biological Philosophy as the Home Page (`index.html`)

- **Decision:** Lead the entire site at `/` (`index.html`, labeled **Philosophy**
  in the primary navigation) with Löyly's interactive biological organism canvas
  from `docs/wow/architecture.md` §1 (3D Germline DNA + RNA Polymerase, reactive
  elastic Weismann Fence with shatter physics, 4-phase Apoptosis & spring
  mitosis, enduring Organism Organs & Innate Immunity scan beams, luminous
  Allure 3 nerve comets, live Bayesian Brain posterior curve, shifting OCI 1.1
  Fossil Record strata, and One-Way Spec Evolution), followed by the biological
  vocabulary, the cold-sauna premise, Core vs. Plugins, and reading paths —
  retiring a separate duplicate `philosophy.html` page (per
  `../raw/2026-12-17-philosophy-home.md`).
- **Pruned branch:** Hiding the living-organism animation on a secondary tab
  behind a static prose-only landing page.
- **Why:** Visitors immediately experience Löyly's core premise — *DNA endures
  while cells turn over* — in the first three seconds upon landing on `/`.

## Verification Trail (Greenfield v5 — Unified Brand Tokens & Living Organism Home)

- **Contract & DTCG tokens:** `bin/loyly-clj affordances check` passed
  (`ok: true`, `7` actions, `7` reachable screens, `0` errors) against the
  single canonical `docs/plan/tokens.json` (warm Finnish sauna timber, birch
  paper, kiuas ember, spruce, `Archivo` / `Source Serif 4` / `IBM Plex Mono`).
- **Prototype oracle (§§1–3):** `oracle/driver.clj --reproduce-stored`
  confirmed `10/10` stored-run reproduction against `oracle/reference.json`
  before rebuilding; findings recorded in `raw/run/oracle-docs-site.md` +
  `raw/SHA256SUMS`; post-rebuild `oracle/driver.clj --verify` passed
  **`10/10` identical** against `oracle/golden.json`.
- **Publication gate:** **`13/13` scenarios** (`@docs-site-001`..`@docs-site-013`)
  passed (`7` greenfield pages with Living Organism philosophy on `index.html` +
  `data/cycles.json` + `tokens.json`, `0` legacy files, `10` generations /
  `206` verdicts derived verbatim from `harness/cycles/`, `9/9` plugin manifests
  including `design-compiler`, `54` core + `75` legacy oracle scenarios, `9`
  brand-tokenized diagrams, `3` essays, `from-prototype.html` rendered live from
  `docs/wow/from-prototype.md`, `0` broken local links, `29` brand CSS colours,
  `3` brand fonts & `4` SVGs strictly from `docs/plan/tokens.json` with `0`
  `hsl()`, and `23` byte-identical emitted files across two runs).
