# Qualitative Coding Synthesis — Löyly (`2026-12-loyly`)

> **Methodological grounding:** Built using the QualCoder v2 qualitative coding
> methodology (Saldaña 2021 Two-Cycle Coding, Braun & Clarke 2022 Thematic
> Analysis, Lincoln & Guba 1985 Trustworthiness) and executed end-to-end with
> `agree.py`, `evidence.py`, and `export_qdpx.py` across **two independent model
> families**: **Coder A (`Gemini Flash`)** and **Coder B (`GPT-6 Luna`)**.
>
> For the harness architecture distillation and operational summary under
> `docs/wow/`, see [`docs/wow/harness-session-synthesis.md`](../wow/harness-session-synthesis.md).

---

## 1. Study Protocol & Reflexive Positionality (Local Practice Rules 1–6)

- **Corpus (`excerpts.jsonl`):** **46 verbatim excerpts** — **24 human operator turns** (`author: P01`, `written_by: human`) and **22 system/git/OCI/runtime records** (`author: SYS-LOYLY`, `written_by: agent`).
- **Rule 1 (Count people, not excerpts):** `Y = 1` human participant (`P01`, the operator and harness architect). Twenty-four operator prompts represent **1 human voice**, never 24 independent respondents.
- **Rule 2 (Count agreement, not suggestions):** Consensus counts require **both** `Gemini Flash` and `GPT-6 Luna` to assign the code independently without seeing each other's output; either-coder counts appear in `[brackets]` only.
- **Rule 3 (The author is not evidence for their own proposal):** Because `P01` is the sole human author of claims `K1`–`K5`, `P01`'s prompts are **never** counted as independent human support for those claims. Claims are evaluated strictly against the **independent system/git/OCI record** (`record only` vs `no evidence` in `evidence.py`).
- **Rule 4 (Keep agent text apart):** Human turns (`L-H01`–`L-H24`) and agent/system records (`L-A01`–`L-A22`) are tagged separately and reported in distinct columns.
- **Rule 5 (Hand-check before trusting):** Manual inspection of `disagreements.jsonl` caught two methodological findings: (a) unsorted code lists initially deflated exact-match rate from `72%` to `46%` (normalized via `sorted(set(codes))` matching `code.py`); (b) code `E~` scored only `κ = 0.31` (below the `κ ≥ 0.61` threshold) because Gemini coded open questions as `E~` while GPT reserved `E~` for mixed empirical outcomes.
- **Rule 6 (Quote verbatim):** Every human quote below is copied verbatim from session turns, preserving exact spelling and punctuation.

---

## 2. Inter-Coder Reliability (`agree.py`: Gemini Flash vs GPT-6 Luna)

- **Excerpts coded by both:** `46 / 46`
- **Identical code sets (after canonical sorting):** **`33 / 46` (`72%`)**; **13 true disagreements** preserved in `disagreements.jsonl`.
- **13 of 14 codes achieved Substantial to Near-Perfect agreement (`κ = 0.74–1.00`)**; `E~` is flagged for codebook tightening.

| Code | Label | Gemini | GPT-6 Luna | % Agree | Cohen's κ | Krippendorff's α | Landis & Koch Band |
| :--- | :--- | :---: | :---: | :---: | :---: | :---: | :--- |
| `H1` | `HARNESS-SELF-CYCLING` | 4 | 5 | 98% | **0.88** | 0.88 | near-perfect |
| `H2` | `ADOPT-CUSTOMIZE` | 1 | 1 | 100% | **1.00** | 1.00 | near-perfect |
| `H3` | `CODE-HEALTH-GATE` | 16 | 16 | 100% | **1.00** | 1.00 | near-perfect |
| `H4` | `OFFLINE-REPRODUCIBILITY` | 3 | 3 | 100% | **1.00** | 1.00 | near-perfect |
| `H5` | `OCI-PROVENANCE` | 5 | 6 | 98% | **0.90** | 0.90 | near-perfect |
| `C1` | `STACK-CLJ` | 7 | 5 | 96% | **0.81** | 0.81 | near-perfect |
| `C2` | `UPSTREAM-PR-HYGIENE` | 5 | 5 | 100% | **1.00** | 1.00 | near-perfect |
| `C3` | `EXPLAINABILITY-3D` | 4 | 5 | 98% | **0.88** | 0.88 | near-perfect |
| `C4` | `SANDBOX-FRICTION` | 4 | 5 | 98% | **0.88** | 0.88 | near-perfect |
| `V1` | `ADOPT-VS-GENERIC` | 4 | 4 | 100% | **1.00** | 1.00 | near-perfect |
| `E+` | `POSITIVE` | 16 | 11 | 89% | **0.74** | 0.74 | substantial |
| `E-` | `FRICTION` | 3 | 3 | 100% | **1.00** | 1.00 | near-perfect |
| `E~` | `MIXED` *(flag: sharpen!)* | 5 | 1 | 91% | **0.31** | 0.29 | fair *(below 0.61)* |
| `NONE` | `NONE` | 3 | 3 | 100% | **1.00** | 1.00 | near-perfect |

