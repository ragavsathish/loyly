# Raw Addendum — Design Compiler Allure-Native Attachments & External Live Viewer Redirects

Recorded: 2026-12-20
Scope: `plugins/design-compiler`, `plugins/senses-allure`, `harness/loyly-clj`
Status: Frozen immutable raw addendum (hashed in `raw/run/SHA256SUMS`)

## Verbatim Operator Directives

1. Design Compiler outputs as standard Allure 3 attachments (zero new schemas):
   > "We captured the design as part of oci ?"
   > "Desing compiler output"
   > "But allure schema should suppor that why invent ne w"
   > "Yes"

2. Playwright-style external static-site & live viewer redirects:
   > "Like playwright trace dev , use mermaid live redirection in case of Marmaid files same for swagger for open json - where possible use status site render redirection to get the details in case of yaml or mmd"

3. Spec completeness discipline:
   > "Did we spec all of this"
   > "Yes"

## Contracts Derived From These Directives

### C1 — Standard Allure 3 Attachment Emission for Design Compiler Cuts (`@cycle-037`)
- `plugins/design-compiler/export-design-cut.bb` MUST NOT invent a parallel result schema for Level 2 outputs.
- Every cut emits 3 schema-valid Allure 3 results (`api-spec`, `formal-verification`, `tracing`) carrying canonical UUID attachments (`openapi.json`, `diagrams/*.mmd`, `otel-traces.json`, `oracle-traces.jsonl`, `design-manifest.json`, `manifest.json`) into `grader-oracle/allure-results/` AND optional `--allure-out <dir>` for Cycle OCI sealing.
- Zero host-path (`/Users/`, `/home/`) leaks in emitted JSON or attachments.

### C2 — Playwright-Style Live Viewer Redirects & Static Artifact Export (`@cycle-036`)
- Inline zero-CDN schema previews (`inline_viewers.cljc`) keep their offline fallback while exposing user-clicked `<a target="_blank" rel="noopener noreferrer">` redirects (zero external `<script>` or `<link>` fetches on load):
  - Mermaid `.mmd` → `https://mermaid.live/edit#pako:<urlsafe-b64(zlib(json))>` and `https://mermaid.live/view#pako:...` (decodable without any server, plus raw `.mmd` static link when `--public-base-url` is set).
  - OpenAPI `openapi.json` → `https://petstore.swagger.io/?url=<encoded-static-url>` and `https://editor.swagger.io/?url=<encoded-static-url>` (plus JSON Crack & raw link).
  - YAML (`affordances.yaml`) & JSON (`tokens.json`, `code-health.json`) → `https://jsoncrack.com/editor?json=<encoded-static-url>` and raw static file link.
- `bin/loyly-clj measure history-replay` exports static artifact copies under `<out>/artifacts/` (`openapi.json`, `tokens.json`, `code-health.json`, `diagrams/*.mmd`, `affordances/<slice>-affordances.yaml`) so static hosts (such as GitHub Pages with `Access-Control-Allow-Origin: *`) serve every redirect target directly.
