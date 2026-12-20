Feature: Greenfield spec-driven multi-page documentation site
  As a reader, adopter, or architect of Löyly
  I want a clean, calm, multi-page documentation site generated strictly from
  the repository's current manifests, specifications, diagrams, and guides
  So that the published site reflects what Löyly is today without legacy clutter.

  # Traceability:
  # - ../raw/2026-12-16-gh-pages-request.md
  # - ../raw/2026-12-17-greenfield-redo.md
  # - ../raw/2026-12-17-cycle-replay-ux.md
  # - ../raw/2026-12-17-philosophy-biology.md
  # - ../raw/2026-12-17-philosophy-home.md
  # - ../raw/2026-12-17-brand-responsive-nav.md
  # - plan.md, decisions.md, affordances.yaml, allium/docs-site.allium, ../../../docs/plan/tokens.json

  @docs-site-001
  Scenario: UX affordance contract and DTCG design tokens pass conformance validation
    Given the documentation site affordance contract and design tokens file
    When the affordance conformance validator checks the contract
    Then validation succeeds with zero errors
    And all seven screens are reachable from the overview screen

  @docs-site-002
  Scenario: Greenfield multi-page structure emits seven focused pages with zero legacy files
    Given the repository tree
    When the documentation site is generated into a fresh output directory
    Then the bundle contains index.html, cycles.html, adopt.html, architecture.html, plugins.html, method.html, from-prototype.html, data/cycles.json, tokens.json, and .nojekyll
    And no legacy spec-v2.html, eval/, or replay/ files exist in the bundle

  @docs-site-003
  Scenario: Optional extension catalog is derived strictly from plugin manifests
    Given the repository contains plugin manifests declaring id, display name, summary, and owned paths
    When the documentation site is generated into a fresh output directory
    Then plugins.html renders every plugin manifest declared in the repository with zero invented entries

  @docs-site-004
  Scenario: Core executable scenario counts and source revision are derived from repository truth
    Given the repository specification suites and git revision
    When the documentation site is generated into a fresh output directory
    Then plugins.html and build-manifest.json record the exact core and legacy oracle scenario counts and git revision

  @docs-site-005
  Scenario: Architecture diagram plates and standalone guides are copied and linked across pages
    Given the repository diagram plates and standalone editorial guides
    When the documentation site is generated into a fresh output directory
    Then every diagram plate is copied into diagrams/ and referenced by the site pages
    And every standalone guide is copied into guides/ and linked from method.html

  @docs-site-006
  Scenario: Every local link and media source across all pages resolves cleanly
    Given a generated greenfield documentation site bundle
    When the publication gate inspects every local href and src across all emitted HTML pages
    Then zero broken local links or missing assets are reported

  @docs-site-007
  Scenario: Shared stylesheet uses only design tokens declared in tokens.json (light-first)
    Given the DTCG design tokens file declares all light and dark theme colours
    When the documentation site is generated
    Then every colour literal in the shared stylesheet matches a hex colour declared in tokens.json
    And light mode is the default presentation without forcing dark mode automatically

  @docs-site-008
  Scenario: Pages expose declared WebMCP data-tool bindings and ARIA landmarks
    Given the affordance contract declares explorePhilosophy, replayCycle, compareCycles, filterPlugins, switchArchitecturePlate, inspectDiagram, and toggleTheme
    When the publication gate inspects the emitted pages
    Then each declared tool name appears via data-tool on its target screen with required ARIA roles

  @docs-site-009
  Scenario: Documentation site generation is deterministic and idempotent
    Given identical repository inputs
    When the documentation site is generated twice into separate output directories
    Then both output bundles have identical build-manifest.json and SHA-256 digests for every emitted file

  @docs-site-010
  Scenario: Missing required repository source fails loudly with no partial landing page
    Given a repository copy missing a required specification file or diagram plate
    When the site generator runs against that incomplete repository
    Then generation exits non-zero naming the missing source
    And no partial index.html is written to the output directory

  @docs-site-011
  Scenario: Oracle cycle replay derives every filed generation, verdict, and evidence string from repository records
    Given the repository contains filed cycle scores and OCI provenance records across multiple generations
    When the documentation site is generated into a fresh output directory
    Then data/cycles.json and cycles.html contain every filed generation with exact pass and fail counts matching the repository records
    And cycles.html renders the cross-generation stability matrix, replay controls, and side-by-side comparison controls

  @docs-site-012
  Scenario: From-prototype chapter is rendered directly from docs/wow/from-prototype.md and passes the prototype oracle
    Given docs/wow/from-prototype.md and the recorded prototype oracle goldens
    When the documentation site is generated into a fresh output directory
    Then from-prototype.html renders all six sections and Appendices A and B and is linked from method.html and adopt.html
    And the lane-agnostic prototype oracle verifier reports 10/10 cases identical against oracle/golden.json

  @docs-site-013
  Scenario: Home page animates the living-organism biological philosophy using brand tokens only
    Given docs/wow/architecture.md and docs/plan/tokens.json
    When the documentation site is generated into a fresh output directory
    Then index.html renders the interactive biological canvas with all five stages (DNA, Fence, Cell, Senses, Brain & Fossil Record), data-tool="explorePhilosophy", cell regeneration, mutation-bounce & one-way evolution controls, and prefers-reduced-motion support

  @docs-site-014
  Scenario: Primary navigation follows narrative order and Adopt, Architecture, and Method pages satisfy their per-page contracts
    Given the documentation site specification and repository sources
    When the documentation site is generated into a fresh output directory
    Then every emitted page renders the primary navigation links in exact order: Philosophy, Adopt, Architecture, Cycles, Plugins, Method
    And adopt.html renders the 60-second lean daily loop, the from-prototype.html callout, the adopt-decision-tree.svg plate, and all six standalone modules in a .vocab-table
    And architecture.html renders the Four-Tier HCD & Design Compiler plate, c4-context.svg, three switchable ARIA tablist Container plates (Overview Map, Container Graph, Schema Bus), and the five-stage dynamic clean-room flow
    And method.html links all three standalone editorial essays under guides/, links from-prototype.html, renders the Qualitative Discovery Pipeline portrait plate, and links the docs/wow/ repository reference documents

  @docs-site-015
  Scenario: Mobile and tablet layouts, eager pannable diagram plates, dark-mode surface parity, and tokenized favicon hold across all pages
    Given the canonical brand tokens and responsive mobile (<=760px) and tablet (761px-980px) rules
    When the documentation site is generated into a fresh output directory
    Then assets/site.css declares the 2-row sticky mobile header, 2x2 organism action pad, 700px pannable organism canvas, 660px landscape and full-width .portrait-img diagram plates with .plate-hint, 1080px pannable .lightbox-stage with non-wrapping Close (Esc), stacked .vocab-table mobile cards, tablet compaction rules, and .bio-stage bound to var(--surface)
    And every emitted page declares a tokenized inline SVG favicon, renders eager-loaded diagram images with zero loading="lazy" attributes, and contains zero empty src="" attributes

  @docs-site-016
  Scenario: Optional multi-cycle evidence report bundle attaches cleanly to cycles.html while omitting scratch agent files and standalone broken links
    Given the documentation site generator and a multi-cycle Allure 3 report directory containing web views, static artifacts, and an internal agent scratch directory
    When the site is generated both without and with the optional report directory input
    Then the bundled build copies the static report views and artifacts/ into allure/, excludes agent/, and renders four resolving launch links on cycles.html
    And the standalone build without the optional report directory omits the launch links and retains zero broken local links

