# The live cycle and the formal-verification road, specified.
#
# This file describes product-agnostic behaviour of:
#   - the pinned live cycle (assurance)
#   - panel-only reassessment
#   - the builder/grader Gondolin VM host policy
#   - replay export and bound Allure rendering
#   - the formal examiner (theory 𝒜 and cycle 𝒞)
#
# Language-agnostic and project-agnostic: steps name contracts, digests,
# phases and reports — not an implementation language and not a product
# (Löyly booking, …). Project-specific cycle/formal behaviour lives under
# harness/project/<id>/cycle.spec.feature.
#
# CONVENTIONS:
#
# - Lives under harness/specs/, NOT under docs/plan/ (never enters the product
#   checklist denominator) and NOT directly in top-level harness/ (keeps the
#   shared three-repository adoption check in harness/modules.sh clean).
# - Item ids are `@cycle-NNN` (live cycle / assurance) and `@formal-NNN`
#   (mathematical examiner). They are stamped by hand; stamp_item_ids does not
#   touch this file. Existing ids are never renumbered.
# - Formal verification examines published contracts; it does not replace the
#   live worker. Scored production runs use the ratified cycle driver of record.
# - "no incident, no guard" still holds for refuse scenarios. Contract scenarios
#   that only state ordinary behaviour cite nothing.
#
# HOW IT IS JUDGED: `bin/loyly-clj spec` parses this file and
# `harness/project/loyly/cycle.spec.feature`, requires 1-to-1 executable
# coverage of every scenario tag, and runs every scenario against the harness
# and formal examiner (`bin/loyly-clj formal`).

