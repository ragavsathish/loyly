Feature: Qualitative QDA ICR gate plugin over icr-summary.json

  Rule: Dual-coder qualitative synthesis enforces coder independence, kappa thresholds and single-operator claim discipline

    @cycle-032
    Scenario: Qualitative ICR gate checks dual-coder independence, per-code kappa floor and author-excluded single-operator verdicts
      Given a dual-coder qualitative study summary with coder models, per-code Cohen kappa values, participant counts and claim verdicts
      When the qualitative ICR gate evaluates the study
      Then distinct coders with all codes at or above the kappa floor and honest single-operator verdicts pass
      And identical coder models, sub-threshold kappa codes or single-operator author claims marked supported are flagged or refused
