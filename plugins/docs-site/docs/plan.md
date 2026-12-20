# Slice: Spec-Driven Documentation Site (Greenfield Multi-Page)

status: ready-for-development

## Goal

The published documentation site is a clean, greenfield, seven-page editorial
publication generated strictly from the repository's own truth — never a crowded
status dashboard and never carrying stale legacy pages forward. A reader lands
on `/` (**Philosophy**), experiences Löyly's living-organism premise directly
through an interactive biological canvas, and progresses naturally across
**Adopt**, **Architecture**, **Cycles**, **Plugins**, **Method**, and the
linked **From Prototype** chapter on desktop, tablet, and mobile viewports.

## References

- Original request: `../raw/2026-12-16-gh-pages-request.md`
- Greenfield redo request: `../raw/2026-12-17-greenfield-redo.md`
- Cycle replay & cross-generation UX request: `../raw/2026-12-17-cycle-replay-ux.md`
- Biological philosophy animation request: `../raw/2026-12-17-philosophy-biology.md`
- Philosophy as home page request: `../raw/2026-12-17-philosophy-home.md`
- Brand tokens, responsive layout, primary nav & Ash cycle request:
  `../raw/2026-12-17-brand-responsive-nav.md`
- GitHub Pages Allure 3 bundling & static redirect artifacts request:
  `../raw/2026-12-20-allure-gh-pages.md`
- Prototype oracle findings: `../raw/run/oracle-docs-site.md` (pinned in `../raw/SHA256SUMS`)
- Canonical brand design tokens (DTCG 2025.10): `../../../docs/plan/tokens.json`
- Way of working (no plan entry, no code; nothing invented; firewall):
  `../../../docs/wow/way-of-working.md`
- System invariants (INV-1 source traceability): `../../../docs/wow/invariants.md`
- Sauna domain baseline (untouched): `../../../docs/wiki/index.md`
- Adoption model: `../../../docs/wow/adopt.md`
- Architecture model (§1 Living Organism, C4 views, schema bus):
  `../../../docs/wow/architecture.md`
- Prototype-as-oracle chapter: `../../../docs/wow/from-prototype.md`
- Level 1 Allium 3 behavioural model: `allium/docs-site.allium`
- UX affordance contract: `affordances.yaml`
- Executable behaviour specification (`@docs-site-001`..`@docs-site-016`): `spec.feature`
- Pruned branches and verification trail: `decisions.md`

---

## Navigation & Site Topology

Every emitted page shares a sticky top bar, a single primary navigation bar in
exact narrative reading order, right-aligned utility controls, a footer with
direct provenance links, and a shared fullscreen diagram lightbox.

### Exact Primary Navigation Order (6 Items)

| Order | Nav Label | Path | Screen Role |
|---|---|---|---|
| 1 | `Philosophy` | `/` (`index.html`) | Living-organism philosophy home page & site entry |
| 2 | `Adopt` | `/adopt.html` | Practical à la carte adoption & decision tree |
| 3 | `Architecture` | `/architecture.html` | Four-tier HCD, C4 context/containers & 5-stage dynamic flow |
| 4 | `Cycles` | `/cycles.html` | Interactive cross-generation oracle replay & diff explorer |
| 5 | `Plugins` | `/plugins.html` | Core boundary & manifest-derived optional extensions catalog |
| 6 | `Method` | `/method.html` | Editorial essays, qualitative discovery pipeline & repo docs |

### Secondary Chapter & Shared Chrome

- **Secondary Chapter:** `From Prototype` (`/from-prototype.html`) — rendered
  directly from `docs/wow/from-prototype.md`, linked from `method.html`,
  `adopt.html`, and the site footer; keeps `Method` marked as active in the
  primary navigation bar and includes a breadcrumb back to `method.html`.
- **Header Right Controls:** External repository link (`GitHub ↗`) and opt-in
  theme toggle (`data-tool="toggleTheme"`, `Dark` / `Light`).
- **Footer Links:** `Adopt`, `Architecture`, `Oracle Cycles`, `From Prototype`,
  `Core & Plugins`, `Brand Tokens` (`tokens.json`), and `Provenance`
  (`build-manifest.json`).