Feature: Live cycle and formal verification

  # -------------------------------------------------------------------------------
  # Live cycle — pins and independence
  # -------------------------------------------------------------------------------

  Rule: A live run begins only from a pinned, clean contract

    @cycle-001
    Scenario: The live check accepts a pinned live-run contract
      Given a live-run document that conforms to the published live-run schema
      And the controller commit equals the clean repository HEAD
      And the source commit equals the clean source HEAD
      And every pinned agent instruction, wrapper, result schema and panel plan digest matches the bytes on disk
      When the operator runs the live check on that contract
      Then the check reports that the pinned cycle contract is verified
      And the check exits successfully

    @cycle-002
    Scenario: A dirty or mismatched commit refuses the live check
      Given a live-run document whose controller commit differs from HEAD or the controller working tree is dirty
      When the operator runs the live check on that contract
      Then the check refuses because the checkout is dirty or differs from the approved commit
      And the check exits with failure
      And no live worker is started

    @cycle-003
    Scenario: Source, controller and scratch stay separate trees
      Given a live-run document whose scratch path is inside the source tree or whose source tree is the controller root
      When the operator runs the live check on that contract
      Then the check refuses because source, controller and output must be separate
      And the check exits with failure

  Rule: Builder, grader and blind stay independent

    @cycle-004
    Scenario: Builder and grader use different models
      Given a cycle contract that names the same model for builder and grader
      When the contract is checked
      Then the check refuses because builder and grader need different models

    @cycle-005
    Scenario: A project policy may require a blind agent pin
      Given a project policy that requires a blind agent for the selected items
      And the contract has no blind agent pin
      When the contract is checked
      Then the check refuses because the blind agent is required

    @cycle-006
    Scenario: When blind-review is on the path it precedes score
      Given a cycle path that includes blind-review, score and panel
      When the path from prepare to done is read
      Then blind-review appears before score
      And panel appears after score
      And done is the only terminal phase

  Rule: Certification artifacts cannot rewrite filed agent verdicts

    @cycle-007
    Scenario: Panel outcome does not change the original score
      Given a completed grade with filed lifecycle verdicts
      And a panel assessment that is not-ready
      When the panel report is compiled
      Then the report records that the original score is unchanged
      And the filed agent verdicts are unchanged on disk

    @cycle-008
    Scenario: Score files only against the approved checklist and pinned digests
      Given a score input whose checklist or schema digest differs from the live pins
      When score is invoked for that cycle
      Then scoring refuses
      And no cycle score record is written for that refusal

    @cycle-009
    Scenario: Checking a live-run contract stays separate from starting the live worker
      Given a valid pinned live-run contract
      When the operator checks the contract without running a cycle
      Then the check validates pins and cleanliness without starting a live worker
      And no worker state or score record is written by the check alone

  # -------------------------------------------------------------------------------
  # Panel-only reassessment
  # -------------------------------------------------------------------------------

  Rule: Panel-only reassessment uses a separate pinned contract and preserves the original cycle

    @cycle-010
    Scenario: Panel reassessment refuses unpinned contracts or output outside the original scratch
      Given a panel reassessment contract with missing digests or an output path outside the original scratch
      When the reassessment check runs
      Then the check refuses before launching any specialist VM

    @cycle-011
    Scenario: Panel reassessment records an immutable receipt leaving the original cycle unchanged
      Given a verified reassessment run over a frozen candidate and filed score
      When the reassessment receipt is finalized
      Then the receipt records original_cycle_unchanged as true
      And a conflicting rewrite of that receipt is refused

  # -------------------------------------------------------------------------------
  # Builder and grader VM host policy
  # -------------------------------------------------------------------------------

  Rule: The builder and grader VM host enforces sandbox, timeout and lineage bounds

    @cycle-012
    Scenario: Bash timeouts are clamped to the configured floor and optional ceiling
      Given a configured bash timeout floor and an optional ceiling
      When a tool call requests a timeout below the floor or above the ceiling
      Then the timeout is raised to the floor or capped at the ceiling
      And when no ceiling is set an in-range timeout is left unchanged

    @cycle-013
    Scenario: Image additions and VM resources stay within safe bounds
      Given an image-additions path outside /workspace or containing parent traversal, or invalid VM memory or CPU resource values
      When the VM host policy validates those settings
      Then validation refuses the unsafe path or resource specification

    @cycle-014
    Scenario: Forked builder sessions reject mismatched stores or missing parent fork points
      Given a conversation receipt whose store differs or whose parent has no completed fork point, or a fork receipt reopened without its parent receipt
      When the session lineage is validated
      Then validation refuses before resuming the builder session

    @cycle-015
    Scenario: Steer inbox scans only unprocessed markdown messages in sorted order
      Given a steer directory with pending markdown files, already steered or refused files, and non-markdown entries
      When pending steer messages are collected
      Then only unprocessed markdown files with valid names are returned in sorted order

    @cycle-018
    Scenario: Room sandboxes enforce mounts and isolation across docker, vm and host
      Given a room sandbox spec for docker, vm or host
      When the sandbox command is validated and built
      Then docker drops capabilities, mounts read-only inputs and defaults to network none
      And vm propagates readonly input policy and host resource limits
      And parent traversal in guest mount paths is refused

    @cycle-019
    Scenario: Per-project Compose stacks are validated and locked down across cycle phases
      Given a project compose.yml using the default network and conventional app service
      When compose validation and room override planning run for build, gate, grade and panel phases
      Then each phase targets app or an explicit service, locks the default network internal, drops capabilities and applies role mounts
      And unsafe or non-conventional compose configurations using privileged, host networking, host bind mounts, ports, build or custom networks are refused

  # -------------------------------------------------------------------------------
  # Replay export and bound Allure rendering
  # -------------------------------------------------------------------------------

  Rule: Replay export and Allure rendering stay bound to committed audit digests

    @cycle-016
    Scenario: Portable replay export sanitizes host paths and classifies provenance
      Given committed Pi audit rows referencing a host-local scratch path
      When replay export runs for that scratch directory
      Then audit.v1.jsonl and evidence.v1.json replace the host scratch path with <scratch>
      And provenance distinguishes fixture evidence, live path and pre-agent refusal

    @cycle-017
    Scenario: Allure rendering refuses when candidate or audit bindings drift
      Given a scored cycle scratch whose candidate tree no longer matches score-input.json
      When Allure rendering is invoked
      Then rendering refuses before generating a report manifest

  # -------------------------------------------------------------------------------
  # Cycle-as-OCI-Image archive and receipt
  # -------------------------------------------------------------------------------

  Rule: A scored cycle may be packaged as a runnable, digest-bound OCI image without committing impl/

    @cycle-020
    Scenario: Cycle OCI packaging binds /app, /cycle, labels and oci.json to the filed digests
      Given a scored cycle with checklist.json, scores.json, sealed candidate digest and digest-pinned base image
      When the cycle OCI Dockerfile and receipt are planned and verified against the filed cycle
      Then the image copies /app and /cycle for a non-root user, carries source, candidate, checklist and scores labels
      And the filed harness/cycles/02/oci.json receipt matches the filed checklist.json and scores.json digests

    @cycle-021
    Scenario: Cycle OCI packaging refuses unpinned base images, root users, derived allure-report, drifted digests or unverified push claims
      Given a cycle OCI specification, staged /cycle directory or receipt with an unpinned base tag, root user, derived allure-report/, drifted scores_sha256 or pushed true without image_digest
      When validation runs
      Then each violation is refused before an OCI image or receipt is accepted

    @cycle-022
    Scenario: Lifecycle measurement emitters produce schema-valid Allure results across pre-production, deploy, release and post-release
      Given a measurement result specification for pre-production, deploy, release or post-release with measured parameters and JSON attachments
      When the Allure result is built and written to disk
      Then the emitted JSON passes formal Allure lifecycle validation with canonical UUID attachment filenames and excluded measurement parameters
      And unknown lifecycle names, unknown check IDs or non-canonical attachment sources are refused

  # -------------------------------------------------------------------------------
  # Formal verification road — 𝒜 and 𝒞
  # -------------------------------------------------------------------------------

  Rule: Formal theory 𝒜 is a closed many-sorted examiner

    @formal-001
    Scenario: The theory exports sorts, validity, functions and invariants
      Given the published formal theory
      When the operator prints the theory
      Then the export identifies itself as the formal theory document
      And the export includes the sort registry S
      And the export includes validity P
      And the export includes functions F
      And the export lists the model invariants I1 through I13

    @formal-002
    Scenario: Every registered sort has a generative carrier
      Given the closed registry of formal sorts
      When a value is generated for each sort
      Then each generated value satisfies Valid for that sort
      And invariant I5 holds

    @formal-003
    Scenario: Digest carriers are hex SHA-256
      Given the formal digest sort
      When a string is digested
      Then the result is 64 lowercase hex characters
      And the same input always yields the same digest
      And a non-hex string is rejected as an invalid digest

  Rule: Formal cycle C is the labeled transition system of the live path

    @formal-004
    Scenario: The cycle spine is unique from prepare to done
      Given cycle C = (Q, q0, transition, L, F)
      When the cycle invariants are proved
      Then q0 is prepare
      And F is exactly the set containing done
      And there is exactly one path of length |Q| from prepare to done
      And the successor map is total on Q except F
      And invariants C1 through C5 hold

    @formal-005
    Scenario: Phase labeling only names registered sorts
      Given the labeling L that maps each phase to required models
      When L is checked against the sort registry
      Then every model mentioned in any L(q) is a registered sort
      And invariant C5 holds

    @formal-006
    Scenario: Prepare obliges a live-run; score obliges score-input
      Given the labeling L
      Then L(prepare) includes live-run
      And L(score) includes score-input and verdicts
      And L(blind-review) includes blind-packet
      And L(panel) includes panel-plan and panel-report

  Rule: Formal verification pins the published harness contracts

    @formal-007
    Scenario: Published schema pins are present and digested
      Given a repository that publishes the live cycle contracts
      When the formal certificate is built
      Then the panel-plan schema is pinned with a sha256
      And the panel-summary schema is pinned with a sha256
      And the live-run schema is pinned with a sha256
      And the lifecycle-result schema is pinned with a sha256
      And invariant I7 holds

    @formal-008
    Scenario: A published default panel plan validates as a panel plan
      Given the project's published default panel plan
      When the formal examiner loads that plan
      Then the plan satisfies Valid for panel-plan
      And the certificate records that the panel proof succeeded

    @formal-009
    Scenario: Formal prove succeeds against the published contracts
      Given a repository root that holds the published live cycle contracts
      When the operator runs formal prove for that repository
      Then the command emits a formal-run report with success
      And the report lists the cycle path from prepare to done
      And the report lists invariants I1 through I13
      And the report lists cycle invariants C1 through C5
      And the command exits successfully

  Rule: Formal examination stays outside the builder

    @formal-010
    Scenario: The builder does not mint the formal certificate
      Given a builder session writing under the candidate output tree
      When the cycle reaches score
      Then any formal certificate used for ratification was produced by the examiner or controller pins
      And the builder working tree is not the source of schema pin digests

    @formal-011
    Scenario: Formal verification does not require a live worker run
      Given only the published schemas and panel plan on disk
      When the operator runs formal prove against that repository
      Then the prove uses those published contract bytes
      And no live worker needs to have run for the prove to succeed

  Rule: Bounded retry, panel attempt and shard invariants hold

    @formal-013
    Scenario: Panel attempts, grader shards and builder continuations stay bounded
      Given the formal property suite for invariants I11, I12 and I13
      When panel selections, grader shards and continuation limits are checked
      Then panel attempts are in {1, 2}
      And grader shards have between 1 and 16 unique ids
      And builder continuations are capped at 3

  # -------------------------------------------------------------------------------
  # Dual roads — assurance and formal stay distinct
  # -------------------------------------------------------------------------------

  Rule: Legacy assurance and formal verification are two roads to examination

    @formal-012
    Scenario: Assurance filing and formal pins answer different questions
      Given a scored live cycle that filed a cycle score record through the score tool
      And the formal examiner pins the live-run schema and the panel plan
      When an operator asks what formal verification examined
      Then the answer names the published schema and panel digests
      And the answer does not claim the formal examiner executed the live worker

  # -------------------------------------------------------------------------------
  # Modular UX affordance contracts and hierarchical Bayesian posterior
  # -------------------------------------------------------------------------------

  Rule: Framework-agnostic UX affordance contracts validate cleanly and refuse broken screens or bindings

    @cycle-023
    Scenario: Affordance contracts compose via extends, resolve action calls, and refuse broken screens, bindings, or tokens
      Given a base affordances.yaml contract, a child slice extending it, DTCG 2025.10 tokens, and a design-system binding
      When the affordances validator checks the valid composed contract and resolves a declared tool call
      Then validation passes with every action, screen, and abstract component covered and the call interpolates its parameters
      And omitting a binding selector, adding an unreachable screen, or duplicating a tool name is refused

  Rule: Hierarchical Bayesian posterior separates persistent spec gaps from single-cycle noise

    @cycle-024
    Scenario: Bayesian posterior ranks persistent unreached failures above one-off misses, enforces s > f, and isolates oracle truth
      Given a multi-cycle score history containing a persistent unreached item, a single-cycle miss, and carried items
      When the hierarchical Bayesian posterior is fit over those cycles with oracle golden counts
      Then the persistent unreached item is counted as fail under INV-6 and ranks highest in P(spec gap)
      And every grader satisfies sensitivity > false pass with Youden's J > 0
      And instrument truth omega responds to oracle goldens independently of product verdicts
      And exported index arrays align cleanly for external MCMC backends

    @cycle-025
    Scenario: Bayesian posterior runs posterior predictive checks, anchors deterministic items and judge goldens, and deduplicates layered tool reporters
      Given a multi-cycle history with optional layered Allure tool results (including a repeat run of one suite), deterministic item anchors, and judge golden counts
      When the hierarchical Bayesian posterior loads the dataset and fits the model
      Then repeat runs of the same tool on the same item and cycle collapse to one tool observation in the separate tool plate
      And deterministic anchor cells pin p_z to z_det while judge goldens shift grader sensitivity and false-pass posteriors
      And posterior predictive checks report observed versus predicted pass rates, per-cycle max absolute error, Bayesian p-value, and ppc_ok

    @cycle-026
    Scenario: Bayesian posterior reports HiBayES-grade ESS/split-R-hat diagnostics and verifies small-sample parameter recovery via SBC
      Given a multi-cycle plate geometry of items across C4 components
      When the posterior runs MCMC diagnostics and Simulation-Based Calibration (SBC) with planted spec gaps
      Then fit-posterior emits Geyer ESS and split-R-hat diagnostics for mu, pi, and grader false-pass rates
      And SBC recovers planted spec gaps on the exact plate geometry with high AUROC, positive P(gap) separation, and sbc_ok true

  # -------------------------------------------------------------------------------
  # Builder timeout bridge, independent evidence audit, and code-health gate
  # -------------------------------------------------------------------------------

  Rule: Timeout clamping across host and guest never injects null or non-finite timeouts

    @cycle-027
    Scenario: Clamped bash timeout bridging ignores null or undefined rewrites and sanitizes non-finite inputs
      Given a bash timeout clamper and the builder tool wrapper
      When a tool call omits timeout or supplies a non-finite or non-positive timeout, and no ceiling is set
      Then clamping never emits a null or non-finite timeout into the tool call arguments
      And valid in-range timeouts pass through while below-floor or non-finite timeouts clamp safely to floor

  Rule: Independent evidence auditing inspects raw verdicts, surprises, blind reviews and code health without mutating filed scores

    @cycle-028
    Scenario: Independent evidence audit accepts substantive clean evidence and flags unresolved surprises, stub evidence, blind failures or low code health
      Given a graded checklist, verdicts, optional surprises, optional blind-review outcomes and an optional code-health receipt
      When the independent evidence auditor evaluates the bundle
      Then a clean bundle with substantive evidence, zero unresolved surprises, usable blind reviews and passing code health produces ACCEPTABLE with original_score_unchanged true
      And a pass verdict paired with stub evidence, an unresolved surprise, an unusable blind review or a sub-floor code-health receipt produces NEEDS_WORK naming the blocking items without altering verdicts

  Rule: Post-build code health receipts enforce a configurable floor and workspace path fencing

    @cycle-029
    Scenario: Code health gate receipt enforces minimum file scores and workspace fencing rejects escaping or missing paths
      Given per-file code health measurements for authored candidate files and a configured minimum score floor
      When the code health receipt is evaluated and validated, and workspace path fencing is checked
      Then files at or above the floor pass while any file below the floor fails the receipt and lists the offending path
      And workspace fencing accepts files inside the candidate room while refusing parent traversal escapes and missing files

  # -------------------------------------------------------------------------------
  # Generation modes, read-only tmpfs contract, OCI study referrers & ICR gate
  # -------------------------------------------------------------------------------

  Rule: Live cycle contracts distinguish clean-room regeneration from pinned incremental-slice baselines

    @cycle-030
    Scenario: Incremental-slice generation requires a pinned prior baseline seed while clean-room mode forbids one
      Given a live-run contract specifying generation_mode as clean-room or incremental-slice
      When the contract generation mode policy is validated
      Then clean-room contracts with no baseline_seed pass while clean-room contracts carrying a baseline_seed are refused
      And incremental-slice contracts with a pinned prior baseline_seed pass while missing seeds or self-referencing cycles are refused

  Rule: Read-only non-root containers mount writable tmpfs with mode 1777 and qualitative studies attach as OCI 1.1 referrers

    @cycle-031
    Scenario: Read-only container probes mount mode 1777 tmpfs and REFI-QDA studies attach and verify as OCI 1.1 referrers
      Given a read-only container invocation spec and a REFI-QDA qualitative study archive bound to a cycle subject digest
      When the read-only container arguments are built and the OCI 1.1 qualitative study referrer layout is written and verified
      Then tmpfs mounts for /tmp and extra writable data directories enforce mode=1777
      And the OCI 1.1 study referrer passes manifest, metadata and blob digest verification while tampered blobs are refused

  Rule: Dual-coder qualitative synthesis enforces coder independence, kappa thresholds and single-operator claim discipline

    @cycle-032
    Scenario: Qualitative ICR gate checks dual-coder independence, per-code kappa floor and author-excluded single-operator verdicts
      Given a dual-coder qualitative study summary with coder models, per-code Cohen kappa values, participant counts and claim verdicts
      When the qualitative ICR gate evaluates the study
      Then distinct coders with all codes at or above the kappa floor and honest single-operator verdicts pass
      And identical coder models, sub-threshold kappa codes or single-operator author claims marked supported are flagged or refused

  Rule: Deep OCI artifact scanning inspects image configs, rootfs layers and OCI 1.1 referrers without leaking raw secrets

    @cycle-033
    Scenario: OCI secret scanner detects leaked credentials across configs, tar layers, JSON infra-state, SQLite provenance and ZIP study referrers with masked output
      Given a clean OCI layout and a tainted OCI layout containing planted credentials across image config env, a rootfs tar layer, unredacted JSON infra-state, a SQLite provenance database and a ZIP study archive
      When the OCI secret scanner scans both layouts and renders JSON, table and SARIF reports
      Then the clean layout passes with zero findings
      And the tainted layout reports findings across every compromised layer without emitting any raw secret string in JSON, table or SARIF output

  # -------------------------------------------------------------------------------
  # Allure-first confidence & gap visualization and cross-cycle history replay
  # (Grounded in raw/run/oracle-allure-confidence-viewer.md)
  # -------------------------------------------------------------------------------

  Rule: Confidence and gap reporting reuses native Allure 3 primitives first and extends thinly for blind spots and cross-cycle file diffs

    @cycle-034
    Scenario: Allure-first configuration enables native confidence charts, five path-safe pillar environments, blocker categories and a thin zero-CDN gap diff plugin
      Given the published Allure 3 configuration and thin gap-diff plugin
      When the Allure-first configuration and gap-diff plugin HTML output are evaluated against a multi-cycle ledger containing a blocker, an unpushed OCI blind spot and a recovered code-health cycle
      Then the configuration enables split-pane awesome with native confidence charts, release-blocker categories and five pillar environments free of path-like slashes
      And the thin gap-diff plugin emits four pillar checks, surfaces release blockers, evidence blind spots and closed gaps, compares two cycles' per-file code-health deltas and contains zero external CDN references

  Rule: Cross-cycle history replay normalizes volatile run parameters, preserves raw drift as a gap, and emits zero-CDN inline schema previews

    @cycle-035
    Scenario: History replay synthesizes pre-Allure scores, normalizes non-excluded probe parameters with drift accounting, separates spec vs panel counts and renders zero-CDN inline schema previews
      Given a multi-cycle archive mixing a pre-Allure scores.json cycle and an Allure-native cycle containing non-excluded probe parameters, OTel JSONL spans, a code-health receipt, DTCG tokens, affordances, OpenAPI and Ash Mermaid diagrams
      When history replay stages the cycles and builds the cycle ledger and inline schema previews
      Then pre-Allure cycles emit canonical spec results keyed by stable historyId while raw non-excluded parameters are normalized to excluded true and recorded as an explicit telemetry hygiene gap
      And the ledger separates Gherkin spec counts from specialist panel counts, records blockers, blind spots and closed gaps, and every inline schema preview HTML renders offline with zero external CDN fetches

  Rule: Inline schema previews provide Playwright-style external viewer redirects backed by exported static artifacts without external CDN scripts

    @cycle-036
    Scenario: Inline schema viewers emit decodable Mermaid Live pako links, Swagger UI and Editor redirects, JSON Crack YAML links and exported static artifacts with zero CDN loads
      Given Mermaid diagrams, an OpenAPI 3.1 contract, DTCG tokens, affordances YAML, a code-health receipt and a public static base URL
      When inline schema previews and static artifact exports are generated for the cycle report
      Then Mermaid links encode zlib-compressed pako fragments that inflate back to the exact diagram source for edit and view modes
      And OpenAPI, YAML and JSON viewers link to Swagger UI, Swagger Editor and JSON Crack targeting exported static files under artifacts/ with zero external CDN script or stylesheet loads

  Rule: Design compiler cuts emit Level 2 design and oracle outputs as standard Allure 3 results and canonical UUID attachments without inventing a new schema

    @cycle-037
    Scenario: Design compiler cut exporter emits three schema-valid Allure 3 results and canonical UUID attachments into grader-oracle and optional --allure-out with zero host path leaks
      Given a compiled design evidence directory containing openapi.json, Mermaid diagrams, otel-traces.json, oracle-traces.jsonl and manifest.json
      When plugins/design-compiler/export-design-cut.bb runs with --out and --allure-out
      Then three schema-valid Allure 3 results (api-spec, formal-verification and tracing) and all canonical UUID attachments exist in both grader-oracle/allure-results and --allure-out
      And emitted manifests and Allure results contain zero host home path leaks

  Rule: Pi Durable cycle stores and multi-role transcripts visualize cleanly in both Allure 3 and Pi Roam without mutating cycle state

    @cycle-038
    Scenario: Pi Durable cycle visualizer extracts phase spines and multi-role transcript metrics for Allure 3 native Mermaid/HTML previews and the read-only Pi Roam plugin
      Given a cycle directory containing cycle-audit.sqlite, cycle-transcripts.sqlite and cycle receipts
      When loyly.pidurable-viz builds the Allure 3 Mermaid spine and dark/light HTML timeline and the Pi Roam cycle-viewer tests execute
      Then the Mermaid spine renders the durable phase sequence, the zero-CDN HTML preview links Mermaid Live and JSON Crack with dark-mode sync, and the Pi Roam plugin reads the cycle stores read-only







