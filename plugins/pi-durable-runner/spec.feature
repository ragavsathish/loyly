Feature: Optional Pi Durable cycle runner, panel reassessment, and room sandbox plugin

  Rule: Panel reassessment preserves original cycle receipts and room sandboxes isolate mounts

    @cycle-007
    Scenario: Panel outcome does not change the original score
      Given a completed grade with filed lifecycle verdicts and a panel assessment that is not-ready
      When the panel report is compiled
      Then the report records original_score_unchanged true and filed verdicts are unchanged

    @cycle-010
    Scenario: Panel reassessment refuses unpinned contracts or output outside the original scratch
      Given a panel reassessment contract with missing digests or an output path outside the original scratch
      When the reassessment check runs
      Then the check refuses before launching any specialist VM

    @cycle-011
    Scenario: Panel reassessment records an immutable receipt leaving the original cycle unchanged
      Given a verified reassessment run over a frozen candidate and filed score
      When the reassessment receipt is finalized
      Then original_cycle_unchanged is true and conflicting rewrites are refused

    @cycle-016
    Scenario: Portable replay export sanitizes host paths and classifies provenance
      Given committed Pi audit rows referencing a host-local scratch path
      When replay export runs
      Then audit.v1.jsonl replaces the host scratch path with <scratch>

    @cycle-017
    Scenario: Allure rendering refuses when candidate or audit bindings drift
      Given a scored cycle scratch whose candidate tree no longer matches score-input.json
      When Allure rendering is invoked
      Then rendering refuses before generating a report manifest

    @cycle-018
    Scenario: Room sandboxes enforce mounts and isolation across docker, vm and host
      Given a room sandbox spec for docker, vm or host
      When the sandbox command is validated and built
      Then docker drops capabilities, defaults to network none, and refuses parent traversal

    @cycle-019
    Scenario: Per-project Compose stacks are validated and locked down across cycle phases
      Given a project compose.yml using the default network and conventional app service
      When compose validation and room override planning run
      Then unsafe compose configurations are refused
