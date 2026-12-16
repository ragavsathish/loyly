# Decisions — Spec-Driven Documentation Site

Each decision records a branch chosen and the alternative pruned, grounded in
`../raw/2026-12-16-gh-pages-request.md` and `plan.md`.

## D1 — Standalone Optional Plugin on a Dedicated Branch

- **Decision:** House the documentation site specification, UX contract, design
  tokens, gate, and generator inside an optional plugin on a dedicated branch.
- **Pruned branch:** Adding site scenarios directly into the core specification
  suite or committing onto the active review branch.
- **Why:** Keeps the core specification baseline and external tool-validation
  pin completely untouched while still holding the published site to full
  spec-first, gate-verified discipline.

## D2 — Repo-Derived Publication Facts (Zero Invented Copy)

- **Decision:** Derive the extension catalog, scenario count, diagram plate
  inventory, standalone guide list, and source revision directly from repository
  files during generation; fail loudly with no partial output if any required
  source is missing.
- **Pruned branch:** Hand-authoring a static landing page with manually copied
  counts and plugin summaries.
- **Why:** A hand-copied landing page immediately drifts from the repository —
  repeating the exact multi-representation drift incident Löyly exists to make
  impossible (INV-1).

## D3 — Overview Hub Alongside Preserved Historical Archives

- **Decision:** Publish the repo-derived overview hub at `/` (`index.html`),
  archive the prior event-model landing page at `/spec-v2.html` with a return
  link to `/`, and preserve existing evaluation and grading playback directories
  verbatim.
- **Pruned branches:** (a) Retiring the historical event-model and playback
  pages; (b) keeping the prior event-model page as `/` and burying the current
  core-versus-extensions overview underneath it.
- **Why:** Reviewers and adopters immediately see the current architecture and
  extension boundary at `/`, while auditors and existing external citations to
  evaluation reports, playbacks, and the event model never break.

## D4 — Token-Only Theme Derived from DTCG 2025.10 (`tokens.json`)

- **Decision:** Express every surface, ink, border, accent, and badge colour in
  a Design Tokens Format Module 2025.10 file (`tokens.json`) covering both light
  and dark modes, and generate the site's theme custom properties exclusively
  from those tokens (`tokensOnly: true`).
- **Pruned branch:** Inlining ad-hoc colour hex literals directly in stylesheet
  templates.
- **Why:** Keeps visual identity inspectable, machine-validated by the
  affordance contract checker, and consistent with Löyly's three-layer UX
  contract model.