- **Shared Diagram Lightbox:** Modal dialog (`role="dialog"`, `aria-modal="true"`,
  `aria-label="Diagram viewer"`) containing a top caption bar with a non-wrapping
  `Close (Esc)` button and a scrollable `.lightbox-stage` image container.
  Closing via button, scrim click, or `Escape` removes the `src` attribute from
  the lightbox image element so no empty `src=""` attribute is ever left in HTML.
- **Bundle Root Artifacts:** `index.html`, `adopt.html`, `architecture.html`,
  `cycles.html`, `plugins.html`, `method.html`, `from-prototype.html`,
  `data/cycles.json`, `tokens.json`, `build-manifest.json`, `assets/site.css`,
  `assets/site.js`, `diagrams/*`, `guides/*`, and `.nojekyll`.
- **Zero Legacy Clutter:** No `spec-v2.html`, `eval/`, or `replay/` files exist
  anywhere in the emitted bundle.

---

## Per-Page Specification (All 7 Pages)

### 1. `index.html` — Philosophy (Living Organism Home)

- **Hero:** Eyebrow (`Specification-First Engineering · The Living Organism`),
  `h1` (`Löyly`), and standfirst contrasting permanent Germline DNA against
  disposable cellular turnover.
- **Interactive Living Organism v2 Canvas (`data-tool="explorePhilosophy"`):**
  - Five biological stages corresponding to `docs/wow/architecture.md` §1:
    1. **Stage 01 · Germline DNA (`#zone-dna`):** 3D rotating double helix with
       z-depth base-pair beads, gliding RNA Polymerase transcription fork,
       pinned git SHA / spec revision label, and bottom-to-top upgrade wave.
    2. **Stage 02 · Weismann Barrier / Clean-Room Fence (`#zone-fence`):**
       Elastic dual-line barrier separating read-only DNA transcription from the
       sterile cell chamber; streaming mRNA transcription vesicles (with burst
       pool during cell rebirth); reactive elastic fence bowing, double
       shockwave rings, 7 rebounding shatter shards, and `REFUSED · EROFS / FENCE`
       callout on reverse-patch impact.
    3. **Stage 03 · Disposable Cell (`#zone-cell`):** Breathing organic cell
       membrane, inner cytoskeleton, orbiting organelles, apoptotic blebs, and
       an OCI fossil capsule launching into the fossil stack on cell shedding.
    4. **Stage 04 · Innate Immunity & Organism Organs (`#zone-senses`, `#zone-nerves`):**
       6 orbiting leukocytes with trailing wakes and 4 enduring sensory organs
       (`UX Affordances Organ`, `Blind Judge`, `Slot-Race / Clock`,
       `26 Physics Probes`) with pulsing scan beams that remain active across
       cellular turnover, firing luminous action-potential comets along 3 Allure
       3 axons into synaptic dock ripples on the Bayesian Brain.
    5. **Stage 05 · Bayesian Brain & OCI 1.1 Fossil Record (`#zone-brain`, `#zone-fossil`, `#zone-return`):**
       Live unimodal Bayesian posterior density sparkline, spec-gap (`g_i`) and
       build-noise (`delta_t`) bars, shifting OCI 1.1 fossil strata with seal
       flash, and one-way human spec-revision return arc back to Germline DNA.
  - **Interactive Controls:**
    - `Play Guided Tour` (`#bio-play`): steps sequentially across all 5 stages
      and triggers each stage's signature biology animation.
    - `Shed & Regenerate Cell` (`#bio-regen`): 4-phase lifecycle — (1) Apoptosis
      blebbing & fossil capsule launch, (2) OCI fossil seal + generation
      increment + mRNA transcription burst, (3) spring-overshoot stem-cell
      mitosis from untouched DNA, (4) synchronized immune handshake across all
      enduring organs.
    - `Test Reverse Patch` (`#bio-bounce`): launches a somatic reverse patch
      toward Germline DNA and deflects it off the elastic Weismann barrier with
      shatter shards while leaving `spec_revision` untouched.
    - `Evolve Spec (One-Way)` (`#bio-evolve`): sends a deliberate human spec
      revision along the one-way return arc, increments `spec_revision`,
      strictly lowers `g_i`, sweeps an upgrade wave up the helix, and triggers
      clean-room cell regeneration.
    - `1× Speed` / `0.5× Slow` toggle (`#bio-speed`) and `Pause` / `Resume`
      toggle (`#bio-pause`).
    - **Auto-Unpause:** Triggering guided tour, cell regeneration, reverse-patch
      test, or one-way evolution while paused automatically unpauses playback.
    - **Direct Stage Selection:** Clickable and keyboard-activatable SVG zones
      (`[data-zone-stage]`, `tabindex="0"`, `role="button"`) synchronized with
      stage filter pills (`All`, `01 · DNA`, `02 · Fence`, `03 · Cell`,
      `04 · Senses`, `05 · Brain`), explanatory caption panel, and live
      `role="status"` readout.
    - **Reduced Motion:** Honours `prefers-reduced-motion: reduce` by rendering
      a crisp static representative frame and disabling animated transitions.
