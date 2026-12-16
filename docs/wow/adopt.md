# Adopt À La Carte: Decision Tree & Standalone Modules

**Nothing in Löyly is all-or-nothing.**

You do **not** have to adopt the whole method, use Gherkin, use Pi, regenerate your app, or even commit `harness/` inside your product repository. Every layer communicates through a small versioned schema, so you can **pick one module, ignore the rest, run from a side repository, and apply it to either a legacy codebase or a greenfield project**.

---

## Recommended Starting Point: The Lean Daily Loop (~60s, Incremental)

For most real projects — especially with strong frontier coding models — **start with just Modules B + D** and skip the heavier ceremony until you actually need it:

1. **Keep (high daily value):**
   - **Specs & UX contract (Module B):** `spec.feature` (or your preferred spec format) + `affordances.yaml` + DTCG `tokens.json`.
   - **Incremental edits:** Edit the relevant slice/files directly — **no clean-room full rebuild** on every change.
   - **Fast gate + runtime senses (Module D):** Run your offline test gate (`./harness/verify.sh`), Playwright UI check, concurrency stress (`protocol`), and hardening probes (`coverage`, `mutation`, `fuzz`, `SIGKILL` recovery) against the running app (~60s total).
2. **Skip until scale or release demands them:**
   - **Clean-room regeneration (Module C):** Save for milestones or pre-release cuts when you want proof that specs alone can still rebuild the app from zero without hidden patch debt.
   - **Evidence OCI 1.1 & Pulumi provenance (Module E):** Add when you need tamper-evident release artifacts or compliance trails.
   - **Bayesian posterior & SBC (Module F):** Only pays off at scale (large multi-service suites, noisy/subjective rubrics, or smaller/cheaper models where a human can no longer eyeball the scoreboard).

---

## 1. Adoption Decision Tree

![Löyly À La Carte Adoption Decision Tree](diagrams/adopt-decision-tree.svg)

<details>
<summary>Authoritative Mermaid source (<code>docs/wow/diagrams/adopt-decision-tree.mmd</code>, rendered via <code>mmdc</code>)</summary>

```mermaid
%%{init: {'theme': 'base', 'flowchart': {'curve': 'basis', 'nodeSpacing': 26, 'rankSpacing': 64, 'padding': 16, 'wrappingWidth': 340}, 'themeVariables': {'fontFamily': 'Liberation Sans, system-ui, -apple-system, sans-serif', 'fontSize': '13px', 'lineColor': '#475569', 'edgeLabelBackground': '#ffffff', 'clusterBkg': '#f8fafc', 'clusterBorder': '#94a3b8'}}}%%
flowchart LR
    START(["`**Start**
Legacy codebase or
Greenfield project`"])
    Q1{"`**What pays rent
today?**`"}

    START --> Q1

    subgraph MODS["Pick Any Standalone Module  (In-Repo or Side-Repo · Layer Over Time)"]
        direction TB
        M_A("`**A · Discovery** · raw/ -> docs/wiki/
*Source-cited claims, open tensions, U/S rules*`")
        M_B("`**B · Slice Spec & Affordances** · docs/plan/ + tokens.json
*Framework-free UX contract & design-system bindings*`")
        M_C("`**C · Clean-Room Cycle** · fence.sh + score.clj + skill
*Bring your own spec format & coding agent*`")
        M_D("`**D · Layered Senses** · allure-lifecycle-result.schema.json
*Start with domain senses; expand incrementally*`")
        M_E("`**E · Evidence OCI 1.1** · cycle-oci build / attach
*Tamper-evident artifact + provenance referrers*`")
        M_F("`**F · Scicloj Bayesian Posterior** · posterior-scicloj
*Separates spec gaps from flaky runs (PPC-gated)*`")
    end

    Q1 -->|"Domain research"| M_A
    Q1 -->|"Specs & UX contract"| M_B
    Q1 -->|"Clean-room scoring"| M_C
    Q1 -->|"Runtime probes"| M_D
    Q1 -->|"OCI evidence"| M_E
    Q1 -->|"Multi-run diagnostics"| M_F

    classDef start fill:#1e3a5f,stroke:#0f2440,color:#ffffff,stroke-width:2px
    classDef decide fill:#eff6ff,stroke:#2563eb,color:#0f172a,stroke-width:2px
    classDef modA fill:#f0f9ff,stroke:#0284c7,color:#0c4a6e,stroke-width:1.5px
    classDef modB fill:#ecfdf5,stroke:#059669,color:#064e3b,stroke-width:1.5px
    classDef modC fill:#fffbeb,stroke:#d97706,color:#78350f,stroke-width:1.5px
    classDef modD fill:#f5f3ff,stroke:#7c3aed,color:#3b0764,stroke-width:1.5px

    class START start
    class Q1 decide
    class M_A,M_B modA
    class M_C modB
    class M_D,M_E modC
    class M_F modD
```

</details>

---

## 2. Standalone Modules (What You Bring vs. What You Skip)

