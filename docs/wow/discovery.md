# Löyly Discovery Process: From Raw Intent to Verified DNA

**Scope:** The upstream discovery workflow that turns fuzzy stakeholder intent into stack-agnostic, verifiable DNA (`raw/`, `docs/wiki/`, `docs/plan/`, `specs/`) and infrastructure-validated technical spikes (`spikes/`), ready for a clean-room cellular cycle.  
**Relationship to the rest of the method:** [way-of-working.md](way-of-working.md) defines the layer pipeline and spec/implementation firewall; [architecture.md](architecture.md) defines how DNA is grown into disposable cells and observed by layered senses. This document defines **how you author the DNA in the first place**.

---

## 0. Why Discovery Needs Multiple Mental Models

A single artifact—whether prose, a ticket list, or a diagram—always hides blind spots. People think in different mental models:

- **Product owners & domain experts** think in stories, concrete examples, tensions, and visual flows.
- **Event Stormers** think in timelines of business facts (Domain Events), triggers (Commands), Policies, and Red Hotspots.
- **Event Modelers** think in screen-by-screen information flow (UI → Command → Event → Read Model + Given-When-Then).
- **Architects** think in Bounded Contexts, C4 zoom levels, and deployment topologies.
- **Engineers** think in pure state transitions (`command + state → events`), failure modes, and infrastructure budgets.

Discovery in Löyly intentionally **correlates multiple open-standard models** over the same domain facts so that gaps in one view are caught by another before any clean-room builder writes a line of production code.