- **Biological Vocabulary Table (`.vocab-table`):** Seven rows (`Organism`,
  `Germline DNA`, `Disposable Cell`, `Innate Immunity`, `Organism Organs`,
  `Nerve Signal Bus`, `Bayesian Brain`) mapping Layer, Role, Lifespan, and
  Location with `data-label` attributes for mobile stacked cards.
- **Premise & Funnel Section:** Two-column pairing of *The Real Incident Behind
  the Repo* (`Three representations, one cold sauna`) and *The Six-Layer Funnel*
  (`01 · Evidence` through `06 · Optional`) quoting repo-derived cycle count,
  latest score, core scenario count, and plugin count.
- **Core vs. Plugins Plate:** Eager-loaded diagram plate
  (`diagrams/core-vs-plugins-overview.jpg`) with `data-tool="inspectDiagram"`,
  mobile swipe hint (`.plate-hint`), and link to `plugins.html`.
- **Four Reading Path Cards:** `Adopt À La Carte` (`adopt.html`), `Architecture`
  (`architecture.html`), `Oracle Cycles` (`cycles.html`, showing derived
  generation count and range), and `Core & Plugins` (`plugins.html`, showing
  derived plugin count).

### 2. `adopt.html` — Adopt À La Carte

- **Hero:** Eyebrow (`Practical Adoption`), `h1` (`Adopt À La Carte`), and
  standfirst explaining incremental adoption on legacy or greenfield codebases.
- **The 60-Second Lean Daily Loop:** Three progression cards — `Daily (~60s):
  Specs + Senses`, `Milestones: Clean-Room Rebuild`, and `Release & Scale: OCI
  & Calibration`.
- **Prototype-as-Oracle Callout:** Highlighted card linking directly to
  `from-prototype.html` (*From prototype: the prototype as the oracle*).
- **Adoption Decision Tree Plate:** Eager-loaded SVG plate
  (`diagrams/adopt-decision-tree.svg`) with `data-tool="inspectDiagram"` and
  `.plate-hint`.
- **Six Standalone Modules Table (`.vocab-table`):** Six rows (`A · Discovery`,
  `B · Slice Spec & UX`, `C · Clean-Room Cycle`, `D · Layered Senses`,
  `E · Evidence OCI 1.1`, `F · Bayesian Posterior`) with `Module`, `What You
  Bring`, `What You Can Skip`, and `Entrypoint` columns carrying `data-label`
  attributes.

### 3. `architecture.html` — Architecture

- **Hero:** Eyebrow (`C4 Views & Schema Bus`), `h1` (`Architecture`), and
  standfirst on separating durable domain truth from disposable cells via small
  versioned schemas.
- **Four-Tier HCD & Design Compiler Plate (ISO 9241-210):** Eager-loaded diagram
  plate (`diagrams/three-level-spec-design-cycle.jpg`) pairing Level 0 discovery,
  Level 1 Gherkin + Allium 3 specs, Level 2 Design Compiler cuts vs. grader
  oracles, and Level 3 clean-room build/evaluation, with `data-tool="inspectDiagram"`,
  `.plate-hint`, and link to `plugins.html`.
