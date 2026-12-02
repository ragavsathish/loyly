# Adopt À La Carte: Decision Tree & Standalone Modules

**Nothing in Löyly is all-or-nothing.**

You do **not** have to adopt the whole method, use Gherkin, use Pi, regenerate your app, or even commit `harness/` inside your product repository. Every layer communicates through a small versioned schema, so you can **pick one module, ignore the rest, run from a side repository, and apply it to either a legacy codebase or a greenfield project**.

---

## 1. Adoption Decision Tree

```mermaid
flowchart TD
    START["Start: Legacy codebase or Greenfield project"] --> Q1{"What do you want\nright now?"}

    Q1 -->|"Domain discovery, research\n& source-cited wiki"| M_RES["Module A: Discovery\nraw/ -> docs/wiki/\n(cited sources, open tensions, U/S rules)"]
    Q1 -->|"Executable slice specs &\nframework-free UX contract"| M_SPEC["Module B: Slice Spec & Affordances\ndocs/plan/ (spec.feature / Event / Statechart)\n+ affordances.yaml + tokens.json + binding.yaml"]
    Q1 -->|"Clean-room cycle & scoring\n(with your own spec format & agent)"| M_CYC["Module C: Clean-Room Cycle\nfence.sh + score.clj + scoreboard.clj\nor skills/loyly-cycle (any agent)"]
    Q1 -->|"Deterministic runtime senses\nfor an existing app / image"| M_SEN["Module D: Physics & Organ Senses\nallure-lifecycle-result.schema.json\nbin/loyly-clj measure run"]
    Q1 -->|"Tamper-evident OCI 1.1\nevidence & provenance"| M_OCI["Module E: Evidence OCI 1.1\nloyly.cycle-oci.v1 + referrers\nbin/loyly-clj cycle-oci build|attach-provenance"]
    Q1 -->|"Separate spec gaps from\nbuilder/CI flakiness across runs"| M_BAY["Module F: Scicloj Bayesian Posterior\nbin/loyly-clj posterior-scicloj\n(runs on any multi-run scores/verdicts)"]

    M_RES -.->|"Optional next"| M_SPEC
    M_SPEC -.->|"Optional next"| M_CYC
    M_CYC -.->|"Optional next"| M_SEN
    M_SEN -.->|"Optional next"| M_OCI
    M_OCI -.->|"Optional next"| M_BAY
```

---

## 2. Standalone Modules (What You Bring vs. What You Skip)

| Module | What You Bring *(Minimum Input)* | What You Can Skip Completely | Entrypoint / Schema | Side-Repo Ready? |
| --- | --- | --- | --- | --- |
| **A. Discovery** | Raw domain evidence (emails, interviews, rules, incident logs) | Executable specs, Affordances, Harness, Pi, OCI, Posterior | `raw/` → `docs/wiki/` (source-cited claims, open tensions, U/S split) | Yes |
| **B. Executable Slice Spec & Affordances** | `docs/plan/<slice>/` (Gherkin, Event Model/Grain, Statechart, C4) + `affordances.yaml` + DTCG `tokens.json` + optional `binding.yaml` *(or use `affordances.yaml` solo)* | Discovery (`raw/`/`docs/wiki/`), Cycle, Pi, OCI, Posterior | `bb harness/gen_checklist.clj`, `bin/loyly-clj affordances check <yaml> [--binding <yaml>]`, [`skills/c4-diagrams/`](../../skills/c4-diagrams/SKILL.md) | Yes |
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