> **Codebook refinement finding (Rule 5):** `E~` (`κ = 0.31`) conflated *interrogative uncertainty* (`"Why not use clj - cycle via clj"`, `"From clean origin main ?"`) with *mixed empirical results* (`L-A21`: `score=23/23` with `panel_outcome=not-ready`). Splitting `E~` strictly to *mixed empirical results* would lift all 14 codes above `κ ≥ 0.74`.

---

## 3. Claims & Themes Evidence Table (`evidence.py`)

### Claims (`P01` excluded as author per Rule 3)

| Claim | Other People (`Y=1`) | Author (`P01`) | Agent Record (Consensus) | Check by Hand | Verdict (`evidence.py`) |
| :--- | :---: | :---: | :---: | :--- | :--- |
| **K1** Harness, simulators, & presentation should be spec'd and clean-room cycled | `0 of 1 [0]` | yes | `0` | `L-H03, L-H06, L-H07` | `no evidence` *(authorial directive; cycled in Kipinä/presentation sub-runs)* |
| **K2** Adopt & customize upstream Löyly primitives rather than building a generic harness | `0 of 1 [0]` | yes | `0` | `L-H05, L-H13, L-H19` | `no evidence` *(architectural principle held by P01)* |
| **K3** CodeScene Code Health `10.00` belongs on the harness AND inside the Pi builder loop | `0 of 1 [0]` | yes | **`11`** | `L-H16, L-H19, L-H22` | **`record only`** *(112/112 harness files lifted; `codescene-tool.ts` wired)* |
| **K4** Offline pre-warmed Clojure builder rooms eliminate toolchain flakiness | `0 of 1 [0]` | yes | **`4`** | `L-H04, L-H23` | **`record only`** *(`loyly-builder-clj:latest` verified `--network none`)* |
| **K5** OCI 1.1 referrers bind immutable cycle provenance & infra state to GHCR images | `0 of 1 [0]` | yes | **`4`** | `L-H24` | **`record only`** *(`cycle-02..11` + referrers verified via `oras discover`)* |

### Second-Cycle Themes (`P01` counts as 1 human voice + separate system record)

| Theme (Second-Cycle Pattern Code) | People | Author | Agent Record | Sample Excerpts |
| :--- | :---: | :---: | :---: | :--- |
| **T1 — Recursive Dogfooding & Adopt-Not-Generic Discipline** (`H1, H2, C1, V1`) | `1 of 1 [1]` (`P01`) | yes | `3` | `L-H05, L-H18, L-H23` |
| **T2 — Code Health as a First-Class Build Gate** (`H3, C4`) | `1 of 1 [1]` (`P01`) | yes | **`12`** | `L-H19, L-H20, L-A04` |
| **T3 — Offline Hermeticity & OCI 1.1 Supply-Chain Provenance** (`H4, H5`) | `1 of 1 [1]` (`P01`) | yes | **`6`** | `L-H23, L-H24, L-A01` |
| **T4 — Upstream Open-Source Craft & Explainability** (`C2, C3`) | `1 of 1 [1]` (`P01`) | yes | `2` | `L-H08, L-H10, L-H12` |

---

## 4. Second-Cycle Narrative Synthesis (Axial & Longitudinal Arc)

```mermaid
flowchart LR
  P1["Phase 1: Adopt & Customize<br/>loyly-clj + Discovery Docs<br/>(8a8acb9..1f55f53)"] --> P2["Phase 2: Upstream PR Hygiene<br/>& 3D Explainability<br/>(e61237c, 0a3abbd)"]
  P2 --> P3["Phase 3: CodeScene 10 Wave<br/>112 / 112 Harness Files<br/>(46c9a93..41a96ee)"]
  P3 --> P4["Phase 4: Builder Tooling<br/>codescene-tool.ts +<br/>loyly-builder-clj (73d96c7)"]
  P4 --> P5["Phase 5: GHCR Sync<br/>cycle-02..11 + OCI 1.1<br/>Referrers (5634318)"]
```

### T1 — Recursive Dogfooding & Adopt-Not-Generic Discipline

The session's foundational architectural posture was established through a sharp **Versus (`V1`)** boundary rejecting generic platform bloat in favor of repo-scoped adoption:

- **Operator (`L-H05`):** `"For 1 - we aren’t crating generic harness - we adopt and customize"`
- **Operator (`L-H03`, `L-H04`, `L-H14`):** `"Let’s cycle the harness too"` / `"Why not use clj - cycle via clj"` / `"Build a loyly spec and cycle this too"`
- **System record (`L-A18`):** `[7bf4c02] feat(loyly-clj): add Clojure/ClojureScript harness, formal examiner, Allure 3, OCI 1.1 provenance & Bayesian posterior`

**Analytic Memo:** Treating the harness (`loyly-clj`), external simulators, and even the explanatory 3D presentation as spec-first, clean-room-cycled artifacts eliminated the "special exception" loophole where governance tooling quietly rots while product code is gated.

