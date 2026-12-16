# Slice: Spec-Driven Documentation Site

status: ready-for-development

## Goal

The published documentation site is a build product of the repository's own
specification, never a hand-maintained page that drifts from what the repository
actually holds. A reviewer, adopter, or auditor landing on the site sees an
overview hub derived directly from the repository's manifests, executable
scenarios, architecture diagram plates, and standalone guides — while every
previously published event-model board, evaluation report, and grading playback
remains preserved and reachable with two-way navigation and zero broken links.

## References

- Verbatim request and ratified scope: `../raw/2026-12-16-gh-pages-request.md`
- Way of working (no plan entry, no code; nothing invented; firewall):
  `../../../docs/wow/way-of-working.md`
- System invariants (INV-1 source traceability): `../../../docs/wow/invariants.md`
- Sauna domain baseline (untouched): `../../../docs/wiki/index.md`
- Adoption model and standalone layers: `../../../docs/wow/adopt.md`
- Architecture model and diagram plates: `../../../docs/wow/architecture.md`
- Pruned branches and verification trail: `decisions.md`

## Scope

**In:**

- Machine-readable UX affordance contract (`affordances.yaml`) and Design Tokens
  Format Module 2025.10 palette (`tokens.json`, `tokensOnly: true`) validated by
  the affordance conformance checker.
- Executable behaviour specification (`spec.feature`, ten scenarios) covering
  zero-invented-facts derivation, diagram and guide publication, archive
  preservation, link integrity, token-only theming, accessibility affordances,
  deterministic builds, and fail-loud error handling on missing required sources.
- A data-driven site generator that derives:
  - the full optional extension catalog from every plugin manifest in the
    repository,
  - the executable scenario count and tag inventory directly from the core
    specification suite,
  - the architecture and adoption diagram plates and standalone editorial guides
    directly from the documentation tree,
  - the source revision fingerprint from repository history, and
  - a build provenance manifest recording deterministic content digests for
    every emitted file.
- Preservation of previously published archives (legacy event-model board moved
  to an archive route with a return link to the overview hub, plus evaluation
  and playback directories untouched).

**Out:**

- Extending the core specification suite or altering the pinned validation
  baseline (see `decisions.md` D1).
- Continuous deployment automation workflows (deferred until the static bundle
  and specification gate are accepted).
- Live interactive backend services or runtime search indices (the published
  site is purely static and self-contained).

## Acceptance

1. `affordances.yaml` and `tokens.json` pass the affordance validator with zero
   errors.
2. Every scenario in `spec.feature` (`@docs-site-001` through `@docs-site-010`)
   passes in the independent publication gate against a fresh generated bundle.
3. The verification trail is recorded in `decisions.md`.

## Tickets

- **Ticket 01 — Contract & Tokens:** Author `affordances.yaml`, `tokens.json`,
  and `spec.feature`; verify contract validity before writing generator code.
- **Ticket 02 — Publication Gate:** Implement the executable specification gate
  and observe it fail before the generator exists.
- **Ticket 03 — Deterministic Site Generator:** Implement the repo-derived site
  generator, pass all ten scenarios, and produce a verified static bundle with
  archive preservation.
