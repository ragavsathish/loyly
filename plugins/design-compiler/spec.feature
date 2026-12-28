Feature: Design compiler cut exporter plugin over Allure 3 attachments

  Rule: Design compiler cuts emit Level 2 design and oracle outputs as standard Allure 3 results and canonical UUID attachments

    @cycle-037
    Scenario: Design compiler cut exporter emits three schema-valid Allure 3 results and canonical UUID attachments into grader-oracle and optional --allure-out with zero host path leaks
      Given a compiled design evidence directory containing openapi.json, Mermaid diagrams, otel-traces.json, oracle-traces.jsonl and manifest.json
      When plugins/design-compiler/export-design-cut.bb runs with --out and --allure-out
      Then three schema-valid Allure 3 results (api-spec, formal-verification and tracing) and all canonical UUID attachments exist in both grader-oracle/allure-results and --allure-out
      And emitted manifests and Allure results contain zero host home path leaks
