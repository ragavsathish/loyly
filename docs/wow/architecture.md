# Living Organism Architecture: DNA, Disposable Cells, Schema-Interoperable Senses, and Bayesian Feedback

**Scope:** The Löyly living system and its clean-room cellular factory — how multimodal DNA is expressed into disposable slice cells, observed through schema-interoperable innate and organism-specific senses, and evaluated by a hierarchical Bayesian posterior.  
**Audience:** System architects, product owners, and coding agents evolving either the domain DNA or the verification factory.  
**Adoption:** Every layer below is **opt-in and standalone** (legacy or greenfield, in-repo or side-repo, any agent) — see the **[Adoption Decision Tree](adopt.md)**.

---

## 1. Core Metaphor & Vocabulary

| Layer | Role | Lifespan | Repository Location |
| --- | --- | --- | --- |
| **Organism** | The living system (Löyly) — enduring identity, users, live state, memory, senses, and evolution | **Stays alive continuously** | Repository root + GHCR `:cycle-NN` lineage |
| **DNA** | Stack-agnostic, multimodal source of truth pinned by `git SHA` (domain wiki, Gherkin traces, C4 plates, `affordances.yaml` + DTCG `tokens.json`, optional Event/Statechart/Concept models) | Evolves deliberately | `raw/`, `docs/wiki/`, `docs/plan/` |
| **Cell** | Disposable implementation (`impl/` → `:cycle-NN` OCI image) grown fresh per slice/tissue and replaced cleanly in circulation | **Disposable (cellular turnover)** | `impl/` (untracked) → `:cycle-NN` OCI |
| **Cellular Engine** | Universal deterministic factory core (`ω` pinned outside product plates by oracle goldens) | Shared across organisms | `harness/loyly-clj/`, `harness/pi-durable/` |
| **Innate Immunity** | Universal physics senses true for any service (coverage, mutation, fuzz, chaos, SIGKILL, latency, load, EROFS, `CapEff=0`, audit-trail) | Universal across cells | `loyly.probes.*` |
| **Organism Organs** | Domain-specific senses & runtimes belonging to the organism (UX affordance conformance, design-system bindings, slot-race protocol, OTel, blind refusal, guest clock) | Belongs to the **organism**, outlives any cell | `harness/project/<organism>/` |
| **Nerve Signal Bus** | Versioned schemas making both DNA models and sensory organs pluggable | Stable contracts | `checklist.json`, `panel-plan.schema.json`, `allure-lifecycle-result.schema.json`, `loyly.cycle-oci.v1` |
| **Bayesian Brain** | Hierarchical Dawid–Skene / IRT 3PL posterior separating spec gaps (`g_i`) from builder draws (`δ_t`) and calibrating organ reliability `(s, f)` | Runs post-cycle, strictly one-way | `bin/loyly-clj posterior` (`loyly.posterior`) |

---

## 2. C4 System Context