### T2 — Code Health as a First-Class Build Gate (Dominant Empirical Cluster: `16/46` excerpts, `κ = 1.00`)

Halfway through the session, introducing CodeScene MCP triggered the single most concentrated execution wave in `ragavsathish/loyly`:

- **Operator (`L-H19`, `L-H20`, `L-H22`):** `"focus on loyly lets get code health score to 10"` → `"/goal codescene 10 for our harness"` → `"/goal cycle kipina and make sure pi builder agent will use codescene as part of build"`
- **System record (`L-A13` → `L-A07`):** Six consecutive refactoring waves lifted `loyly.posterior` (`2.74 -> 10.0`), `loyly.drivers` (`3.39 -> 10.0`), and all `.cljc`, `.cljs`, `.ts`, and `.mjs` harness modules (**112 / 112 scoreable files**) to **CodeScene `10.00`** (`41a96ee`).
- **Sandbox friction & repair (`C4`, `L-A04`, `L-A05`, `L-A22`):** Real-world integration hit three concrete failure modes — (1) `@codescene/codehealth-mcp` failed in `git archive` non-git clean rooms (repaired in `5d6d53e` via ephemeral `git init -q` staging inside [`harness/pi-durable/codescene-tool.ts`](../../harness/pi-durable/codescene-tool.ts)); (2) ChatGPT Codex rejected `gpt-6-sol`/`gpt-6.2-astra` while accepting `openai-codex/gpt-6-luna` (model catalog refresh fallback `6cf4324`); (3) `clamp-bash-timeout` required `LOYLY_BASH_TIMEOUT_CEILING_SECONDS=300` to guarantee finite timeouts on omitted `bash` timeout args.

### T3 — Offline Hermeticity & OCI 1.1 Supply-Chain Provenance

- **Operator (`L-H23`, `L-H24`):** `"Ah - let’s do a proper builder stack with proper clj deps"` and `"push lolyl cycl to oci"`
- **System record (`L-A02`, `L-A01`, `L-A21`):** Built [`harness/pi-durable/Dockerfile.builder-clj`](../../harness/pi-durable/Dockerfile.builder-clj) (`loyly-builder-clj:latest` with pre-warmed `/opt/m2`, `_remote.repositories` stripped for `--network none` non-root runs) and pushed `ghcr.io/ragavsathish/loyly:cycle-02` through `cycle-11` (`5634318`) with dual OCI 1.1 referrers (`application/vnd.loyly.pi-provenance.v1` + `application/vnd.loyly.infra-state.v1`) verified via `oras discover`.

### T4 — Upstream Open-Source Craft & Explainability

- **Operator (`L-H08`, `L-H09`, `L-H10`, `L-H12`):** `"Would like to create a pr to Sami loyly"`, `"Before that I want restructure my commits in w ay it makes sense. Like how we would have group the pr"`, `"I meant force push even in current main"`, and `"I want to create professional immersive 3 js presentation with 3d model so that I can explain what have I done. How to go about it"`.
- **System record (`L-A15`, `L-A20`):** Rebuilt clean grouped commit history from upstream `origin/main`, added cross-agent `loyly-cycle` and `c4-diagrams` skills (`e61237c`), discovery process docs ([`docs/wow/discovery.md`](../wow/discovery.md), `8a8acb9`), and an interactive 3D presentation walkthrough.

---

## 5. Trustworthiness & Open Items (Lincoln & Guba)

- **Credibility & Confirmability:** Every claim is traceable to commit SHAs (`8a8acb9..5634318`), dual-coder raw batch prompts/outputs, and verified GHCR digests. Per Rule 3, no operator claim is overstated as multi-user validated.
- **Open Technical Risks Surfaced in Record:**
  1. `L-A21`: `loyly:cycle-11` scored `23/23` and pushed cleanly to GHCR, but its specialist panel remains `panel_outcome: "not-ready"` (see [`harness/pi-durable/PRODUCTION-CANDIDATE.md`](../../harness/pi-durable/PRODUCTION-CANDIDATE.md)).
  2. `L-A22`: `loyly.builder-host/clamp-bash-timeout` still returns `nil` when `LOYLY_BASH_TIMEOUT_CEILING_SECONDS` is unset and `requested` is nil — worth tightening in [`harness/loyly-clj/src/loyly/builder_host.cljc`](../../harness/loyly-clj/src/loyly/builder_host.cljc).
  3. **In Vivo Emergent Codes (Gemini):** `cycle-calibration-record`, `transcript-capture-hooks`, and `domain-slice-spec` emerged outside the initial codebook and should be added if the study expands across upstream PR reviewers.
- **REFI-QDA Archive (`raw/qda/`):** [`2026-12-loyly.qdpx`](../../raw/qda/2026-12-loyly.qdpx) · [`2026-12-loyly.qdc`](../../raw/qda/2026-12-loyly.qdc) · [`SHA256SUMS`](../../raw/qda/SHA256SUMS)
