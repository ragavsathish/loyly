Feature: Spec-driven documentation site generated from repository truth
  As a reviewer, adopter, or auditor of Löyly
  I want the published documentation site to be generated directly from
  the repository's manifests, specifications, diagrams, guides, and preserved archives
  So that the site never drifts from what the repository actually holds.

  # Traceability:
  # - ../raw/2026-12-16-gh-pages-request.md
  # - plan.md
  # - decisions.md
  # - affordances.yaml & tokens.json

  @docs-site-001
  Scenario: UX affordance contract and DTCG design tokens pass conformance validation
    Given the documentation site affordance contract and design tokens file
    When the affordance conformance validator checks the contract
    Then validation succeeds with zero errors
    And all declared screens are reachable from the root overview screen

  @docs-site-002
  Scenario: Optional extension catalog is derived strictly from plugin manifests
    Given the repository contains plugin manifests declaring id, display name, summary, owned paths, and spec tags
    When the documentation site is generated into a fresh output directory
    Then the overview page renders a catalog entry for every plugin manifest in the repository
    And every rendered plugin entry matches its manifest summary and owned paths without invented entries

  @docs-site-003
  Scenario: Core executable scenario count and source revision are derived from repository truth
    Given the repository contains the core specification suite and a git revision
    When the documentation site is generated into a fresh output directory
    Then the overview page displays the exact scenario count parsed from the core specification suite
    And the build provenance manifest records the exact scenario count and repository revision

  @docs-site-004
  Scenario: Architecture diagram plates and standalone guides are copied and linked
    Given the repository contains architecture diagram plates and standalone editorial guides
    When the documentation site is generated into a fresh output directory
    Then every diagram plate is copied into the output diagrams directory and referenced by the overview
    And every standalone guide is copied into the output guides directory and linked from the overview

  @docs-site-005
  Scenario: Preserved historical archives keep two-way navigation with the overview hub
    Given an archive directory containing the legacy event-model landing page, evaluation reports, and grading playbacks
    When the documentation site is generated with archive preservation enabled
    Then the legacy landing page is preserved at spec-v2.html with a navigation link back to index.html
    And every evaluation report, grading playback, and static-publishing marker is preserved intact

  @docs-site-006
  Scenario: Every local link and media source in the published bundle resolves cleanly
    Given a generated documentation site bundle with preserved archives
    When the publication gate inspects every local href and src across all HTML pages
    Then zero broken local links or missing assets are reported

  @docs-site-007
  Scenario: Generated theme stylesheet uses only design tokens declared in tokens.json
    Given the DTCG design tokens file declares all light and dark theme colours
    When the documentation site is generated
    Then every colour literal in the overview stylesheet matches a hex colour declared in tokens.json

  @docs-site-008
  Scenario: Generated overview satisfies UX affordance and accessibility roles
    Given the affordance contract declares filterCatalog, switchArchitectureView, inspectDiagram, and toggleTheme
    When the publication gate inspects the generated overview HTML
    Then every declared tool name appears via data-tool on its interactive control
    And the page exposes navigation landmarks, tablist/tab roles, pressed states, and a modal dialog for diagram inspection

  @docs-site-009
  Scenario: Documentation site generation is deterministic and idempotent
    Given identical repository and archive inputs
    When the documentation site is generated twice into separate output directories
    Then both output bundles have identical build provenance manifests and SHA-256 digests for every emitted file

  @docs-site-010
  Scenario: Missing required repository source fails loudly with no partial landing page
    Given a repository copy missing the core specification suite or a required diagram plate
    When the site generator runs against that incomplete repository
    Then generation exits non-zero with a diagnostic naming the missing source
    And no partial index.html is written to the output directory
