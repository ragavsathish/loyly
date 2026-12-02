# Adopt À La Carte: Decision Tree & Standalone Modules

**Nothing in Löyly is all-or-nothing.**

You do **not** have to adopt the whole method, use Gherkin, use Pi, regenerate your app, or even commit `harness/` inside your product repository. Every layer communicates through a small versioned schema, so you can **pick one module, ignore the rest, run from a side repository, and apply it to either a legacy codebase or a greenfield project**.

---

## 1. Adoption Decision Tree

```mermaid
flowchart TD
    START["Start: Legacy codebase or Greenfield project"] --> Q1{"What do you want\nright now?"}

    Q1 -->|"Better specs / domain DNA\n(no cycle, no harness)"| M_DNA["Module A: Multimodal DNA\nraw/ -> docs/wiki/ -> docs/plan/\n(or your own model: Event/Grain, Statechart, C4)"]
    Q1 -->|"Framework-free UX contract\nfor agent-designed UI"| M_AFF["Module B: Affordances\naffordances.yaml + tokens.json + binding.yaml\nbin/loyly-clj affordances check"]
    Q1 -->|"Clean-room cycle & scoring\n(with your own spec format & agent)"| M_CYC["Module C: Clean-Room Cycle\nfence.sh + score.clj + scoreboard.clj\nor skills/loyly-cycle (any agent)"]
    Q1 -->|"Deterministic runtime senses\nfor an existing app / image"| M_SEN["Module D: Physics & Organ Senses\nallure-lifecycle-result.schema.json\nbin/loyly-clj measure run"]
    Q1 -->|"Tamper-evident OCI 1.1\nevidence & provenance"| M_OCI["Module E: Evidence OCI 1.1\nloyly.cycle-oci.v1 + referrers\nbin/loyly-clj cycle-oci build|attach-provenance"]
    Q1 -->|"Separate spec gaps from\nbuilder/CI flakiness across runs"| M_BAY["Module F: Scicloj Bayesian Posterior\nbin/loyly-clj posterior-scicloj\n(runs on any multi-run scores/verdicts)"]

    M_DNA -.->|"Optional next"| M_AFF
    M_AFF -.->|"Optional next"| M_CYC
    M_CYC -.->|"Optional next"| M_SEN
    M_SEN -.->|"Optional next"| M_OCI
    M_OCI -.->|"Optional next"| M_BAY
```

---

## 2. Standalone Modules (What You Bring vs. What You Skip)

| Module | What You Bring *(Minimum Input)* | What You Can Skip Completely | Entrypoint / Schema | Side-Repo Ready? |
| --- | --- | --- | --- | --- |
| **A. Multimodal DNA** | Domain sources + your preferred model (Gherkin, Event Modeling / Grain, Statecharts, C4, DMN) | Harness, Pi, Docker, OCI, Posterior | `raw/`, `docs/wiki/`, `docs/plan/`, [`skills/c4-diagrams/`](../../skills/c4-diagrams/SKILL.md) | Yes |
| **B. UX Affordance Contract** | `affordances.yaml` + DTCG `tokens.json` + optional `binding.yaml` | Gherkin, Cycle, Pi, OCI, Posterior | `bin/loyly-clj affordances check <yaml> [--binding <yaml>]` | Yes |
| **C. Clean-Room Cycle & Scorer** | Any `checklist.json` + `verdicts.json` (any coding agent — Codex, Claude, Cursor, Pi, Antigravity — or humans) | Gherkin, Pi, Affordances, OCI, Scicloj | `harness/fence.sh`, `bb harness/score.clj`, `bb harness/scoreboard.clj`, [`skills/loyly-cycle/SKILL.md`](../../skills/loyly-cycle/SKILL.md) | Yes (`--root <path>`) |
| **D. Schema-Interoperable Senses** | Any running HTTP app or OCI image | Specs, Cycle, Pi, OCI packaging, Posterior | `allure-lifecycle-result.schema.json`, `bin/loyly-clj measure run <spec.json>`, `bin/loyly-clj measure diff` | Yes |
| **E. Evidence OCI 1.1 Packaging** | Any built app dir + raw `allure-results/` (from Playwright, JUnit, pytest, k6, custom probes, etc.) | Specs, Cycle, Pi, Affordances, Posterior | `loyly.cycle-oci.v1`, `bin/loyly-clj cycle-oci build|verify|push|attach-provenance|attach-infra-state` | Yes |
| **F. Scicloj Bayesian Posterior** | 2+ scored runs (`scores.json` per cycle) + optional C4 `model.json` | Specs, Cycle, Pi, Docker, OCI, Affordances | `bin/loyly-clj posterior` (Babashka) or `bin/loyly-clj posterior-scicloj --cycles-dir <dir> [--html <out.html>]` | Yes (`--cycles-dir <dir>`) |

---

## 3. Five Concrete À La Carte Paths

1. **"Spec only — we build our own way."**  
   Copy the `raw/ → docs/wiki/ → docs/plan/` citation discipline (and optionally `affordances.yaml` + `tokens.json` + `skills/c4-diagrams/`). Ignore `harness/` completely.
2. **"Legacy app — we only want Evidence OCI 1.1 + runtime senses."**  
   Keep `loyly` cloned in a side directory. Point `bin/loyly-clj measure run` at your existing container image to emit schema-valid `allure-lifecycle-result.schema.json` probes (`coverage`, `fuzz`, `chaos`, `SIGKILL`, `latency`, `EROFS`), then seal your artifact + raw Allure results with `bin/loyly-clj cycle-oci build` and attach provenance/infra-state referrers. Zero edits to your legacy repo.
3. **"Custom spec format — we only want the Clean-Room Cycle & Scorer."**  
   Generate a `checklist.json` from your own model (OpenAPI, Event Modeling, Linear/Jira tickets, Notion), drive builds with whatever coding agent or skill you prefer, and use only `fence.sh` + `bin/loyly-clj adapter` + `score.clj` + `scoreboard.clj`.
4. **"Agent-designed UI — we only want Affordance Conformance."**  
   Write one `affordances.yaml`, DTCG `tokens.json`, and a 10-line design-system `binding.yaml` (Basecoat, shadcn/ui, Ark UI, Web Awesome, GOV.UK, etc.). Validate with `bin/loyly-clj affordances check` and let agents redesign freely inside the contract.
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

**Design principle:** Enable what pays rent today, leave everything else turned off, and compose layers through schemas only when you want them.
