Feature: Senses & Allure 3 visualization, probes, and Pi Roam viewer plugin

  Rule: Lifecycle measurement emitters produce schema-valid Allure results across lifecycles

    @cycle-022
    Scenario: Lifecycle measurement emitters produce schema-valid Allure results across pre-production, deploy, release and post-release
      Given a measurement result specification for pre-production, deploy, release or post-release with measured parameters and JSON attachments
      When the Allure result is built and written to disk
      Then the emitted JSON passes formal Allure lifecycle validation with canonical UUID attachment filenames

    @cycle-031-tmpfs
    Scenario: Read-only container probes mount mode 1777 tmpfs
      Given a read-only container invocation spec with extra writable data directories
      When the read-only container arguments are built
      Then tmpfs mounts for /tmp and extra directories enforce mode=1777 and parent traversal is refused

  Rule: Confidence & gap reporting reuses native Allure 3 primitives, live viewer redirects, and Pi Roam

    @cycle-034
    Scenario: Allure-first configuration enables native confidence charts, five path-safe pillar environments, blocker categories and a thin zero-CDN gap diff plugin
      Given the published Allure 3 configuration and thin gap-diff plugin under plugins/senses-allure/
      When evaluated against a multi-cycle ledger
      Then split-pane awesome, five pillar environments, blockers, blind spots and zero-CDN HTML emit cleanly

    @cycle-035
    Scenario: History replay synthesizes pre-Allure scores, normalizes non-excluded probe parameters with drift accounting, separates spec vs panel counts and renders zero-CDN inline schema previews
      Given a multi-cycle archive mixing pre-Allure and Allure-native cycles
      When history replay stages the cycles and builds the ledger and previews
      Then pre-Allure results, telemetry hygiene drift, and zero-CDN previews emit cleanly

    @cycle-036
    Scenario: Inline schema viewers emit decodable Mermaid Live pako links, Swagger UI and Editor redirects, JSON Crack YAML links and exported static artifacts with zero CDN loads
      Given Mermaid diagrams, OpenAPI, DTCG tokens, affordances, and a public static base URL
      When inline schema previews and static artifact exports are generated
      Then decodable Mermaid Live pako fragments and external viewer redirects emit with zero CDN loads

    @cycle-038
    Scenario: Pi Durable cycle visualizer extracts phase spines and multi-role transcript metrics for Allure 3 native Mermaid/HTML previews and the read-only Pi Roam plugin
      Given a cycle directory containing cycle-audit.sqlite, cycle-transcripts.sqlite and cycle receipts
      When loyly.pidurable-viz builds the Allure 3 Mermaid spine and dark/light HTML timeline and the Pi Roam cycle-viewer tests execute
      Then the Mermaid spine, zero-CDN HTML preview, and read-only Pi Roam tests all pass

    @loyly-cycle-005
    Scenario: Sensory runtime image pins Node by digest with Chromium and libfaketime, and worker instructions wire affordances and faketime
      Given harness/project/loyly/Dockerfile.senses, harness/instructions/, and plugins/senses-allure/panel-otel-instrumentation.mjs
      When the sensory contract is inspected
      Then Node is pinned by digest, affordances and faketime are documented, and OTel counts bookings and standing-slots
