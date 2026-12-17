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

## Verification Trail (Greenfield v2)

- **Contract & DTCG tokens:** `bin/loyly-clj affordances check` passed
  (`ok: true`, `4` actions, `5` reachable screens, `0` errors).
- **Publication gate:** `10/10` scenarios (`@docs-site-001`..`@docs-site-010`)
  passed (`5` greenfield pages, `0` legacy files, `8/8` plugin manifests, `54`
  core + `75` legacy oracle scenarios, `8` diagrams, `3` essays, `0` broken
  local links, `24` light-first DTCG token colours, `18` byte-identical emitted
  files across two runs, fail-loud on missing required sources).
