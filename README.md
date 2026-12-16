# Löyly

> **Löyly** (noun): the steam or vapour that rises when water is thrown onto the hot
> stones of a sauna stove. By extension it also refers to the heat and humidity of the
> sauna itself, which is why you can talk about good or bad löyly.

Löyly is a sauna-slot booking system for Nordic housing cooperatives. But the app is not
the point. This repo is a small, complete, working demonstration of a way of building
software in which **documentation is the source of truth and code is a build product**:
the implementation is deliberately disposable, and deleting and regenerating it is not a
catastrophe but a measurement. What this repo actually ships is a specification you can
build from and an instrument that tells you how good the build was.

## Adopt à la carte (not all-or-nothing)

You do **not** have to adopt the whole workflow, use Gherkin, use Pi, or even commit
`harness/` into your own repository. Every capability interoperates through a small
versioned schema and works standalone on **legacy or greenfield** projects — in-repo or
from a **side repository**:

- **Discovery only** (`raw/` → `docs/wiki/`: immutable evidence, source-cited domain wiki, open tensions, U/S rules)
- **Slice Specs (Gherkin + Allium 3) & UX Affordances only** (`docs/plan/` `spec.feature` + `allium/*.allium` + `affordances.yaml` + DTCG `tokens.json` + `binding.yaml` + [`plugins/c4-diagrams/`](plugins/c4-diagrams/SKILL.md) → `bin/loyly-clj affordances check`)
- **Clean-Room Cycle & Scoring only** (any spec format, any coding agent via [`skills/loyly-cycle/SKILL.md`](skills/loyly-cycle/SKILL.md), no Pi required)
- **Runtime Senses only** (26 physics probes emitting `allure-lifecycle-result.schema.json` against any OCI image → `bin/loyly-clj measure run` + [`plugins/senses-allure/`](plugins/senses-allure/README.md))
- **Evidence OCI 1.1 & Secret Scanning only** (package any app + raw Allure results with provenance, infra-state & study referrers, and deep-scan OCI layouts/images/referrers for secrets → `bin/loyly-clj cycle-oci` + [`plugins/oci-supply-chain/`](plugins/oci-supply-chain/README.md))
- **Scicloj Bayesian Posterior only** (separate spec gaps from flaky runs across any run history → `bin/loyly-clj posterior-scicloj` + [`plugins/bayesian-posterior/`](plugins/bayesian-posterior/README.md))

Start with the **[Core vs. Optional Plugins Map (`plugins/README.md`)](plugins/README.md)**, the **[Adoption Decision Tree (`docs/wow/adopt.md`)](docs/wow/adopt.md)**, and
the **[Living-Organism Architecture (`docs/wow/architecture.md`)](docs/wow/architecture.md)**.

## Active harness: Pi durable + `loyly-clj`

`bin/loyly-cycle` is the cycle entrypoint and `bin/loyly-clj` is the production
Clojure/ClojureScript harness (`.cljc` core, `.cljs` Node adapters / specialist
panel workers / container probes, `squint-cljs` Docker & Allure 3 modules, and
formal examiner). It checks a pinned JSON contract, then runs a clean-room
cycle: legacy self-check and fence, fresh builder with up to three
build-and-gate attempts, independent rule-sharded grading in isolated Gondolin
VMs or hardened Docker/Compose containers, blind review, parallel specialist
probes, legacy scoring, Cycle-as-OCI packaging with OCI 1.1 provenance &
infra-state referrers, and Allure 3 reporting.

```sh
export JAVA_HOME=/path/to/java-21
bin/loyly-cycle --check /absolute/path/to/ignored-live-run.json
bin/loyly-cycle --run /absolute/path/to/ignored-live-run.json
```

See the [Pi harness guide](harness/pi-durable/README.md), the
[`loyly-clj` architecture guide](harness/loyly-clj/README.md), and the
[portable `loyly-cycle` skill](skills/loyly-cycle/SKILL.md) for the run
contract, CLI commands, and evidence. The original scripts in `harness/` remain
the self-check, fence, gate and scoring authority. The latest cross-stack grader
and specialist panel limits are recorded in the
[production candidate review](harness/pi-durable/PRODUCTION-CANDIDATE.md).

Everything in it is real. The domain documents are redacted transcriptions of a real
Finnish housing cooperative's 2022 email threads plus verified public sources from
Finland, Sweden and Norway. Nothing is invented scaffolding, and that is a rule with an
enforcement point, not a preference (see `docs/wow/invariants.md`, INV-1).

## The story this repo is built around

In 2022, a resident of a Finnish housing cooperative booked a standing sauna slot,
Tuesdays at 17:00. The booking became three things maintained by hand: a line on the
posted slot list, a programme on the stove timer, and a charge on the monthly invoice.
Five months later two of the three had been changed and one had not, and the resident
stood in a cold sauna at a time they still believed was theirs.

Nobody malfunctioned. The three representations were never one thing, so they drifted.
The incident is in this repo verbatim
(`raw/domain/soukanvuori/2022-work-order-103016-and-drift.md`), and it is the whole
argument in one image: **when the same fact lives in several hand-kept copies, the copies
diverge, and the failure is silent until someone is standing in the cold.** That is as
true of documentation and code as it is of slot lists and stove timers. This method is
what taking that seriously looks like.

