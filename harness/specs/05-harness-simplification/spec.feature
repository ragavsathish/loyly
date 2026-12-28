# Acceptance criteria for Slice 05: Minimal harness core, Pi extensions & plain-file plugins.
#
# Lives under harness/specs/05-harness-simplification/, NOT under docs/plan/
# (keeps docs/plan/ INV-2 stack-free and harness/oracle/checklist.golden.json
# unchanged) and NOT directly in top-level harness/ (keeps harness/modules.sh
# clean).
#
# INCREMENTAL GATING: Each @simplify-* tag activates when its phase lands
# (Phase 1: @simplify-004; Phase 2: @simplify-002, @simplify-005; Phase 3:
# @simplify-003; Phase 4: @simplify-001). Never stub scenarios green.
#
# Cites:
#   - harness/specs/05-harness-simplification/plan.md
#   - harness/specs/05-harness-simplification/plugin-protocol.md
#   - raw/run/2026-12-28-simple-made-easy-and-pi-extensions.md

Feature: Minimal Babashka harness core, orthogonal Pi extensions, and plain-file plugins

  Rule: Irreducible core stays small, single-runtime Babashka, and free of plugin or organism coupling

    @simplify-001
    Scenario: Core converges to pure Babashka (~700 LOC) with untouched SHARED oracle and zero Node/plugin/organism deps
      Given the converged core under harness/loyly-clj/src/ and untouched SHARED harness/*.clj and harness/*.sh
      When core runs harness/check.sh --local and bin/loyly-clj spec with plugins/ and Node absent
      Then the 11 SHARED files in harness/modules.sh remain byte-identical and 114/114 oracle checks pass
      And core contains zero .cljs files, zero loyly.node.* namespaces, zero loyly.project.* imports, and zero plugin dispatcher or hint map
      And core validates fence, firewall, checklist, score, receipt, and plain-file contracts within the minimal Babashka budget

  Rule: Plugins and organism scripts compose strictly over plain versioned files on disk

    @simplify-002
    Scenario: Standalone CLI plugins and organism scripts operate over plain files with zero core coupling
      Given standalone plugins under plugins/{senses-allure,oci-supply-chain,bayesian-posterior,design-compiler,codescene-health,qualitative-qda}/ and organism scripts under harness/project/{loyly,awp-v2}/
      When each plugin or organism script runs against a cycle directory containing plain JSON and Allure artifacts
      Then each tool reads and emits versioned files on disk (checklist.json, verdicts.json, scores.json, allure-results/*.json, oci.json, code-health.json, posterior.json)
      And core has zero require edges into plugins/ or harness/project/ and no plugin requires another plugin's source namespaces

  Rule: Pi-side sandboxing and host-credential tools compose as orthogonal Pi extensions

    @simplify-003
    Scenario: Plain-TS Pi extensions compose via native -e flags without pi-builder-extension or Squint duplication
      Given plugins/pi-sandbox/pi-docker-extension.ts and plugins/codescene-health/codescene-tool.ts
      When Pi loads the Docker sandbox extension alone or composed with the CodeScene tool via -e flags
      Then provider API keys and CS_ACCESS_TOKEN stay on the host while file and shell tools are fenced inside the --network none container or mounted room
      And pi-builder-extension.ts and the Squint docker-common/docker-vm .cljs/.mjs double-layer are removed
      And plugins/pi-durable-runner/pi-extension.ts remains strictly optional with zero core dependency

  Rule: Core schemas and agent instructions live in core independent of pi-durable

    @simplify-004
    Scenario: Shared schemas and instructions live under harness/schemas and harness/instructions
      Given JSON schemas in harness/schemas/ and instructions in harness/instructions/
      When core contract checks, grading-room validation, and side-repo workflows run with harness/pi-durable/ absent
      Then all schema digest pins and contract validations succeed without referencing harness/pi-durable/

  Rule: Executable verification and code health cover both core and extracted plugins

    @simplify-005
    Scenario: Core spec runs standalone while per-plugin tests, static analysis, and CodeScene 10.00/10.00 cover extracted code
      Given core scenarios in harness/specs/cycle.spec.feature and extracted plugin suites under plugins/*/spec.feature and plugins/*/test.sh
      When bin/loyly-clj spec runs without plugins/ and plugin test suites run alongside bin/loyly-clj analyze
      Then core spec passes standalone and combined core + plugin suites preserve behavioral equivalence across the baseline
      And every moved or modified .clj, .cljc, and .ts file preserves a CodeScene score of 10.00/10.00
