# loyly-clj — Minimal Pure-Babashka Core Harness for Löyly

Pure-Babashka (`bb`) Core harness and formal examiner under `harness/loyly-clj/`,
with top-level thin wrapper `bin/loyly-clj` (zero Node/npm, zero `.cljs`/`.cljc`,
zero in-core plugin dispatcher).

## Architecture (3 Uncomplected Layers)

| Layer | Paths | Runtime | Role |
| --- | --- | --- | --- |
| **3-Repo `SHARED` Oracle** | `harness/{check,fence,verify,oracle,modules}.sh`, `harness/*.clj` | POSIX `sh` + `bb` | Untouched byte-identical 3-repo oracle (`114/114` checks). |
| **Löyly Core** | `harness/loyly-clj/src/loyly/**/*.clj`, `harness/schemas/`, `harness/instructions/` | Pure `bb` | Thin `--root` delegation to `SHARED` `harness/*.clj` (`loyly.oracle`), pinned live-run contract check (`live_contract`), grading-room staging (`grading_room`), evidence audit (`audit_evidence`), score receipt (`score_receipt`), UX affordance check (`affordances`), and Malli formal examiner (`formal/`). |
| **Optional Plugins & Organism Kits** | `plugins/*`, `harness/project/<id>/`, `skills/loyly-cycle/SKILL.md` | Standalone CLIs / `pi -e` | Composed strictly over plain versioned files on disk (`checklist.json`, `verdicts.json`, `scores.json`, `code-health.json`, `allure-results/*.json`, `oci.json`) and orthogonal plain-TS Pi extensions (`pi-docker-extension.ts`, `codescene-tool.ts`). See [`plugins/README.md`](../../plugins/README.md). |

## Usage

Run Core tasks from the repository root via `bin/loyly-clj`:

```sh
# 3-repo SHARED oracle (delegated via loyly.oracle with --root support)
bin/loyly-clj gen-checklist --out checklist.json
bin/loyly-clj score <CC> --verdicts verdicts.json
bin/loyly-clj scoreboard <CC>
bin/loyly-clj stamp

# Core clean-room contracts & verification
bin/loyly-clj check-live <live-run.json>
bin/loyly-clj grading-room prepare|verify <args...>
bin/loyly-clj audit-evidence <audit-input.json>
bin/loyly-clj affordances check [<args...>]

# Formal verification (theory 𝒜 + cycle LTS 𝒞), specs & static analysis
bin/loyly-clj formal [--theory]
bin/loyly-clj spec
bin/loyly-clj lint:splint
bin/loyly-clj analyze
```

Optional plugins run standalone (never dispatched by Core):
- `plugins/senses-allure/bin/loyly-measure` (Allure 3 lifecycle measurements & rendering)
- `plugins/oci-supply-chain/bin/loyly-oci` & `bin/loyly-oci-scan` (OCI 1.1 packaging & secret scan)
- `plugins/bayesian-posterior/bin/loyly-posterior` (Scicloj `cmdstan-clj` / Stan NUTS posterior + Clay HTML)
- `pi -e plugins/pi-sandbox/pi-docker-extension.ts [-e plugins/codescene-health/codescene-tool.ts]`

## Two Roads (Assurance ↔ Formal Models)

Executable Gherkin specs live in `harness/specs/cycle.spec.feature`,
`harness/specs/05-harness-simplification/spec.feature`, and
`harness/project/loyly/cycle.spec.feature`, verified 1-to-1 by `bin/loyly-clj spec`
(standalone even when `plugins/` is absent).

| Symbol | Meaning | Code |
| --- | --- | --- |
| $\mathcal{S}$ | sorts (carriers) | `loyly.formal.models/Registry` (28 sorts) |
| $\mathcal{P}$ | $\mathrm{Valid}_s(x)$ | `loyly.formal.models/valid?` |
| $\mathcal{F}$ | $H$, $\delta$, $\Delta$, $\iota$ | `loyly.digest` + `loyly.formal.trace` |
| $\mathcal{I}$ | I1–I13 | `loyly.formal.props` + `loyly.formal.trace` |
| $Q$ | PHASES (8 canonical) | `loyly.formal.cycle/Q` |
| $q_0 \to F$ | prepare → done | `loyly.formal.cycle` |
| C1–C5 | cycle invariants | `loyly.formal.cycle/prove-cycle!` |