![Löyly C4 System Context](diagrams/c4-context.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/wow/diagrams/c4-context.mmd</code>, rendered via <code>mmdc</code>)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 44, 'rankSpacing': 72, 'padding': 18, 'wrappingWidth': 320}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff'}}}%%
flowchart LR
    OP(["`**Operator**
*[Person]*
Evolves DNA, approves SHA pins & promotes cells`"])

    FACTORY("`**Löyly Cellular Factory**
*[Software System]*
Fences DNA, grows disposable slice cell,
runs layered senses, scores & seals OCI`")

    DNA[("`**DNA Git Repo**
*[External System · Git]*
raw/, docs/wiki/, docs/plan/
specs, affordances & tokens`")]
    LLM("`**LLM Providers**
*[External System · HTTPS]*
Distinct models for builder,
grader & blind reviewer`")
    GHCR[("`**GHCR Registry**
*[External System · OCI 1.1]*
Immutable :cycle-NN images
& provenance referrers`")]

    OP -->|"Approves git SHA & pins"| FACTORY
    FACTORY -->|"Allure 3, diff & posterior"| OP
    OP -->|"Edits wiki, specs & affordances"| DNA

    FACTORY -->|"Reads fenced cut"| DNA
    FACTORY -->|"Calls distinct models"| LLM
    FACTORY -->|"Pushes :cycle-NN + referrers"| GHCR

    classDef person fill:#1e3a5f,stroke:#0f2440,color:#ffffff,stroke-width:2px
    classDef system fill:#1d4ed8,stroke:#1e40af,color:#ffffff,stroke-width:2px
    classDef external fill:#f1f5f9,stroke:#64748b,color:#0f172a,stroke-width:1.5px,stroke-dasharray:5 3

    class OP person
    class FACTORY system
    class DNA,LLM,GHCR external
```

</details>

---

## 3. C4 Container View (Schema Interoperability Bus)

![Löyly C4 Container View](diagrams/c4-containers.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/wow/diagrams/c4-containers.mmd</code>, rendered via <code>mmdc</code>)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'defaultRenderer': 'elk', 'nodeSpacing': 30, 'rankSpacing': 64, 'padding': 16, 'wrappingWidth': 260}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
    subgraph FACTORY["Clean-Room Cellular Factory  [Software System Boundary]"]
        direction LR

        BRAIN("`**Factory Brain**
*[Container · Clojure + Scicloj]*
LTS spine, fence, affordance check,
scorer, Bayesian posterior & Allure 3`")

        S_LEFT[("`**Left DNA Contract**
*[Schema · JSON / YAML]*
checklist.json · affordances.yaml
model.json (C4 plates)`")]

        RUNNER("`**Durable Agent Host**
*[Container · Pi SQLite + Squint]*
Fresh builder, independent grader
& blind reviewer in isolated rooms`")

        ORG("`**Organism Sensory Kit**
*[Container · harness/project/loyly/]*
Affordances, slot-race, OTel,
blind refusal & libfaketime clock`")

        PHYS("`**Innate Physics Senses**
*[Container · Docker + loyly.probes]*
26 domain-agnostic probes:
coverage, fuzz, chaos, load, EROFS`")

        CELL("`**Disposable Slice Cell**
*[Container · impl/ -> :cycle-NN]*
Clean-room app · read-only /app
--network none · uid 1000`")

        S_RIGHT[("`**Right Nerve Impulse**
*[Schema · Allure JSON]*
allure-lifecycle-result.schema.json
bound to candidate_sha256`")]

        SEAL("`**Sealer & Deployer**
*[Container · Pulumi + oras + gitleaks]*
Builds OCI, redacts SQLite/IaC
& attaches OCI 1.1 referrers`")

        S_OCI[("`**Fossil Record**
*[Store · OCI 1.1 Referrers]*
loyly.cycle-oci.v1
pi-provenance · infra-state`")]
    end

    BRAIN -->|"Fenced cut & DNA"| S_LEFT
    S_LEFT -->|"Drives build & grading"| RUNNER
    S_LEFT -->|"Configures organ checks"| ORG
    S_LEFT -->|"Targets physics suite"| PHYS

    RUNNER -->|"Grows & gates"| CELL
    ORG -->|"Observes affordances"| CELL
    PHYS -->|"Probes sealed image"| CELL

    RUNNER -->|"Emits grader & blind results"| S_RIGHT
    ORG -->|"Emits organism signals"| S_RIGHT
    PHYS -->|"Emits physics signals"| S_RIGHT

    BRAIN -.->|"Reads & folds into score / posterior"| S_RIGHT
    BRAIN -->|"Seals after score"| SEAL
    SEAL -->|"Archives cell & signals"| S_OCI

    classDef core fill:#eff6ff,stroke:#2563eb,color:#0f172a,stroke-width:2px
    classDef cell fill:#ecfdf5,stroke:#059669,color:#064e3b,stroke-width:2px
    classDef sense fill:#fffbeb,stroke:#d97706,color:#78350f,stroke-width:1.5px
    classDef schema fill:#f5f3ff,stroke:#7c3aed,color:#3b0764,stroke-width:1.5px
    classDef seal fill:#f1f5f9,stroke:#475569,color:#0f172a,stroke-width:1.5px

    class BRAIN,RUNNER core
    class CELL cell
    class PHYS,ORG sense
    class S_LEFT,S_RIGHT,S_OCI schema
    class SEAL seal
```

</details>

### Layered Evidence & Incremental Senses

Evidence is **layered**, never all-or-nothing in one go:

- **Start with domain-relevant senses:** You do not have to build every probe, panel worker, or telemetry hook upfront. Begin with the minimal senses that actually matter in your domain today (for example, black-box acceptance checks on core flows, or a single UX/usability probe).
- **Expand incrementally as the domain grows:** Because every sense speaks the same schema (`allure-lifecycle-result.schema.json`, bound to `candidate_sha256`), new organs plug in whenever a new slice or risk justifies them — e.g., adding a race probe when contention matters, a userspace clock actuator (`libfaketime`) when deadline rules enter the domain, Playwright affordance checks when UI complexity grows, or hardening/chaos/load probes as production nears.
- **Layer post-hoc without rewriting history:** New senses can even be layered onto an already-sealed cycle via `bin/loyly-panel-reassess`, `bin/loyly-clj measure run`, and additional OCI 1.1 referrers while leaving the original filed `scores.json` untouched.

---

## 4. Affordance Contracts: One UX Spec, Three Renderers, One Execute

Every regenerated cell is free to choose its stack, layout, and visual design within DTCG 2025.10 design tokens ([`docs/plan/tokens.json`](../plan/tokens.json)). What stays fixed is the framework-agnostic UX contract ([`docs/plan/01-booking-core/affordances.yaml`](../plan/01-booking-core/affordances.yaml), [`docs/plan/02-slot-lifecycle/affordances.yaml`](../plan/02-slot-lifecycle/affordances.yaml)):

- **Abstract UI (Open UI / ARIA):** `textbox`, `select`, `checkbox-group`, `button`, `card`, `alert`, `link`. Design systems join externally through organism bindings ([`harness/project/loyly/bindings/basecoat.yaml`](../../harness/project/loyly/bindings/basecoat.yaml), [`shadcn.yaml`](../../harness/project/loyly/bindings/shadcn.yaml)).
- **One execute:** Human form submission, declarative WebMCP tool call (`form[toolname]`), and scenario step vocabulary all invoke the same declared `call`.
- **Actionable refusals:** `rejections.*.offers` and `links` make non-dead-end refusals mechanically checkable.
- **Validation CLI:** `bin/loyly-clj affordances check docs/plan/02-slot-lifecycle/affordances.yaml --binding harness/project/loyly/bindings/basecoat.yaml`.

---

## 5. Hierarchical Bayesian Posterior (Closing the Loop with Scicloj)

The posterior ([`bin/loyly-clj posterior`](../../harness/loyly-clj/src/loyly/posterior.clj) on Babashka, and [`bin/loyly-clj posterior-scicloj`](../../plugins/bayesian-posterior/scicloj/src/loyly/scicloj/posterior.clj) on **Scicloj Noj** — `fastmath`, `tablecloth`, `tableplot`, `clay`) treats the C4 model ([`harness/project/loyly/model.json`](../../harness/project/loyly/model.json)) as Bayesian plates (`μ → α_c → β_k → ν_i`) and answers six operator questions from existing cycle records without ever feeding back into a builder room:

1. **Spec completeness:** `E[σ(μ)]` — probability a fresh careful builder carries an arbitrary scenario.
2. **Weak component:** `β_k` with partial pooling across siblings (`P(β_k < median β)`).
3. **Spec gap vs. builder draw:** `P(g_i = 1 | obs)` — separates persistent DNA/sense gaps (fix DNA or organ) from single-cycle noise (`δ_t`, grow a fresh cell).
4. **Both directions:** `P(θ_{i,t} > θ_{i,t-1})` and `P(θ_{i,t} < θ_{i,t-1})` on shared items.
5. **Reporter reliability:** `(s, f)` with `s > f` by construction + Youden's `J = s − f`.
6. **Instrument truth & container width:** `ω ~ Beta(50, 1)` updated solely by oracle goldens (`o_n`) sits outside every product plate; rising `sd(θ)` within a container signals a whole-container regeneration is due.

**Calibration & identifiability safeguards (`@cycle-025`):** Posterior predictive checks (`ppc_ok`, Bayesian *p*-value, per-cycle error; Carpenter et al. `2405.19521`), deterministic item anchors (`2606.15031`), layered Allure tool reporters deduplicated to 1 observation per `(item, tool, cycle)` (`2208.07935`), and optional judge golden Beta anchors `(a_g, b_g, c_g, d_g)`.

---

## Assumptions & Open Questions

- **Guest clock in Docker:** Löyly's organism sensory image ([`harness/project/loyly/Dockerfile.senses`](../../harness/project/loyly/Dockerfile.senses)) layers headless Chromium and userspace `libfaketime` (`FAKETIME_TIMESTAMP_FILE`) onto pinned Node 22 Alpine so Slice 02 deadline items (`02-008`..`02-010`) advance guest process time inside `--network none --cap-drop ALL` without `CAP_SYS_TIME` or host clock mutation.
- **Genome pin simplification:** The live contract schema currently pins per-file SHA-256s alongside `source_commit`; human approval surfaces short git SHA (`7` chars) + external runtime pins while pinning full 40-char SHA in the JSON contract.
