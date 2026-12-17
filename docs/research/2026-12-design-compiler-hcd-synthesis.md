# Synthesis: Human-Centered Clean-Room Architecture (ISO 9241-210) & `plugins/design-compiler/`

> **Core Breakthrough:** Ash Framework is **not** a stack-free specification language, and it compiles only the **domain/logic half** of design—never the **human/interaction design** half and never **runtime physics**. Inside Löyly's full **Human-Centered Design (HCD / ISO 9241-210)** loop, constraining Ash to `Ash.DataLayer.Ets` inside [`plugins/design-compiler/ash/`](../../plugins/design-compiler/ash/) pairs machine-checked domain design (`openapi.json`, Mermaid state/policy charts, OTLP traces) alongside human interaction design (`ux-goldens`, `affordances.yaml`, W3C DTCG tokens, WebMCP)—proving domain consistency *before any clean-room build cycle spends LLM tokens*.

![Löyly Human-Centered Clean-Room Architecture (ISO 9241-210 + Design Compiler)](../wow/diagrams/three-level-spec-design-cycle.jpg)

---

## 1. The Complete Human-Centered 4-Tier Loop (ISO 9241-210)

Connecting our Ash design-compiler architecture to Löyly's existing discovery and UX layers ([`docs/wow/discovery.md`](../wow/discovery.md), [`plugins/qualitative-qda/`](../../plugins/qualitative-qda/README.md), [`plugins/senses-allure/`](../../plugins/senses-allure/README.md)) yields a closed **ISO 9241-210** loop:

| Tier | ISO 9241-210 Phase | Artifacts & Location | Stack-Free? | Primary Responsibility |
| --- | --- | --- | :---: | --- |
| **Level 0 — HCD Discovery** | **1. Understand & specify context of use** | `raw/interviews/`, `raw/ux-goldens/`, `raw/sources/` + [`plugins/qualitative-qda/`](../../plugins/qualitative-qda/README.md) (REFI-QDA + dual-coder Cohen's κ ICR gate) | **Yes** | Grounds every requirement in immutable, source-cited human evidence before writing specs. |
| **Level 1 — Stack-Free Spec** | **2. Specify user & domain requirements** | `docs/wiki/`, Event Modeling, **Gherkin (`spec.feature`)**, **Allium 3 (`allium/*.allium` surfaces & guarantees)**, `affordances.yaml` | **Yes** | **What & Why.** Domain invariants, user surfaces, acceptance scenarios, and human refusal expectations with zero language, framework, or DB leakage. |
| **Level 2 — Dual Design** | **3. Produce design solutions** | • **Human / Interaction Design:** `raw/ux-goldens/`, `affordances.yaml`, W3C DTCG `tokens.json`, WebMCP<br>• **Domain Design Compiler ([`plugins/design-compiler/`](../../plugins/design-compiler/)):** Pure-Ash ETS compiling `openapi.json`, `diagrams/*.mmd`, `otel-traces.json`, `oracle-traces.jsonl`, Allure 3 | **UX: Yes<br>Ash Compiler: Elixir<br>Ash Outputs: Yes** | **Dual Verified Design.** Pairs visual/interaction ergonomics with compile-time SAT-verified policies, `AshStateMachine` transitions, and `StreamData` property checks *before any build runs*. |
| **Level 3 — Cycle & HCD Evaluation** | **4. Evaluate designs against user & runtime requirements** | Disposable **`impl/`** (TS, Clojure, Rust, Go, Elixir) + independent grader + **Blind Refusal Judge** + **WCAG 2.2 AA / Playwright** + **26 runtime probes** + **OCI 1.1** + **RDM** + user acceptance | **Target-Agnostic** | **Disposable Implementation & Dual Evaluation.** Verifies both real runtime physics (DB locks, clocks, chaos, latency) and human usability (blind refusal actionability, accessibility, user acceptance)—feeding findings back to **Level 0 / Level 1**. |

```mermaid
flowchart TD
  L0["Level 0: HCD Discovery (ISO 9241-210)\nraw/interviews · ux-goldens · plugins/qualitative-qda/"]
  L1["Level 1: Stack-Free Spec\nGherkin spec.feature · Allium 3 surfaces · affordances.yaml"]
  UX["Level 2A: Human / Interaction Design\nux-goldens · W3C DTCG tokens.json · WebMCP"]
  DC["Level 2B: Domain Design Compiler (Docker)\nplugins/design-compiler/ash/"]
  BD["builder-design/\n(openapi.json + 10 Mermaid .mmd)"]
  GO["grader-oracle/\n(140 OTLP spans + JSONL traces + 13 Allure 3)"]
  BLD["Level 3: Fresh Clean-Room Builder\n(disposable impl/ in any language)"]
  GRD["Level 3: Technical + HCD Evaluation\nGrader · Blind Refusal Judge · WCAG 2.2 AA · 26 Probes"]
  OCI["OCI 1.1 Bundle + RDM Report + User Acceptance"]

  L0 --> L1
  L1 --> UX
  L1 -->|"1-to-1 parity via check-purity.bb"| DC
  DC -->|"export-design-cut.bb"| BD
  DC -->|"export-design-cut.bb"| GO
  L1 --> BLD
  UX --> BLD
  BD --> BLD
  BLD -->|"disposable impl/"| GRD
  L1 --> GRD
  GO --> GRD
  GRD --> OCI
  OCI -. "HCD evaluation feedback loop" .-> L0
```

---

## 2. How Ash Complements Allium 3, Gherkin & HCD (Two Distinct Roles)

Ash (`ash-project/ash`, built on the Spark compile-time DSL compiler) approaches domain modeling from the **deterministic compiler side**, whereas Löyly approaches it from the **human-centered, stack-free specification & verification side** (also documented in [`open-source-alternatives.md`](open-source-alternatives.md)):

1. **Role A — Optional Level 2 Domain Design Compiler & Differential Oracle ([`plugins/design-compiler/ash/`](../../plugins/design-compiler/ash/)):**
   - Stays strictly outside `docs/plan/` so Core Löyly remains 100% stack-free.
   - Mirrors Slice 01 ([`booking-core.allium`](../plan/01-booking-core/allium/booking-core.allium)) and Slice 02 ([`slot-lifecycle.allium`](../plan/02-slot-lifecycle/allium/slot-lifecycle.allium)) 1-to-1 (`5` core entities, `11` rules).
   - Proves domain consistency statically (Spark + SAT policy verification via `:simple_sat`) and dynamically (`ExUnit` + `StreamData` property tests + 100-run concurrency races).
   - Emits 100% Elixir-free design documents and evidence artifacts for cross-language regeneration and grading.
2. **Role B — High-Leverage Disposable `impl/` Target (During a Normal Cycle):**
   - A fresh Elixir/Ash builder reads only the fenced spec + interaction design cut and emits an `AshPostgres` + `AshPhoenix` `impl/`.
   - Deterministic derivation eliminates LLM boilerplate while the generated app still faces Löyly's independent black-box grading, blind refusal judge, WCAG/Playwright checks, 26 runtime probes, and OCI 1.1 provenance chain.

### Division of Labor Across Artifacts

| Concern | HCD Discovery (`raw/` + `qda`) | Gherkin + Allium 3 + `affordances` | Interaction Design (`ux-goldens` + DTCG) | Pure-Ash ETS (`design-compiler/ash/`) | 26 Probes + Blind Judge |
| --- | :---: | :---: | :---: | :---: | :---: |
| Real user context & qualitative synthesis | **Primary** | Cites `raw/` | Grounded in `raw/` | No | Feeds back to `raw/` |
| Human acceptance scenarios & refusal prose | Evidence | **Primary** | UI copy/layout | No | **Blind Refusal Judge** |
| Stack-free domain entities, rules & invariants | Themes | **Primary** | No | Mirrors 1-to-1 | No |
| Visual ergonomics, DTCG tokens, WCAG a11y | Goldens | Affordances | **Primary** | **Cannot model** | **Playwright + axe-core** |
| Compile-time SAT policy & state-machine proof | No | No | No | **Primary** | `formal-verification` |
| Machine-readable HTTP contract (`openapi.json`) | No | No | No | **Primary** | `api-spec`, `tap-compare` |
| Executable property fuzzing before any build | No | No | No | **Primary** (`StreamData`) | `property-based`, `fuzz` |
| Live DB locks, crash recovery, wall clocks, load | No | Graded on `impl/` | No | **Cannot test** (ETS) | **Primary** |

---

## 3. Enforcing Design-Compiler Purity & Real Bugs Caught Live

To prevent the Ash plugin from drifting into a hidden application server, [`check-purity.bb`](../../plugins/design-compiler/check-purity.bb) (CodeScene `10.00 / 10.00`) enforces four rules statically without needing Elixir on the host:

1. **ETS-only persistence:** Every `Ash.Resource` must use `Ash.DataLayer.Ets`.
2. **Zero server or database plumbing:** Forbids `AshPostgres`, `AshPhoenix`, `AshGraphql`, `AshOban`, `Ecto.Query`, `Ecto.Repo`, `Phoenix`, `Plug.Router`, `Bandit`, and `Plug.Cowboy` (`AshJsonApi` is allowed strictly as a compile-time OpenAPI 3.0 projection).
3. **Zero inline escape hatches:** Forbids anonymous `change fn` / `validate fn` closures inside resource definitions.
4. **1-to-1 Allium 3 parity:** Parses `booking-core.allium` and `slot-lifecycle.allium` and verifies all `5` core entities and `11` rules are represented.

**Proof of Value — Real Edge Cases Caught Live During Construction:**
1. **Race-fixture invariant violation:** When running 100 consecutive races on [`StandingSlot`](../../plugins/design-compiler/ash/lib/loyly_oracle/booking_core/standing_slot.ex) with only 4 reused households, runs 5–100 legitimately refused all 4 households because [`SecondSlotRequiresFreeRoom`](../../plugins/design-compiler/ash/lib/loyly_oracle/booking_core/validations/second_slot_requires_free_room.ex) enforced that no household may take the last free slot as a second slot.
2. **Closed-day free-slot leak:** During canonical scenario export, a closed-day slot (`monday`, `status: :free`) caused `SecondSlotRequiresFreeRoom` to mistakenly believe another free slot remained. Tightening `SecondSlotRequiresFreeRoom` to count only open-weekday slots fixed a genuine domain subtlety before any `impl/` was ever built.

---

## 4. Stack-Free Evidence & The Clean-Room Fence Split

Running Ash's native introspection and tracing hooks ([`evidence_exporter.ex`](../../plugins/design-compiler/ash/lib/loyly_oracle/evidence_exporter.ex), [`otel_tracer.ex`](../../plugins/design-compiler/ash/lib/loyly_oracle/otel_tracer.ex)) inside Docker emits standard, language-neutral artifacts—then [`export-design-cut.bb`](../../plugins/design-compiler/export-design-cut.bb) (CodeScene `10.00 / 10.00`) partitions them across the Löyly clean-room fence:

### Side A — `builder-design/` (`loyly.level2-design-cut.v1`, 12 files, Builder-Safe)
Mounted alongside `docs/plan/` and Interaction Design (`ux-goldens`, `tokens.json`) when regenerating `impl/` in TypeScript, Clojure, Rust, Go, Python, or Elixir:
- `openapi.json` (`175.5 KB`) — Native OpenAPI 3.0 contract compiled via `AshJsonApi.OpenApi`
- `diagrams/*.mmd` (`10` files) — Ash-compiled Mermaid class, ER, `AshStateMachine` flowcharts, and SAT-verified `Ash.Policy` decision charts
- `design-manifest.json` — SHA-256 digest index

### Side B — `grader-oracle/` (`loyly.level2-oracle-cut.v1`, 17 files, Grader-Only)
Kept strictly **outside** the builder fence to prevent teaching-to-the-test:
- `otel-traces.json` (`207.4 KB`, `140` W3C OTLP spans) — Live spans from `Ash.Tracer` recording actions, validations, authorization checks (`authorization.run_checks`), and derived-view calculations
- `oracle-traces.jsonl` (`9` steps) — Language-neutral command/actor/input/outcome/derived-view vectors for cross-language differential replay
- `allure-results/*-result.json` (`13` files) — Allure 3 verdicts tagged `@item-01-001`..`@item-02-008`
- `manifest.json` & `design-manifest.json` — SHA-256 digest indexes

---

## 5. Design Artifacts vs. Runtime Physics & HCD Evaluation

**Level 2 Ash outputs are design/oracle artifacts, not runtime probes and not human usability tests.**

- **Probes Fed by Level 2 Domain Artifacts (Cross-Language):**
  - `api-spec` ← `openapi.json`
  - `property-based`, `fuzz`, `http-record-replay`, `tap-compare` ← `oracle-traces.jsonl` (+ live `StreamData` differential replay)
  - `logs`, `audit-trail` ← `otel-traces.json` span structure (PObserve / Tracetest pattern)
  - `formal-verification` ← `check-purity.bb` + Spark/SAT checks alongside Löyly's Malli examiner (`I1–I13`, `C1–C5`)
- **Runtime Physics & Human Evaluation That Ash ETS Can Never Replace:**
  - **Human usability & accessibility (HCD Phase 4):** Context-isolated **Blind Refusal Judge** (`@guarantee ClosedDayRefusalActionable`), Playwright + axe-core WCAG 2.2 AA accessibility probes, visual check against `raw/ux-goldens/`, and explicit human/user acceptance feeding learnings back into `raw/` and `docs/plan/`.
  - **Persistence & failure physics:** Real DB transaction isolation, locks, and crash recovery (`restore-verification`, `recovery-verification`, `chaos`).
  - **Time & operational physics:** Wall-clock deadline rollover via `libfaketime` (`@item-02-006..007`), `smoke`, `workload-health`, `service-latency`, `load`, `benchmark`, `performance`, `profiling`, `metrics`, `network-isolation`, `unit`, `coverage`, `mutation`, `lint`, `type-check`, and `loyly-oci-scan`.

---

## 6. Naming & Plugin Structure (`plugins/design-compiler/`)

Renamed from `plugins/ash-oracle/` to [`plugins/design-compiler/`](../../plugins/design-compiler/) with the Ash backend nested at [`plugins/design-compiler/ash/`](../../plugins/design-compiler/ash/):
- Mirrors the capability-first convention of [`plugins/bayesian-posterior/scicloj/`](../../plugins/bayesian-posterior/scicloj/).
- Accurately reflects both halves (compiled design document + executable oracle) while remaining explicitly scoped to the **domain/logic design** side of Level 2.
- Leaves clean room for sibling Level 2 backends (e.g., `plugins/design-compiler/quint/` or `plugins/design-compiler/p/`).

---

## 7. Verification Summary

| Check | Command | Result |
| --- | --- | --- |
| Elixir Docker Build | `docker build -t loyly-design-compiler-ash:latest plugins/design-compiler/ash` | **0 warnings, 0 errors** (`--warnings-as-errors`, Elixir 1.18 / OTP 27, Ash 3.42.1) |
| ExUnit + StreamData Suite | `docker run --rm loyly-design-compiler-ash:latest` | **`1 property, 8 tests, 0 failures`** (incl. 100-run races for Slice 01 & 02 + evidence export test) |
| Purity & Allium 3 Parity | `bb plugins/design-compiler/check-purity.bb` | **`ok: true`** (`19` `.ex` files, `0` violations, `5/5` entities, `11/11` rules) |
| Level 2 Fence Partition | `bb plugins/design-compiler/export-design-cut.bb --out <dir>` | **`ok: true`** (`builder_files: 12`, `grader_files: 17`, `140` OTLP spans) |
| CodeScene Health | `cs check` on `check-purity.bb` & `export-design-cut.bb` | **`10.00 / 10.00`** on both scripts |
| Plugin Manifests & Harness | `plugins/*/plugin.json` validation + `bash harness/check.sh --local` | **`8/8` manifests valid**; **`114 ok, 0 failed` (`harness OK`)** |

---

## 8. Open Design Decisions for Next Steps

1. **HTTP Wire Format (`JSON:API` vs. Plain REST JSON):** `AshJsonApi.OpenApi` gives `openapi.json` for free with zero custom schema code, but pins regenerated apps to JSON:API envelopes (`{"data": {"type": ..., "attributes": ...}}`). If non-Elixir builders (TS/Clojure/Rust/Go) should implement simpler plain-JSON REST endpoints, add a plain-JSON OpenAPI serializer reading `Ash.Resource.Info`.
2. **Pairing Level 2A (UX) + Level 2B (Ash) in `bin/loyly-cycle`:** Wire [`export-design-cut.bb`](../../plugins/design-compiler/export-design-cut.bb) alongside `ux-goldens` / `affordances.yaml` / DTCG `tokens.json` so both halves of Level 2 enter the fenced build cut cleanly while `grader-oracle/` is attached as an OCI 1.1 referrer.
3. **Formalizing the HCD Feedback Loop:** Decide whether post-cycle blind-refusal failures and human usability findings automatically append a checksummed note to `raw/interviews/` (closing the ISO 9241-210 loop back into Level 0).
4. **Additional Level 2 Backends:** Consider adding a symbolic/TLA+ backend (`plugins/design-compiler/quint/`) alongside `ash/` for temporal liveness proofs (`NoOrphanedNoticeSlots` over unbounded clock steps).