Two rules fall straight out of the story:

- **One record, derived views.** In the app: the booking record is the single source of
  truth, and the list, the timer schedule and the billing signal are readings of it,
  never copies. In the repo: the docs are the single source of truth, and the code is a
  reading of them.
- **One product, many houses.** Every documented cooperative runs the sauna differently
  (different slot lengths, different caps, different bookers, different billing). The
  model must express each as configuration; the first documented house whose rules
  cannot be expressed is a design bug, not an exception to hard-code.

## How to read the repo

Read in this order. Each layer is derived from the one above it, and nothing may drift
from what precedes it.

| order | path | what it is |
|---|---|---|
| 1 | `raw/` | the sources: real booking mail, work orders, public house rules, one interview. Immutable: never edited, only cited |
| 2 | `docs/wiki/` | the domain, distilled from the sources. Every claim footnotes the source it came from. Start at `index.md` |
| 3 | `docs/wow/` | the method itself: the way of working, five invariants each with a named enforcement point, and the agent harness |
| 4 | `docs/plan/01-booking-core/` | one slice of work: a plan, an executable Gherkin spec, tickets, and recorded decisions |
| 5 | `bin/loyly-cycle`, `harness/` | the Pi cycle driver and the original fence, gate, checklist, scorer and scoreboard |
| 6 | `impl/` | the build product. Intentionally empty: you generate it |

Two conventions you will notice everywhere:

- **Every document cites another document.** A wiki page cites a raw source, a plan cites
  wiki pages, a ticket cites spec scenarios, a decision cites the plan it diverged from.
  A claim that rests on nothing is not finished.
- **The docs never name a stack.** No language, framework or database appears anywhere
  under `docs/`. You could build Löyly as a web app, a mobile app, or a phone-in voice
  service without changing a line of them.

## The original manual tutorial

This is the legacy reference flow the Pi driver now executes. You can walk it with an AI agent doing
the building (point it at the read order above; `docs/wow/harness.md` says how) or by
hand. Either way the machinery treats you identically, which is rather the point.

### 1. Build from the docs

Read the slice (`docs/plan/01-booking-core/`): eight Gherkin scenarios covering the
weekly schedule, standing-slot booking with reasoned refusals, and the
single-source-of-truth rule from the story above. Build it into `impl/`, in any stack,
test-first (the harness doc's RED/GREEN discipline). The only hard requirement is the
gate's contract: `impl/test.sh` and `impl/start.sh PORT`.

### 2. Ratify

```bash
./harness/verify.sh
```

"Done" is a claim, and claims are ratified by a script the claimant does not control:
the gate runs your suite, boots your app, and proves the surface actually answers. If
you built nothing yet, it says so and fails, which is correct behaviour for a gate.

### 3. Measure

```bash
bb harness/gen_checklist.clj --out harness/cycles/01/checklist.json
# grade each item against the running app, however you grade, then:
bb harness/score.clj 01 --verdicts your-verdicts.json
bb harness/scoreboard.clj 01
```

The checklist is derived from the spec (never hand-kept), one item per stamped scenario.
The scorer enforces the instrument's honesty rules: zero verdicts means the grading did not happen
and nothing is written, and an item the grader never reached is filed as a fail so the
denominator cannot quietly shrink. The scoreboard compares cycles on the items both
scored, prints got-better and got-worse counts rather than a net, and says out loud when
the denominator moved. (A seeded holdback lived here too until 2026-09-02;
`harness/README.md` says why it went.)

### 4. Regenerate

```bash
./harness/fence.sh /tmp/clean-room
```

This is the heart of the method. The fence makes a clean-room clone in which `impl/` and
all measurements are deleted from the working tree **and from git history**, then proves
it (single root commit, object-graph probes). Point a fresh agent, or a fresh you, at
the clean room and build the slice again from the docs alone.

### 5. Study the delta

Score the regeneration with the same checklist and compare. Every difference between the
two builds is information: a rule the docs failed to carry, a decision the spec left
open, an invention that crept in. **The delta measures the spec, not the builder.**

### 6. Fold the learning back

Whatever the delta taught you goes into `raw/` (if it is new source knowledge),
`docs/wiki/` (if it is domain), or the slice (if it is scope), as a recorded decision.
Never only into the code: the next regeneration deletes the code, and anything living
only there dies with it. That destructive step is not a cost of the method, it is the
mechanism: it forces learning into the documents, because nothing else survives.

Then cut, regenerate, and measure again. On a production project this loop runs weekly.

## What to steal

If you take nothing else from this repo, take these five, each of which exists because
its absence produced a specific silent lie (the stories are in `harness/README.md`):

1. The checklist is **derived** from the spec, never written by hand.
2. A "done" claim is **ratified** by a script the claimant does not control.
3. The fence is **physical and proved**, not an honour system.
4. The instrument **refuses to record a measurement it did not make**, and an unreached
   item is a fail, never a smaller denominator.
5. Learning that is not written into the spec **dies with the implementation**, on
   purpose.

Good löyly.
