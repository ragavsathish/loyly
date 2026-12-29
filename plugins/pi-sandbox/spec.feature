Feature: Orthogonal plain-TS Pi sandbox extensions

  Rule: Pi-side sandboxing and host-credential tools compose via native -e flags without pi-builder-extension or Squint duplication

    @simplify-003
    Scenario: Plain-TS Pi extensions compose via native -e flags without pi-builder-extension or Squint duplication
      Given plugins/pi-sandbox/pi-docker-extension.ts and plugins/codescene-health/codescene-tool.ts
      When Pi loads the Docker sandbox extension alone or composed with the CodeScene tool via -e flags
      Then provider API keys and CS_ACCESS_TOKEN stay on the host while file and shell tools are fenced inside the --network none container or mounted room
      And pi-builder-extension.ts and the Squint docker-common/docker-vm .cljs/.mjs double-layer are removed
      And plugins/pi-durable-runner/pi-extension.ts remains strictly optional with zero core dependency
