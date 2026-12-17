# Slice: Spec-Driven Documentation Site (Greenfield Multi-Page)

status: ready-for-development

## Goal

The published documentation site is a clean, greenfield, multi-page editorial
publication generated directly from the repository's own truth — never a
crowded status dashboard and never carrying stale legacy pages forward. A
reader lands on a calm overview of Löyly's core idea and navigates cleanly
across focused pages for Adopt À La Carte, Architecture, Core & Plugins, and
Method & Guides.

## References

- Original request: `../raw/2026-12-16-gh-pages-request.md`
- Greenfield redo request: `../raw/2026-12-17-greenfield-redo.md`
- Way of working (no plan entry, no code; nothing invented; firewall):
  `../../../docs/wow/way-of-working.md`
- System invariants (INV-1 source traceability): `../../../docs/wow/invariants.md`
- Sauna domain baseline (untouched): `../../../docs/wiki/index.md`
- Adoption model: `../../../docs/wow/adopt.md`
- Architecture model: `../../../docs/wow/architecture.md`
- Pruned branches and verification trail: `decisions.md`

## Scope

**In:**

- Clean greenfield five-page static documentation site:
  1. `index.html` — Overview (the story, core premise, visual boundary, four reading paths)
  2. `adopt.html` — Adopt À La Carte (60-second lean daily loop, decision tree, standalone modules)
  3. `architecture.html` — Architecture (System Context, switchable Container plates, clean-room lifecycle)
  4. `plugins.html` — Core & Plugins (core layers table + live manifest-derived optional extensions)
  5. `method.html` — Method & Guides (layer funnel, qualitative discovery pipeline, standalone editorial essays)
- Light-first Nordic editorial palette encoded strictly in Design Tokens Format
  Module 2025.10 (`tokens.json`, `tokensOnly: true`), matching the typography
  and calm colour grammar of the standalone editorial guides, with an opt-in
  dark palette toggle.
- Machine-readable UX affordance contract (`affordances.yaml`) validated by the
  affordance conformance checker.
- Executable ten-scenario behaviour specification (`spec.feature`,
  `@docs-site-001`..`@docs-site-010`) verifying contract validity, multi-page
  navigation, zero-invented plugin catalog, repo-derived scenario counts,
  diagram and guide publication, zero legacy clutter, link integrity,
  token-only theming, deterministic SHA-256 build provenance, and fail-loud
  error handling on missing sources.

**Out:**

- Carrying forward prior legacy event-model, evaluation, or grading playback
  pages (`spec-v2.html`, `eval/`, `replay/` — pruned per D5).
- Review-status dashboards, pull-request checklists, or commit-hash telemetry
  cluttering the hero.
- Extending the core specification suite or altering the pinned validation
  baseline (D1).

## Acceptance

1. `affordances.yaml` and `tokens.json` pass the affordance validator with zero
   errors.
2. Every scenario in `spec.feature` (`@docs-site-001`..`@docs-site-010`) passes
   in the executable publication gate against a fresh generated bundle.
3. The verification trail is recorded in `decisions.md`.
