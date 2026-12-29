Feature: OCI 1.1 supply chain provenance, study referrer, and secret scanner plugin

  Rule: A scored cycle may be packaged as a runnable, digest-bound OCI image without committing impl/

    @cycle-020
    Scenario: Cycle OCI packaging binds /app, /cycle, labels and oci.json to the filed digests
      Given a scored cycle with checklist.json, scores.json, sealed candidate digest and digest-pinned base image
      When the cycle OCI Dockerfile and receipt are planned and verified against the filed cycle
      Then the image copies /app and /cycle for a non-root user and carries pinned digest labels

    @cycle-021
    Scenario: Cycle OCI packaging refuses unpinned base images, root users, derived allure-report, drifted digests or unverified push claims
      Given a cycle OCI specification, staged /cycle directory or receipt with policy violations
      When validation runs
      Then each violation is refused before an OCI image or receipt is accepted

  Rule: REFI-QDA studies attach as OCI 1.1 referrers and deep scanning inspects layers without leaking raw secrets

    @cycle-031-oci
    Scenario: REFI-QDA qualitative studies attach and verify as OCI 1.1 referrers
      Given a REFI-QDA qualitative study archive bound to a cycle subject digest
      When the OCI 1.1 qualitative study referrer layout is written and verified
      Then manifest, metadata and blob digests verify cleanly while tampered blobs are refused

    @cycle-033
    Scenario: OCI secret scanner detects leaked credentials across configs, tar layers, JSON infra-state, SQLite provenance and ZIP study referrers with masked output
      Given a clean OCI layout and a tainted OCI layout containing planted credentials across all artifact types
      When the OCI secret scanner scans both layouts and renders JSON, table and SARIF reports
      Then the clean layout passes with zero findings and the tainted layout masks every raw secret