| Module | What You Bring *(Minimum Input)* | What You Can Skip Completely | Entrypoint / Schema | Side-Repo Ready? |
| --- | --- | --- | --- | --- |
| **A. Discovery** | Raw domain evidence (emails, interviews, rules, incident logs) | Executable specs, Affordances, Harness, Pi, OCI, Posterior | `raw/` → `docs/wiki/` (source-cited claims, open tensions, U/S split) | Yes |
| **B. Executable Slice Spec & Affordances** | `docs/plan/<slice>/` (`spec.feature` Gherkin + `allium/*.allium` Allium 3, Event Model/Grain, Statechart, C4) + `affordances.yaml` + DTCG `tokens.json` + optional `binding.yaml` *(or use `affordances.yaml` solo)* | Discovery (`raw/`/`docs/wiki/`), Cycle, Pi, OCI, Posterior | `bb harness/gen_checklist.clj`, `bin/loyly-clj affordances check <yaml> [--binding <yaml>]`, [`plugins/c4-diagrams/`](../../plugins/c4-diagrams/SKILL.md) | Yes |
| **C. Clean-Room Cycle & Scorer** | Any `checklist.json` + `verdicts.json` (any coding agent — Codex, Claude, Cursor, Pi, Antigravity — or humans) | Discovery, Gherkin, Pi, Affordances, OCI, Scicloj | `harness/fence.sh`, `bb harness/score.clj`, `bb harness/scoreboard.clj`, [`skills/loyly-cycle/SKILL.md`](../../skills/loyly-cycle/SKILL.md) | Yes (`--root <path>`) |
| **D. Schema-Interoperable Senses** | Any running HTTP app or OCI image | Discovery, Specs, Cycle, Pi, OCI packaging, Posterior | `allure-lifecycle-result.schema.json`, `bin/loyly-clj measure run <spec.json>`, `bin/loyly-clj measure diff` | Yes |
| **E. Evidence OCI 1.1 Packaging** | Any built app dir + raw `allure-results/` (from Playwright, JUnit, pytest, k6, custom probes, etc.) | Discovery, Specs, Cycle, Pi, Affordances, Posterior | `loyly.cycle-oci.v1`, `bin/loyly-clj cycle-oci build|verify|push|attach-provenance|attach-infra-state` | Yes |
| **F. Scicloj Bayesian Posterior** | 2+ scored runs (`scores.json` per cycle) + optional C4 `model.json` | Discovery, Specs, Cycle, Pi, Docker, OCI, Affordances | `bin/loyly-clj posterior` (Babashka) or `bin/loyly-clj posterior-scicloj --cycles-dir <dir> [--html <out.html>]` | Yes (`--cycles-dir <dir>`) |

---

## 3. Concrete À La Carte Paths

1. **"Discovery only — ground our domain before writing specs."**  
   Adopt only `raw/` (immutable evidence) → `docs/wiki/` (every claim footnoted to a source, open tensions kept explicit, U/S universal vs. per-house rules). Ignore `docs/plan/` and `harness/` completely.
2. **"Slice spec & UX affordances only — we build our own way."**  
   Adopt `docs/plan/<slice>/` (`spec.feature` or Event Modeling/Statechart/C4) together with `affordances.yaml` + DTCG `tokens.json` + a design-system `binding.yaml` (Basecoat, shadcn/ui, Ark UI, Web Awesome, GOV.UK). Validate with `bin/loyly-clj affordances check` and build with your own workflow.
3. **"Legacy app — we only want Evidence OCI 1.1 + runtime senses."**  
   Keep `loyly` cloned in a side directory. Point `bin/loyly-clj measure run` at your existing container image to emit schema-valid `allure-lifecycle-result.schema.json` probes (`coverage`, `fuzz`, `chaos`, `SIGKILL`, `latency`, `EROFS`), then seal your artifact + raw Allure results with `bin/loyly-clj cycle-oci build` and attach provenance/infra-state referrers. Zero edits to your legacy repo.
4. **"Custom spec format — we only want the Clean-Room Cycle & Scorer."**  
   Generate a `checklist.json` from your own model (OpenAPI, Event Modeling, Linear/Jira tickets, Notion), drive builds with whatever coding agent or skill you prefer, and use only `fence.sh` + `bin/loyly-clj adapter` + `score.clj` + `scoreboard.clj`.
5. **"Existing CI suite — we only want the Scicloj Bayesian Posterior."**  
   Export each CI run's pass/fail items to `cycles/<NN>/scores.json` (plus optional C4 `model.json`), then run `bin/loyly-clj posterior-scicloj --cycles-dir <dir> --html report.html` to separate persistent spec gaps (`P(g_i = 1)`) from flaky builds (`δ_t`) and calibrate judge reliability `(s, f)`.

---

## 4. Keep the Harness in a Side Repository (Zero Footprint in Product Repo)

You never have to vendor `harness/` into your application repository:

```sh
# Product repo stays untouched (legacy or greenfield):
#   ~/work/my-app/
# Factory sits beside it:
#   ~/work/loyly/

# Validate your own affordance contract from the side repo:
~/work/loyly/bin/loyly-clj affordances check ~/work/my-app/affordances.yaml \
  --binding ~/work/my-app/binding.yaml

# Run physics probes against your existing OCI image:
~/work/loyly/bin/loyly-clj measure run /tmp/my-app-measure.json

# Run Scicloj Bayesian posterior over your own run history:
~/work/loyly/bin/loyly-clj posterior-scicloj --cycles-dir ~/work/my-app-evidence/cycles \
  --html /tmp/my-app-posterior.html
```

**Design principles:**
- **Enable what pays rent today:** Turn on only the modules you need and compose through schemas later.
- **Layer evidence incrementally:** You never have to finish all instrumentation in one go. Start by capturing the senses that make sense in your domain right now, emit them through `allure-lifecycle-result.schema.json`, and layer additional senses (browser, race, clock, telemetry, hardening, chaos, or post-hoc OCI 1.1 referrers) over time as the domain expands.
