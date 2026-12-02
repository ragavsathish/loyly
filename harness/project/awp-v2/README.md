# Adopting Löyly (All 6 Phases) on `agent-workload-platform-v2`

Side-repo adoption package for [`ragavsathish/agent-workload-platform-v2`](https://github.com/ragavsathish/agent-workload-platform-v2) — **zero footprint required inside the AWP v2 repo**.

AWP v2 already follows the Löyly repository layout (`raw/`, `docs/wiki/`, `docs/plan/`, `harness/verify.sh`, `impl/`), and has grown to **51 slices (`356` Gherkin scenarios)** across **5 bounded contexts** and **14 languages**. Running `loyly-clj` from this side repo brings all 6 phases + unified Allure 3 evidence + C4-scoped incremental loops to AWP v2 without regenerating all 51 slices on every change.

---

## Bounded Context Map ([`model.json`](model.json))

| Bounded Context (C4 Container) | Slices | Items | Primary Stack |
| :--- | :---: | :---: | :--- |
| **`grain-core`** | 17 (`01–04, 12–13, 25–26, 29–36, 54`) | 106 | Clojure / Grain CQRS / Pi durable broker |
| **`knowledge-orc`** | 11 (`07–10, 14, 16–21`) | 110 | Node / Pi agent / ORC relations / Song |
| **`k3d-ops-plane`** | 15 (`06, 11, 15, 22–23, 37, 39, 43–50`) | 96 | k3d / Flux / Semaphore / Ansible / Grafana |
| **`voice-sidecar`** | 5 (`05, 27, 51–53`) | 29 | Python / Pipecat / Tailnet / Voice UI routes |
| **`owner-client`** | 3 (`24, 28, 38`) | 15 | Flutter (Android/iOS/Web) / Edge assets |
| **Total** | **51 slices** | **356 items** | **0 unmapped** |

> **Repo Bloat Finding:** `20.8 MB` of AWP v2's `22.4 MB` disk footprint comes from 5 vendored single-file HTML bundles under `impl/runtime/products/voice-agent/apps/client/web/` (`excalidraw/mcp-app.html`, `mermaid/index.html`, `marp/marp.html`, `journal-review/main.html`, `trace-explainer/main.html`). Moving those out of git (or building them in Phase 4 OCI seal) shrinks the repo by **~90%**.

---

## All Phases (Module A Discovery + Phases 1–6, Side-Repo Commands)

Assume AWP v2 is checked out at `AWP=/path/to/agent-workload-platform-v2`:

### Phase 0 / Module A — `discovery` (`raw/` → `docs/wiki/`, Spec Firewall & Slice Grounding)
Before touching specs or code, audit the immutable source evidence (`raw/v1/`, `raw/orc/`) and stack-free domain wiki (`docs/wiki/`):
- **Immutable source evidence:** `shasum -a 256 -c raw/v1/SHA256SUMS` and `raw/orc/SHA256SUMS` (both verified green).
- **Spec firewall (`./harness/check-docs.sh`):** Catches implementation vocabulary leaking into `docs/wiki/` — currently **failing** on `docs/wiki/tailnet-owner-voice.md:7` (`Edge`, `Grain`).
- **Discovery-to-slice grounding (`probes-to-allure.clj`):** Checks that every slice under `docs/plan/` is grounded in `docs/wiki/index.md` — currently flags late-added slices (`39`, `43–50`, `52–54`, etc.) that bypassed `docs/wiki/`.

### Phase 1 — `prepare` (Stamp 356 Scenarios & Derive Pinned Checklist)
```sh
./bin/loyly-clj stamp --root "$AWP"
./bin/loyly-clj gen-checklist --root "$AWP" --out /tmp/awp-v2/checklist.json
```
*(Produces a 356-item SHA-256-bound checklist across all 51 slices, or pass `--slice 51-tailnet-owner-voice` to scope a single slice.)*

### Phase 2 — `build` & `gate` (Lean Daily Incremental Loop per Bounded Context)
- **Daily work (default):** Edit only the target bounded context (`grain-core`, `voice-sidecar`, `knowledge-orc`, `owner-client`, or `k3d-ops-plane`) and run its fast slice checks + `probes-to-allure.clj` instead of rebuilding all 51 slices.
- **Full local gate:** `(cd "$AWP" && ./harness/verify.sh)` (covers `check-docs.sh`, `raw/` SHA-256 manifests, `allium check specs`, Clojure Grain verifier, Flutter web/analyzer, pnpm, and Python `edge`/`broker` tests).
- **Clean-room slice cut (milestones):** `(cd "$AWP" && ./harness/fence.sh /tmp/awp-v2/clean-room)` to verify a bounded context's specs stand alone.

### Phase 3 — `grade` & `panel` (Unified Allure 3 Evidence Bus)
Emit schema-valid `allure-lifecycle-result.schema.json` results across AWP v2's gates and 6 qualification tracks:
```sh
bb harness/project/awp-v2/probes-to-allure.clj --root "$AWP" --out /tmp/awp-v2/allure-results
./harness/pi-durable/node_modules/.bin/allure generate /tmp/awp-v2/allure-results -o /tmp/awp-v2/allure-report
```
File scored verdicts per cycle with `bb harness/score.clj <CC> --verdicts <verdicts.json>` (sparse touched-slice verdicts for incremental runs; full 356-item or per-context cuts for clean-room milestones).

### Phase 4 — `seal` (Immutable OCI 1.1 Packaging + Provenance)
Seal the runnable AWP v2 release artifact + raw `/cycle/allure-results/` (never derived `allure-report/`) into an immutable OCI image with `pi-provenance` and Pulumi/k3d `infra-state` referrers:
```sh
./bin/loyly-clj cycle-oci build /tmp/awp-v2/oci-spec.json
./bin/loyly-clj cycle-oci attach-provenance /tmp/awp-v2/prov-spec.json
./bin/loyly-clj cycle-oci attach-infra-state /tmp/awp-v2/infra-state-spec.json
```

### Phase 5 — `ratify` (Primary Endpoint Sign-Off)
Review the 6 explicit qualification gates surfaced in Allure (`knowledge-quality`, `knowledge-continuity`, `relation-model-reliability`, `public-candidate`, `native-client`, `pr-soundtrack`). Promotion from v1 → v2 remains gated on explicit owner approval.

### Phase 6 — `audit` & C4 Bayesian Posterior (Where 356 Items Actually Pay Off!)
Once 2+ cycles are filed under `/tmp/awp-v2/cycles/`, run the C4 hierarchical Bayesian posterior + SBC check against [`model.json`](model.json) to rank which of the **5 bounded contexts** and **51 slices** have true spec gaps vs. single-run noise:
```sh
./bin/loyly-clj posterior --cycles-dir /tmp/awp-v2/cycles --model harness/project/awp-v2/model.json
./bin/loyly-clj posterior --cycles-dir /tmp/awp-v2/cycles --model harness/project/awp-v2/model.json --sbc
```