- **C4 Level 1 · System Context Plate:** Eager-loaded SVG plate
  (`diagrams/c4-context.svg`) with `data-tool="inspectDiagram"` and `.plate-hint`.
- **C4 Level 2 · Switchable Container Plates:** Tabbed plate container exposing
  `data-tool="switchArchitecturePlate"` with ARIA `role="tablist"`, `role="tab"`,
  and `aria-selected` switching cleanly between three panels:
  1. `Overview Map` (`containers-overview` → `diagrams/c4-containers-overview.jpg`)
  2. `Container Graph` (`containers-technical` → `diagrams/c4-containers-mermaid.png`)
  3. `Schema Bus` (`containers-bus` → `diagrams/c4-containers.svg`)
- **Five-Stage Clean-Room Dynamic Flow:** Eager-loaded diagram plate
  (`diagrams/cycle-validation-flow.jpg`) plus a five-step ordered stage grid
  (`01 · Prepare`, `02 · Build`, `03 · Grade`, `04 · Seal`, `05 · Validate`
  quoting the repo-derived core scenario count).

### 4. `cycles.html` — Oracle Cycles

- **Hero:** Eyebrow (`Clean-Room Generations · Derived From harness/cycles/`),
  `h1` (`Oracle Cycles`), and standfirst stating exact repo-derived generation
  count (`10` filed generations) and total verdict count.
- **Generation Replay Scrubber (`data-tool="replayCycle"`):**
  - Controls: `← Prev`, `Play Replay` / `Pause`, `Next →`, and live `role="status"`
    readout.
  - Generation selector strip (`[data-cycle-btn]`) showing every filed
    generation from `harness/cycles/` with exact pass/fail score bar.
  - Four-card generation summary stat grid (Score, Slice & commit, Panel
    Outcome, OCI Artifact).
  - Delta banner (`#cycle-delta`) summarizing fixed, regressed, and newly added
    items relative to the preceding generation.
  - Verdict filter (`All items`, `Failed only`, `Changed vs previous`) and
    expandable requirement evidence table (`#cycle-items-body`) displaying each
    item's verbatim grader evidence, rule, and source (auto-expanding failed and
    highlighted items).
- **Cross-Generation Stability Matrix (`#cycle-matrix`):** Every requirement
  across all filed generations with clickable pass/fail matrix cells
  (`[data-jump-cycle]`, `[data-jump-item]`) that jump to the target generation
  and expand that requirement's evidence row.
- **Side-by-Side Generation Diff (`#cycle-diff`, `data-tool="compareCycles"`):**
  Baseline and target generation selectors rendering changed item verdicts and
  verbatim evidence side by side, plus a direct link to the published dataset
  `data/cycles.json`.
- **Optional Multi-Cycle Allure 3 Report Bundle (`--allure-dir`, D15 / `@docs-site-016`):**
  When `--allure-dir <dir>` is supplied, the generator copies the Allure 3
  multi-cycle report (including public static `artifacts/` for external live
  viewers while excluding scratch `agent/` files) into `<out>/allure/` and
  renders an **Interactive Allure 3 Multi-Cycle Report** launch panel on
  `cycles.html` with direct links to `allure/index.html`,
  `allure/awesome/index.html`, `allure/dashboard/index.html`, and
  `allure/loylyGaps/index.html`. When `--allure-dir` is omitted, no broken
  `allure/` links are emitted.

### 5. `plugins.html` — Core & Plugins

- **Hero:** Eyebrow (`Physical Boundary`), `h1` (`Core & Plugins`), and
  standfirst explaining that Core Löyly runs standalone outside `plugins/` while
  optional extensions derive strictly from `loyly.plugin.v1` manifests.
- **Core Löyly Foundation Table (`.vocab-table`):** Five rows (`Immutable
  Evidence`, `Domain Truth`, `Slice Specifications`, `Shared 3-Repo Oracle`,
  `Core Cycle Harness`) with `data-label` attributes and exact repo-derived core
  and legacy oracle scenario counts.
