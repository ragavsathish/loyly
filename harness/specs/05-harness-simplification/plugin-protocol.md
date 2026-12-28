# Plain-File Contracts & Pi Extension Composition

Cites: `harness/specs/05-harness-simplification/plan.md`, `raw/run/2026-12-28-simple-made-easy-and-pi-extensions.md`, `plugins/README.md`.

---

## 1. Design Principle: Plain Files + Native Pi `-e` (No In-Core Dispatcher)

Under Rich Hickey's *Simple Made Easy*, Core does **not** implement a plugin registry, command router, static plugin hint map, or organism RPC protocol. Composition happens through two existing, open mechanisms:

1. **Plain versioned files on disk** inside a cycle directory (`checklist.json`, `verdicts.json`, `scores.json`, `score-receipt.json`, `allure-results/*.json`, `code-health.json`, `oci.json`, `posterior.json`).
2. **Pi's native extension flags (`pi -e <ext1> -e <ext2>`)** for Pi-side physical sandboxing and host-credential tools.

Core stays **agent-agnostic** (~700 LOC `bb`): Pi, Claude Code, Antigravity, or a human can run the exact same cycle over the exact same files on disk.

---

## 2. Plain-File Disk Handoff Matrix

| Boundary | Producer | Consumer | Canonical File(s) on Disk |
| --- | --- | --- | --- |
| Checklist & pins | Core (`SHARED` `harness/*.clj` + slim `bb` `--root` helper, `live_contract`) | Any agent / runner, `senses-allure`, `oci-supply-chain`, `bayesian-posterior` | `checklist.json`, `live-run.json`, `harness/schemas/*.schema.json`, `harness/instructions/*.md` |
| Agent build & grading | Any agent (`pi -e ...`, Claude Code, Antigravity, or optional `plugins/pi-durable-runner/`) | Core (`grading_room`, slim `score`, `audit_evidence`) | `verdicts.json`, `surprises.json`, `session.json` |
| Scoring & receipt | Core (`score`, `score_receipt`) | `oci-supply-chain`, `bayesian-posterior`, `senses-allure` | `scores.json`, `score-input.json`, `score-receipt.json` |
| Organism checks | Standalone project scripts (`harness/project/<id>/`, e.g. Sauna `01-011` check, `awp-v2/probes-to-allure.clj`) | Core (`score`, `audit_evidence`), `senses-allure` | `verdicts.json`, `allure-results/*.json` |
| Telemetry, diagrams & UI | `senses-allure`, `design-compiler`, Allure 3 native Mermaid (`application/vnd.allure.diagrams.mermaid`), `pi --export` | Operator, `bayesian-posterior`, Pi Roam (`pi-roam-cycle-viewer`) | `allure-results/*.json`, `openapi.json`, `*.mmd`, exported session `.html` |
| Code health gate | `plugins/codescene-health/` (`codescene-tool.ts` or CLI) | Core (`audit_evidence`), `senses-allure` | `code-health.json` (`loyly.code-health.v1`) |
| Qualitative study | `plugins/qualitative-qda/` | `oci-supply-chain` (via plain files/CLI) | `study.qdpx`, `study.qdc`, `icr-summary.json`, `oci-study-referrer.json` |
| Supply chain seal | `plugins/oci-supply-chain/` (`bin/loyly-oci-scan`, `bin/loyly-hook-capture`) | Core audit, `senses-allure`, Operator | `oci.json` (`loyly.cycle-oci.v1`), `oci-scan.sarif.json`, `allure-results/*.json` |

---

## 3. Orthogonal Pi Extensions (`pi -e` Composition)

Pi already provides à la carte extension composition. Keep only the two extensions that enforce real host/container security boundaries — both as clean plain TypeScript with zero Squint `.cljs` → `.mjs` double-compile layer:

```sh
# Minimal fenced Pi session (keys on host, tools in --network none Docker):
pi -e plugins/pi-sandbox/pi-docker-extension.ts --docker-image <image> --docker-network none

# Opt-in host-fenced CodeScene review tool composed alongside the sandbox:
pi -e plugins/pi-sandbox/pi-docker-extension.ts \
   -e plugins/codescene-health/codescene-tool.ts
```

### 3.1 `plugins/pi-sandbox/pi-docker-extension.ts` (~250 LOC plain TS)
- **Boundary:** Provider API keys stay on the host; built-in file and shell tools (`read`, `write`, `edit`, `bash`, `grep`, `find`, `ls`) execute inside an isolated `--network none` Docker container (or optional `gondolin-vm.ts` sibling).
- **Simplification:** Replaces the 1,139 LOC Squint double-layer (`docker-common.cljs`/`.mjs` + `docker-vm.cljs`/`.mjs`) with direct plain TypeScript over `@earendil-works/pi-env`.

### 3.2 `plugins/codescene-health/codescene-tool.ts` (~200 LOC plain TS)
- **Boundary:** `CS_ACCESS_TOKEN` stays on the host; `resolveRoomFile` jails every requested `file_path` strictly inside the mounted room directory and emits/validates `code-health.json`.
- **Simplification:** Unwrapped from `pi-builder-extension.ts` so it is loaded opt-in via `-e` rather than hardcoded into every builder session.

### 3.3 Deleted / Optional Pi Artifacts
- **Delete `pi-builder-extension.ts` (345 LOC) & `loyly.builder-host`:** Complected middleman duplicating remote tool routing, hardcoding `codescene-tool.ts`, and implementing model-babysitting heuristics (timeout clamping, continuation retries, steer-inbox polling).
- **Optional `plugins/pi-durable-runner/pi-extension.ts` (188 LOC):** Crash-resumable 5-task SQLite state machine (`Builder/Gate/Grade/Panel/Cycle`) kept strictly optional for multi-hour overnight runs or Pi Roam. Core never imports or requires it.
- **Optional `plugins/pi-sandbox/loyly-pi-extension.ts` (~50 LOC, if desired):** Thin interactive slash commands (`/loyly-check`, `/loyly-score`) shelling out to the `bb` Core — zero domain logic inside the extension.

---

## 4. Standalone Plugin Layout (`plugins/<id>/`)

Each plugin is self-contained and invokable directly without any Core dispatcher:

- `plugins/<id>/plugin.json` — human/catalog metadata (`schema: "loyly.plugin.v1"`, `id`, `summary`, `reads`, `writes`).
- `plugins/<id>/bin/*` (or Pi extension `.ts`) — direct executable entrypoints accepting `--root <repo>` and plain file paths.
- `plugins/<id>/spec.feature` & `plugins/<id>/test.sh` — self-contained acceptance tests for that plugin's scenarios.
- `scripts/analyze.clj` + CodeScene (`10.00/10.00`) cover both Core `bb` namespaces and any Clojure/TypeScript files under `plugins/<id>/`.