![Löyly Discovery Pipeline](diagrams/discovery-pipeline.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/wow/diagrams/discovery-pipeline.mmd</code>, rendered to SVG)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 36, 'rankSpacing': 52, 'padding': 16, 'wrappingWidth': 340}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart TD
    RAW("`**1. Raw Evidence**
raw/interviews · ux-goldens · SHA256SUMS`")
    ES("`**2. Event Storming**
Big-Picture timeline · Policies · Hotspots`")
    EM("`**3. Event Modeling**
UI → Command → Event → Read Model + GWT`")
    BC("`**4. Bounded Contexts & Functional DDD**
command + state → events`")
    C4("`**5. C4 Architecture**
C1 Context · C2 Containers · C3 Components`")
    SPIKE("`**7. Technical Discovery (spikes/)**
Outside firewall · Executable infra proofs`")
    DNA("`**6. Open-Standard DNA**
docs/wiki/ (stack-free) · Gherkin · Allium · affordances`")
    CYCLE(["`**8. Clean-Room Cycle (bin/loyly-cycle)**
C3 / C2 / C1 Regen → Grader → Whole-System Ratification`"])

    RAW --> ES --> EM --> BC
    BC --> C4 --> DNA
    BC -. "Infra questions" .-> SPIKE -. "Graduated NFRs" .-> DNA
    DNA --> CYCLE

    classDef raw fill:#f1f5f9,stroke:#64748b,color:#0f172a,stroke-width:1.5px
    classDef model fill:#eff6ff,stroke:#3b82f6,color:#1e3a8a,stroke-width:1.5px
    classDef spike fill:#fffbeb,stroke:#d97706,color:#78350f,stroke-width:1.5px,stroke-dasharray:5 3
    classDef dna fill:#ecfdf5,stroke:#10b981,color:#065f46,stroke-width:2px
    classDef cycle fill:#1d4ed8,stroke:#1e40af,color:#ffffff,stroke-width:2px

    class RAW raw
    class ES,EM,BC,C4 model
    class SPIKE spike
    class DNA dna
    class CYCLE cycle
```

</details>

---

## 1. Immutable Raw Capture (`raw/`)

Never synthesize directly into specs without preserving the raw evidence first.

- **Verbatim interviews & workshops** live under `raw/interviews/` (dated markdown files) with `SHA256SUMS` so future readers and agents can trace every wiki rule back to what was actually said.
- **UX goldens & visual references** live under `raw/ux-goldens/` (desktop + mobile screenshots or wireframes) to ground Event Modeling and `affordances.yaml`.
- **Attributed sources** live under `raw/sources/` when domain concepts or design patterns trace to specific people, talks, or papers.
- **Optional — Repo-agnostic capture & pull (e.g., via Kipinä):** Capture voice turns, chat interviews, and attributed notes in one personal inbox tagged by project slug (`topic`), then pull a checksummed, append-only cut (`interviews/`, `notes/`, `sources/`, `provenance.jsonld`, and `SHA256SUMS`) into any target repo's `raw/` directory (`kipina-pull-raw --topic <slug> --out <repo>/raw`). Existing immutable files are never overwritten.

`raw/` is **append-only / immutable**. Every distilled rule in `docs/wiki/` cites its source in `raw/` (see the minimum reference rule in [way-of-working.md](way-of-working.md)).

---

## 2. Multi-Mental-Model Synthesis & Problem Tensions

Before locking slices, expose contradictions explicitly in a dedicated wiki page (e.g., `docs/wiki/problem-statements-and-tensions.md`):

- Record every unresolved ambiguity (`Q1`, `Q2`, …) as a **red hotspot** with concrete options and trade-offs.
- Resolve each hotspot with the domain owner and record the decision in `docs/wiki/` before cutting slices.
- Keep `docs/wiki/` **100% stack-free** (no programming language, database, cloud vendor, or UI framework names).

---

## 3. From Big-Picture Event Storming to Event Modeling

Discovery moves from broad shared understanding to precise, sliceable mechanics in two distinct steps:

### 3.1 Big-Picture Event Storming (Shared Domain Language)
1. **Start with Orange Domain Events** (past-tense business facts that matter to the domain) arranged along a timeline.
2. **Add Blue Commands** (what intent triggered the event), **Actors** (who issued it), **Lilac Policies** (automated reactions: *when X happens, do Y*), and **Red Hotspots** (contradictions, edge cases, crash/recovery gaps).
3. **Optional — Clean-Room Event Storming:** Run an isolated, read-only facilitator agent fenced strictly to `docs/wiki/` and `raw/ux-goldens/` (with no access to `impl/` or chat history). Ask it to reconstruct the event timeline, bounded contexts, and red hotspots from the docs alone. Any hotspot it surfaces that the author took for granted is a real **spec blind spot** to fix before building.

### 3.2 Process-Level Event Modeling (Sliceable Blueprint)
Drill down from the big picture into concrete vertical slices:
- **Top swimlane:** UI screens / wireframes (grounded in `raw/ux-goldens/`).
- **Middle swimlanes:** Blue Commands → Orange Domain Events → Green Read Models (projections).
- **Bottom verification:** **Given-When-Then** scenarios tying exact prior events + a command to expected new events or rejections.

Every vertical slice in `docs/plan/NN-slug/` maps cleanly to one coherent slice of the Event Model.

---

## 4. Bounded Contexts & Functional DDD

Once the Event Model stabilizes, group cohesive commands, events, invariants, and read models into **Bounded Contexts**:

- Each Bounded Context owns its ubiquitous language, invariants, and state transitions.
- Model each context's core behavior as a **pure functional decider**:
  - `decide(state, command) -> [events] | rejection`
  - `evolve(state, event) -> next_state`
- Express invariants using the type system or formal behavioral rules so illegal states are unrepresentable, and keep I/O strictly at the boundary (Functional Core, Imperative Shell).

---

## 5. Bounded Contexts → C4 Architecture & Topology Equivalence

Bounded Contexts map directly into **C4 software architecture diagrams** (`docs/architecture/`):

- **C1 (System Context):** The system as one box, its human actors, and external systems.
- **C2 (Container):** Deployable runtime units (apps, APIs, databases, workers, message buses) with explicit protocols.
- **C3 (Component):** The internal modules inside a container—directly mirroring the **Bounded Contexts**—plus explicit cross-context ports/events.

### Modular Monolith vs. Distributed System Equivalence
A key property of designing from Event Storming → Event Modeling → Bounded Contexts is **topology independence**:

| Topology | Where Bounded Contexts Appear in C4 | Cross-Context Event Bus |
| :--- | :--- | :--- |
| **Modular Monolith** | **C3 Components** inside a single runtime Container (`C2` shows one app container; complexity expands at `C3`) | In-process / in-memory event bus (or transactional outbox in one local DB) |
| **Distributed System** | **C2 Containers** (each Bounded Context or small group becomes its own deployable service; `C3` expands inside each service) | External broker/stream (e.g., NATS, DynamoDB Streams, Kafka, cloud pub/sub) |

The **domain model, events, and invariants stay identical** across both topologies. Only the deployment boundary and transport mechanism change—which is decided during Technical Discovery rather than baked into `docs/wiki/`.

### Opt-In C4 Scoped Regeneration + Whole-System Ratification
Projects adopting Löyly choose their **regeneration granularity per cycle** along the same C4 boundaries, while keeping **ratification always at the whole-system level**:

| Regen Scope (Project Opt-In) | What Regenerates Clean | What Stays Frozen | Ratification |
| :--- | :--- | :--- | :--- |
| **C3 Component / Bounded Context** | One bounded context or component against its slice `spec.feature`, `events.edn`, and port contract | Sibling contexts, clients, and sidecars at their accepted commits | **Whole-system** black-box grade, hardening probes, explicit acceptance, and sealed OCI |
| **C2 Container** | One deployable container (e.g., core API server or worker) | Other containers (e.g., client apps, sidecars) | **Whole-system** black-box grade, hardening probes, explicit acceptance, and sealed OCI |
| **C1 Whole App** | All containers regenerated clean from `docs/` + `specs/` (stack migrations or periodic zero-drift audits) | Only immutable `raw/`, `docs/`, `specs/`, and prior `harness/cycles/` | **Whole-system** black-box grade, hardening probes, explicit acceptance, and sealed OCI |

This lets each project pick fast, surgical **C3/C2** regenerations when iterating and full **C1** regenerations when changing runtime stacks or proving zero drift—without ever weakening end-to-end ratification of the composed system.

---

## 6. Open-Standard Specifications Only (Zero Custom Schemas)

Do **not** invent custom YAML/EDN/JSON domain schemas when an established open standard exists. Löyly discovery artifacts standardize on:

| Concern | Open Standard | Location |
| :--- | :--- | :--- |
| User requirements, acceptance criteria & NFRs | **Gherkin + EARS** (`.feature`) | `specs/*.feature`, `docs/plan/NN-slug/spec.feature` |
| Formal behavioral state, entities & transitions | **Allium 3** (`.allium`) | `specs/*.allium` |
| Software architecture views | **C4 Model** (Mermaid) | `docs/architecture/c4-architecture.md` |
| Framework-agnostic UI & tool contracts | **Affordances + WebMCP** (`affordances.yaml`) | `docs/plan/NN-slug/affordances.yaml` |
| Visual design tokens | **W3C DTCG 2025.10** (`tokens.json`) | `docs/plan/tokens.json` |

---

## 7. Technical Discovery & Disposable Spikes (`spikes/`)

Infrastructure questions—storage engines, search latency, event buses (in-memory vs. NATS vs. DynamoDB Streams), voice/media pipelines, local-first sync—belong in **Technical Discovery** under `spikes/`:

1. **Respect the firewall:** `spikes/` sits strictly outside `docs/wiki/` so stack choices never pollute the stack-agnostic domain DNA.
2. **Prove with executable scripts:** Each spike answers a concrete technical risk (e.g., *"Can zero-extension SQLite inverted-index search stay under 20 ms across 5,000 notes?"*) with a runnable benchmark or prototype.
3. **Graduate into DNA + slices:** When a spike succeeds, its measurable constraints (latency budgets, recovery guarantees, protocol boundaries) graduate into `specs/` NFRs and `docs/plan/NN-slug/`, while the spike script remains a disposable reference.

---

## 7b. Qualitative Coding Synthesis (`raw/ → docs/wiki/`)

When synthesizing open-ended discovery interviews, session transcripts, or multi-cycle operational logs into `docs/wiki/` or `docs/wow/`, apply dual-coder qualitative coding (Saldaña two-cycle coding, Braun & Clarke thematic analysis, Lincoln & Guba trustworthiness) under six local practice rules enforced by `loyly.evidence.qualitative`:

1. **Count people, not excerpts:** Always report `X of Y` distinct human voices separately from excerpt counts; 30 turns from one operator are still `Y = 1`.
2. **Count dual-coder consensus only (`κ ≥ 0.61`):** Code verbatim excerpts independently across two distinct model families (never letting Coder B see Coder A's output). Flag any code below Cohen's `κ = 0.61` for codebook sharpening before treating counts as settled.
3. **The author is not evidence for their own proposal:** Exclude the sole author (`P01`) from independent claim-support counts; single-operator claims rest strictly on observable system/git/OCI records (`record only`) or remain `no evidence` until external voices corroborate them.
4. **Keep human and agent/system text apart:** Store and report human turns and machine-emitted verification records in separate tracks and table columns.
5. **Hand-check disagreements before trusting codes:** Inspect every coder disagreement directly; keep mixed-evidence codes (`E~`) strictly scoped to *mixed empirical outcomes* (never open questions).
6. **Quote verbatim & archive REFI-QDA:** Copy human quotes verbatim (marking cuts with `…`), and archive QualCoder-compatible `.qdpx`/`.qdc` exports under `raw/qda/` (Git LFS on standalone repos, or attached as an `application/vnd.loyly.qualitative-study.v1` OCI 1.1 referrer via `bin/loyly-clj cycle-oci attach-study`).

---

## 8. Method Lineage & Attributed Sources

This discovery workflow synthesizes ideas from practitioners whose talks and workshops directly shaped Löyly's way of working:

### Frozen Specs, Throwaway Code & Phoenix Architecture
- **Chad Fowler** — *Ep. #11: Durable Systems, Disposable Code* (Aug 2026) — https://www.youtube.com/watch?v=3SxrSf3W0XQ
- **Chad Fowler** — *Stop Maintaining Your Code. Start Replacing It* (Mar 2026) — https://www.youtube.com/watch?v=n3uEWZ1KT64
- **Chad Fowler** — *Legacy* (GOTO 2014) — https://www.youtube.com/watch?v=YruzQgWdv48
- **Chad Fowler** — *How Small Can We Make This Problem* (Jul 2024) — https://www.youtube.com/watch?v=SVjIRfbKEsU

### Domain-Driven Design, EventStorming & Event Modeling
- **Alberto Brandolini** — *Event Storming* (DDD Europe 2019) — https://www.youtube.com/watch?v=mLXQIYEwK24
- **Alberto Brandolini** — *Event Storming: 50,000 Orange Stickies Later* (GOTO 2018) — https://www.youtube.com/watch?v=NGXl1D-KwRI
- **Alberto Brandolini** — *Growing and Thriving in a Multi Model World* (DDD Europe 2025) — https://www.youtube.com/watch?v=NcGi8w7V54s
- **Adam Dymitruk** — *Event Modeling from Beginner to Expert* (YOW! 2023 / GOTO) — https://www.youtube.com/watch?v=Pin_B-AbdXE
- **Martin Dilger (Nebulit)** — *From Idea to (Event-)Model, to Prototype, to Code* (Jun 2025) — https://www.youtube.com/watch?v=6DqaNKxjvko

### C4 Architecture & Visual Modeling
- **Simon Brown** — *The C4 model: misconceptions, misuses and mistakes* (DDD Europe 2025) — https://www.youtube.com/watch?v=FwG3KGa9-WE
- **Simon Brown** — *The C4 Model – Misconceptions, Misuses & Mistakes* (GOTO 2024) — https://www.youtube.com/watch?v=mqoU2C-USP0
- **Simon Brown & Susanne Kaiser** — *The C4 Model: Visualizing Software Architecture* (GOTO 2026) — https://www.youtube.com/watch?v=sfqHggWY5Ds
- **Simon Brown** — *Visualising software architecture with the C4 model* — https://www.youtube.com/watch?v=x2-rSnhpw0g
- **Simon Brown** — *C4 models as code* (NDC Oslo 2023) — https://www.youtube.com/watch?v=4HEd1EEQLR0

### Values, Functional DDD & Event Sourcing
- **Rich Hickey** — *Simple Made Easy* (Strange Loop 2011) — https://www.youtube.com/watch?v=SxdOUGdseq4
- **Rich Hickey** — *The Value of Values* (JaxConf 2012) — https://www.youtube.com/watch?v=-6BsiVyC1kM
- **Marco Emrich** — *Functional Programming and Domain Driven Design — a match in Heaven!* (KanDDDinsky) — https://www.youtube.com/watch?v=56j8kLMdkyQ
- **Oskar Dudycz** — *Practical Introduction to Event Sourcing* (DDD Europe 2023 — TypeScript / C# / Java workshop) — https://event-driven.io/en/speed_up_your_event_sourcing_journey_with_workshops/
