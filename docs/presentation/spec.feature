@loyly-3d-presentation
Feature: Löyly Interactive 3D Architecture Presentation
  As the Löyly author presenting the clean 7-commit architecture to reviewers and peers
  I want a self-contained, studio-grade interactive 3D architectural presentation of the Löyly Software Foundry
  So that anyone can fly through all 7 architectural chapters offline, orbit the 3D foundry freely during Q&A, explode the OCI 1.1 provenance layers, and inspect verified metrics without external CDN dependencies.

  @item-pres-001
  Scenario: Presentation covers all 7 Löyly architectural chapters with verified metrics
    Given the presentation is loaded in a browser
    When the presenter navigates through chapters 1 to 7
    Then each chapter displays its unique badge, commit reference, title, description, metric cards, and bullet points
    And the chapters cover Overview (47/47 specs, 114/114 oracle, 8/8 suites), Discovery & Spec Firewall, Open-Standard DNA (23 items, W3C DTCG), loyly-clj & Formal Examiner (81 namespaces, I1-I13, C1-C5), Pi Durable & Air-Gapped Sandboxes, Allure 3 & HiBayES Posterior (Cycles 02-11), and OCI 1.1 + 3-Layer Provenance (--require-sessions)

  @item-pres-002
  Scenario: Interactive Three.js WebGL 3D canvas renders spatial stations with PBR lighting, smooth fly-through, OrbitControls, zoom, and reset
    Given the presentation is open on desktop viewport with WebGL enabled
    Then a full-viewport Three.js WebGL canvas renders non-uniform lit 3D geometry across the architectural stations
    When the user drags across the canvas to orbit, scrolls to zoom, and clicks Reset (or presses R)
    Then the camera responds smoothly without throwing console or page errors

  @item-pres-003
  Scenario: Explode Layers and Auto-Orbit controls operate interactively and auto-explode on Chapter 7
    Given the presentation is open on Chapter 1
    When the user toggles Auto-Orbit (button or key O) and Explode (button or key E)
    Then the control readouts reflect the toggled ON/OFF states cleanly
    When the user navigates to Chapter 7 (OCI 1.1 Provenance)
    Then Explode mode automatically activates to separate the OCI runtime image and 3-layer referrer blobs

  @item-pres-004
  Scenario: Keyboard shortcuts and Speaker Notes drawer support live presentation delivery
    Given the presentation is loaded
    When the presenter presses ArrowRight, ArrowLeft, and number keys 1 through 7
    Then the active chapter and visible title update accordingly
    When the presenter toggles Speaker Notes (button or key N)
    Then the chapter-specific talking points drawer becomes visible and hides cleanly when toggled again

  @item-pres-005
  Scenario: Presentation renders cleanly across Desktop (1320x840) and Mobile (390x844) with zero runtime errors
    Given the presentation is opened on Desktop (1320x840) and Mobile (390x844) viewports
    Then all primary navigation controls and the active chapter card are visible without broken layout
    And zero console errors and zero uncaught page errors occur across all 7 chapters

  @item-pres-006
  Scenario: Presentation is 100% self-contained offline with Three.js bundled in-file, zero external network dependencies, and strictly under 2 MB
    Given all external network requests are blocked in the browser
    When the presentation HTML file is opened offline
    Then the full Three.js 3D scene, typography, layout, and interactive controls render completely with zero failed required assets
    And the built single-file HTML size is strictly under 2 MB
