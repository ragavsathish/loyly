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
  # Extracted optional runner & retired builder-babysitting scenarios:
  #   - @cycle-007, @cycle-010..011, @cycle-016..019 -> plugins/pi-durable-runner/spec.feature
  #   - @cycle-012..015, @cycle-027 -> retired with pi-builder-extension.ts (Slice 05 D-009)
  #   - @cycle-020, @cycle-021, @cycle-031-oci, @cycle-033 -> plugins/oci-supply-chain/spec.feature
  #   - @cycle-022, @cycle-031-tmpfs, @cycle-034..036, @cycle-038 -> plugins/senses-allure/spec.feature
  #   - @cycle-024..026 -> plugins/bayesian-posterior/spec.feature
  #   - @cycle-029 -> plugins/codescene-health/spec.feature
  #   - @cycle-032 -> plugins/qualitative-qda/spec.feature
  #   - @cycle-037 -> plugins/design-compiler/spec.feature
  # -------------------------------------------------------------------------------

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

  # -------------------------------------------------------------------------------
  # Independent evidence audit and generation modes
  # -------------------------------------------------------------------------------

  Rule: Independent evidence auditing inspects raw verdicts, surprises, blind reviews and code health without mutating filed scores

    @cycle-028
    Scenario: Independent evidence audit accepts substantive clean evidence and flags unresolved surprises, stub evidence, blind failures or low code health
      Given a graded checklist, verdicts, optional surprises, optional blind-review outcomes and an optional code-health receipt
      When the independent evidence auditor evaluates the bundle
      Then a clean bundle with substantive evidence, zero unresolved surprises, usable blind reviews and passing code health produces ACCEPTABLE with original_score_unchanged true
      And a pass verdict paired with stub evidence, an unresolved surprise, an unusable blind review or a sub-floor code-health receipt produces NEEDS_WORK naming the blocking items without altering verdicts

  Rule: Live cycle contracts distinguish clean-room regeneration from pinned incremental-slice baselines

    @cycle-030
    Scenario: Incremental-slice generation requires a pinned prior baseline seed while clean-room mode forbids one
      Given a live-run contract specifying generation_mode as clean-room or incremental-slice
      When the contract generation mode policy is validated
      Then clean-room contracts with no baseline_seed pass while clean-room contracts carrying a baseline_seed are refused
      And incremental-slice contracts with a pinned prior baseline_seed pass while missing seeds or self-referencing cycles are refused