- **Filterable Core & Plugins Catalog (`data-tool="filterPlugins"`):**
  - Filter buttons (`All`, `Core`, `Plugins`) using `aria-pressed` and live
    `role="status"` feedback.
  - Two core foundation cards (`data-tier="core"`) plus one card per manifest
    discovered in `plugins/*/plugin.json` (`data-tier="plugin"`,
    `data-plugin-id`) rendering exact manifest `display_name`, `summary`, and
    owned/bound paths with zero invented entries.

### 6. `method.html` — Method & Guides

- **Hero:** Eyebrow (`Way of Working`), `h1` (`Method & Guides`), and standfirst
  introducing the specification pipeline and long-form essays.
- **Standalone Editorial Essays:** Three essay cards discovered directly from
  `docs/*.html`, copied into `guides/`, and linked cleanly.
- **From Prototype Callout:** Highlighted card linking to `from-prototype.html`.
- **Qualitative Discovery Pipeline Plate:** Eager-loaded portrait SVG plate
  (`diagrams/discovery-pipeline.svg`, `.portrait-img`) with
  `data-tool="inspectDiagram"`.
- **Repository Reference Links:** Cards linking to `docs/wow/way-of-working.md`,
  `docs/wow/invariants.md`, `docs/wow/discovery.md`, `docs/wow/harness.md`, and
  the local `from-prototype.html` chapter.

### 7. `from-prototype.html` — From Prototype: The Prototype as the Oracle

- **Direct Markdown Derivation:** Rendered directly from
  `docs/wow/from-prototype.md` (zero hand-maintained duplicate HTML copy) with
  breadcrumb back to `method.html`, `h1`, quick navigation links to `cycles.html`
  and `adopt.html`, all six numbered sections (`1. Run the prototype as an
  oracle` through `6. The cycle, end to end`), the ASCII cycle flow diagram,
  `Appendix A: Stack lanes`, `Appendix B: Worked example`, and a closing note
  documenting that `docs-site` itself is verified by its own prototype oracle.

---

## Canonical Brand Tokens & Visual Grammar

- **Single Canonical Source (`docs/plan/tokens.json`):** DTCG 2025.10
  (`tokensOnly: true`), copied verbatim into the emitted bundle as `tokens.json`.
- **Colour Palette:** Warm Finnish sauna timber ink (`#190F0A`), birch paper
  surfaces (`#F7F0EB`, `#FFFDFB`, `#F0E6DF`), kiuas ember primary (`#C94C18`),
  and Finnish spruce success (`#1F6B46`). Every hex colour literal in the shared
  stylesheet and every SVG diagram must appear in `docs/plan/tokens.json` (zero
  un-tokenized colours and zero `hsl()` values).
- **Light-First With Opt-In Dark Mode:** Light birch paper is the default
  presentation; dark sauna-timber mode (`:root[data-theme="dark"]` — `#140B07`
  ground, `#211510` surface, `#EB6D46` ember, `#6EBB90` spruce) activates only
  when toggled by the reader and is never forced automatically via
  `prefers-color-scheme: dark`.
- **Typography:** Brand font families from `tokens.json` — `Archivo` (display),
  `Source Serif 4` (body), and `IBM Plex Mono` (mono) — loaded on every page and
  enforced across all SVG diagram plates (zero stray system fallback names such
  as Trebuchet, Verdana, or Liberation).
- **Tokenized Surface & Favicon Consistency:**
  - `.bio-stage` uses `var(--surface)` so the biological canvas integrates
    cleanly with both light birch paper and dark sauna-timber surfaces.
  - Every page declares an inline SVG favicon (`rel="icon"`,
    `type="image/svg+xml"`) coloured strictly from the `primary` and
    `primary-foreground` brand tokens.

---

## Responsive Mobile & Tablet Ergonomics

The site must remain crisp, touch-friendly, and free of clipped prose or
unreadable microscopic diagrams across desktop (`>980px`), tablet
(`761px–980px`), and mobile (`<=760px`) viewports:

- **Compact 2-Row Sticky Mobile Header (`<=760px`):** Total header height
  remains compact (`<=96px`): row 1 aligns the `Löyly` brand on the left with
  `GitHub ↗` and the theme toggle on the right; row 2 renders the 6-item primary
  nav as a single horizontally scrollable strip (`flex-wrap: nowrap`,
  `overflow-x: auto`, `white-space: nowrap`, scrollbar hidden).
- **Mobile Organism Action Pad (`<=760px`) & Tablet Compaction (`761px–980px`):**
  - On mobile, `.bio-bar .tabs` arranges the four primary organism buttons into
    a balanced `2×2` grid, `.bio-stages` scrolls horizontally as single-line
    pills, and `.bio-svg` renders at `min-width: 700px` inside a touch-pannable
    `.bio-stage` with a visible `.bio-pan-hint` cue and cinematic stage auto-pan
    scrolling the active stage into view.
  - On tablet (`761px–980px`), organism controls tighten padding and font size
    to avoid awkward multi-line wrapping.
- **Eager, Readable Diagram Plates & `1080px` Pannable Lightbox:**
  - Every diagram `<img>` loads eagerly (never `loading="lazy"`) so plates are
    immediately visible during scrolling and automated visual audits.
  - On mobile (`<=760px`), landscape diagram plates render at `660px` width
    (`width: 660px; min-width: 660px`) inside a touch-pannable `.plate-canvas`
    accompanied by a visible `.plate-hint` swipe prompt; portrait diagrams
    (`.portrait-img`, such as `discovery-pipeline.svg`) fill `100%` width
    naturally.
  - Inside the modal lightbox on mobile, `.lightbox-stage` provides smooth
    two-axis touch panning over a `1080px`-wide image while `.lightbox-bar`
    keeps `Close (Esc)` non-wrapping (`white-space: nowrap`).
- **Stacked Mobile Definition Cards (`.vocab-table`):** At `<=760px`, tables
  marked `.vocab-table` on `index.html`, `adopt.html`, and `plugins.html` hide
  `<thead>` and render each row as a stacked vertical card using
  `td[data-label]::before` uppercase mono labels.
- **Responsive Stat & Column Grids:** Multi-column grids step down cleanly from
  `4 → 2 → 1` columns (`<=900px`, `<=720px`, `<=520px`) and the five-stage
  architecture grid steps down `5 → 2 → 1` (`<=920px`, `<=560px`).

---

## Level 1 Allium 3 & Level 2 Design Compiler Discipline

- **Level 1 Stack-Free Behavioural Model:** `allium/docs-site.allium`
  (`-- allium: 3`) formalizes `SiteBundle`, `SitePage`, `OrganismCanvas`, and
  `DiagramPlate` along with their six domain rules, five system invariants,
  actors, and the `DocumentationPortal` surface with `@guarantee` clauses
  covering `@docs-site-001`..`@docs-site-015`.
- **Level 2 Design Compiler Cycle:** The `docs-site` Allium 3 specification is
  compiled and verified through the repository's optional Level 2 Design
  Compiler (`plugins/design-compiler/`, Pure-Ash ETS backend) to verify every
  domain entity, state transition, refusal, and invariant in isolation before
  regenerating and gating the static publication bundle.
- **Prototype Oracle Continuity:** The read-only neutral prototype oracle
  (`oracle/cases.json`, `oracle/normalised-keys.json`, `oracle/reference.json`,
  `oracle/golden.json`, `oracle/driver.clj`) continues to verify `10/10`
  golden parity alongside the full publication gate.

---

## Out of Scope

- Carrying forward prior legacy event-model, evaluation, or grading playback
  pages (`spec-v2.html`, `eval/`, `replay/` — pruned per D5).
- Review-status dashboards, pull-request checklists, or commit-hash telemetry
  cluttering the hero.
- Extending the core specification suite or altering the pinned validation
  baseline (D1).

## Machine-Readable Schemas, Refusal & DOM Contracts (Cycle #2 Spec-Gap Closure)

To make clean-room regeneration 100% deterministic across independent builders:

1. **`build-manifest.json` (`schema: "loyly.docs-site.manifest.v3"`, `mode: "greenfield-multipage"`):**
   - `provenance` object containing:
     - `git_sha`: short git SHA (`git rev-parse --short HEAD`)
     - `core_scenario_count`: sum of `Scenario:` / `Scenario Outline:` across `harness/specs/cycle.spec.feature` + `harness/project/loyly/cycle.spec.feature` (`54`)
     - `legacy_oracle_scenario_count`: count from `harness/spec.feature` (`75`)
     - `cycle_count`: count of filed cycles in `harness/cycles/*/scores.json`
     - `plugin_ids`: sorted array of `id` from `plugins/*/plugin.json`
     - `diagram_count`: count of `.jpg`/`.png`/`.svg` files in `docs/wow/diagrams/`
     - `guide_count`: count of `.html` files in `docs/`
   - `files`: sorted array of `{path, bytes, sha256}` covering every emitted regular file in the bundle (`23` files: 7 HTML pages, `.nojekyll`, `tokens.json`, `assets/site.css`, `assets/site.js`, `data/cycles.json`, `diagrams/*`, `guides/*`, excluding `build-manifest.json` itself).
2. **`data/cycles.json` (`schema: "loyly.docs-site.cycles.v1"`):**
   - `cycles`: sorted array of per-generation objects, each carrying exact keys: `cycle`, `slice`, `total`, `passed`, `failed`, `panel_outcome`, `pushed`, `items` (with `id`, `name`, `verdict`, `evidence`, `rule`, `source`).
3. **Required Sources & Fail-Loud Refusal (`RefuseMissingSource`):**
   - Required repository inputs checked before writing any output: `harness/spec.feature` (checked first so missing core oracle is always named explicitly), `harness/specs/cycle.spec.feature`, `harness/project/loyly/cycle.spec.feature`, `docs/wow/from-prototype.md`, `docs/plan/tokens.json`, `docs/wow/diagrams/`, `docs/*.html`, `harness/cycles/`, `plugins/*/plugin.json`.
   - If any required source is missing, print a diagnostic naming the missing path(s) to stderr, exit non-zero, and write zero partial `index.html`.
4. **Canonical DOM / CSS / JS Hooks:**
   - Primary nav `<nav class="nav" aria-label="Primary">` on all 7 pages with exact 6 links: `Philosophy` (`index.html`), `Adopt` (`adopt.html`), `Architecture` (`architecture.html`), `Cycles` (`cycles.html`), `Plugins` (`plugins.html`), `Method` (`method.html`).
   - Architecture container tab panels use `data-panel="containers-overview"`, `data-panel="containers-technical"`, `data-panel="containers-bus"`.
   - Plugin cards use `data-plugin-id="<id>"` and wrap long paths/URLs cleanly (`overflow-wrap: anywhere` / `min-width: 0`) so `plugins.html` never overflows horizontally at `390px` or `768px`.
   - Lightbox wraps `<img id="lightbox-img" alt="">` inside `<div class="lightbox-stage">` with zero empty `src=""` and calls `removeAttribute('src')` on close; diagram plates omit `loading="lazy"`.
   - Shared JS exposes `panStage` (mobile auto-pan) and `ensureRunning` (auto-unpause when clicking action buttons while paused).
   - Relative `.md` links inside `docs/wow/from-prototype.md` (e.g. `way-of-working.md`, `harness.md`) rewrite to `https://github.com/scope-impact/loyly/blob/master/docs/wow/<file>` so zero broken local links exist.

## Acceptance

1. `affordances.yaml` and canonical `docs/plan/tokens.json` pass the affordance
   validator with zero errors.
2. `raw/SHA256SUMS` verifies every captured raw source (`7/7` OK).
3. `allium/docs-site.allium` maintains 100% stack-free entity/rule parity with
   the Level 2 Design Compiler verification suite.
4. Every scenario in `spec.feature` (`@docs-site-001`..`@docs-site-015`) passes
   in the executable publication gate against a fresh generated bundle,
   including `10/10` prototype oracle golden parity.
5. The verification trail and pruned branches (`D1`–`D12`) are recorded in
   `decisions.md`.
