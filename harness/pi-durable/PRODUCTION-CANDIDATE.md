# Pi durable production candidate

This branch promotes the Pi prototype itself as the active cycle driver. The
former ORC runner is historical comparison evidence; the legacy harness is
still the ratifying and scoring instrument.
The original `harness/` tools still perform the self-check, fence, gate,
score and scoreboard. Pi durable owns the cycle checkpoint and audit; Gondolin
executes the builder, agent grader and three deterministic specialist probes.

## Live cycle

```text
pinned source and instrument digests
  -> self-check -> fence -> builder (bounded same-session continuation)
  -> independent gate -> three black-box agent grader shards
  -> fresh blind subagent and HTTP confirmation
  -> three specialist Gondolin VMs in parallel
  -> legacy score and scoreboard -> one Allure report -> Pi audit conclusion
```

The build and gate stage has at most three attempts. On a red gate or a
completed Pi builder process that exits unsuccessfully, the next attempt
forks the prior Pi conversation at its last committed entry and continues
the same `impl/` with the recorded failure log. Each attempt has a distinct
conversation and launch receipt in one SQLite store. A missing or mismatched
fork point stops the cycle; no attempt is treated as a fresh generation.

The specialist VM stage is an actual Pi durable task. It has a maximum of two
isolated attempts. A complete manifest is verified and reused after a
controller restart; an interrupted attempt remains on disk as evidence and
one fresh attempt may run. Each VM sees a read-only candidate and worker tree
and writes to its own directory. The selected manifest hash enters
`score-input.json`, so a later score or restart cannot silently use another
panel. The report reads the original grader, blind review and three VM result
directories directly with Allure. Its own output is likewise selected from
at most two attempts and verified on reopening.

The current booking-core plan is `booking-core.panel.json`, checked by
`panel-plan.schema.json`. Results use the unchanged supplied
`allure-lifecycle-result.schema.json`; `panel-summary.schema.json` checks the
item-level summary. The plan says which checks are scored, handoffs,
corroboration and diagnostics. A specialist failure remains visible and makes
the panel `not-ready`; it cannot rewrite the agent's filed verdict. No latency
threshold is invented where the behavior spec has none.

The builder may install npm packages while testing. After each builder turn,
the controller removes `impl/node_modules` and `impl/.tmp` before binding the
authored candidate digest. Gate and grader copies install dependencies from
the package lock when their tests run. The first integrated run stopped before
its gate because the earlier controller tried to hash a generated npm symlink;
its partial audit and VM transcript remain in ignored scratch. A diagnostic
legacy gate passed after this cleanup. The three specialist VMs were also run
against that candidate: Playwright, protocol races and OpenTelemetry passed in
parallel. These diagnostics are not a filed cycle score.

The next fresh run passed the gate and three independent grader shards, then
stopped at the panel before scoring: its server-rendered app has no
`contract.json`, which the probe had assumed. The separate blind Pi agent
read only the refusal and named the right room, weekday and time; the HTTP
adapter submitted an assumed internal room ID and received 400. Against this
same candidate, revised probes passed in three parallel Gondolin VMs, and
the unchanged blind answer was confirmed over fresh HTTP with status 201
after resolving the room through the public booking form. Those are
diagnostics for the revised instrument, not retrospective changes to the
failed run's audit or score.

## Pinned launch

Create an ignored JSON contract matching `live-run.schema.json` with the
absolute source and scratch paths, full controller and source commits, exact
checklist and spec digests, and the builder, grader, blind and panel digests.
The grader model must differ from the builder model. The source and controller
worktrees must be clean. `--check` derives and checks the selected checklist;
`--run` then launches the durable cycle with the panel required.

```sh
npm --prefix harness/loyly-clj ci --ignore-scripts --no-audit --no-fund
npm --prefix harness/pi-durable ci --ignore-scripts --no-audit --no-fund
bin/loyly-cycle --check scratch-production/live-run.json
bin/loyly-cycle --run scratch-production/live-run.json
```

The contract must be fixed before `--run`. Credentials remain in the operator
environment; the JSON file contains only paths, model names and digests.

## Panel-only reassessment

When a filed score exists but the specialist instrument needs correction,
`bin/loyly-panel-reassess` takes a second pinned JSON contract: `schema` is
`loyly.pi-panel-reassessment.v1`; supply the clean controller commit, source
commit, candidate and filed score SHA-256, panel plan and image manifest
SHA-256, the original cycle scratch path, a private output path inside it,
and the image path. `--check` verifies the frozen candidate and committed Pi
score. `--run` launches parallel specialist containers/VMs, compiles Allure from the original
grader and blind directories plus the new specialist directories, then writes
an immutable `reassessment.json`. The filed score, original panel manifest
and failed cycle audit remain unchanged. This is a separately named
reassessment, never a rewrite of the original cycle outcome.

```sh
bin/loyly-panel-reassess --check scratch-production-cycle-03/reassessment-01/config.json
bin/loyly-panel-reassess --run scratch-production-cycle-03/reassessment-01/config.json
```

## Acceptance boundary

Pi is the active harness by operator direction. This is a workflow cutover,
not acceptance of a generated app or the specialist panel. Cycle 03 filed a real
**11/11** score and passed the legacy gate, but its original panel checks
failed and its report phase ended the cycle failed. The pinned panel-only
reassessment on the frozen candidate passed Playwright, protocol and OTel
probes in parallel and compiled 15 Allure cases with no gaps and
`ready-for-review`. It preserves the original failed audit. Acceptance still
needs review of the candidate and attachments, a clean product profile, the
controller kill/restart matrix on the live path, itemwise comparison with the
accepted instrument, and an operator decision. The historical Pi cycle's
10/11 score is calibration evidence only.

## Promotion review, 2026-11-20

A fresh pinned cycle 04 at controller `84218c0` selected the same 11 booking-core
items and generated a **Babashka/Clojure** app. Its self-check, fence, builder
continuation and independent legacy gate passed on attempt 1. Two Terra grader
shards returned seven behavioral passes and a pending blind-review item. The
third shard started four long-lived test servers in one shell command and
called an unbounded `wait`; we terminated that stuck shard and Pi recorded
`grade failed` and `cycle failed`. No cycle-04 score was filed. The raw scratch
and launch receipts remain intact.

The grader now has a five-minute shell-call recovery bound, and its instruction
requires explicit server cleanup. The controller records that bound in the
launch receipt and rejects a different value on resume. Cycle 05 exercised
this correction in a fresh live run: all three Terra shards completed.

At the time of cycle 05, the specialist panel launched `server.mjs` and
assumed particular JSON routes and record files. The revised launcher now
uses `start.sh`; cycle 05's `server.js` app passed its separate reassessment.
The panel image still lacks Babashka and its telemetry adapter is Node-specific.
The booking spec leaves the implementation stack open, so a Clojure candidate
still needs suitable runtime and diagnostic adapters before those specialist
results can support acceptance.

The pre-reset `ragavsathish/main` ran the ORC harness over the wider spec-v2
system. Its exact tip `a733b7e` is preserved at
`ragavsathish/archive/orc-main-a733b7e`. This Pi driver currently covers the original booking-core 11-item plan,
not the other contexts. Those contexts still need to migrate and be compared
with the archived instrument. The next booking-core acceptance review needs a
complete integrated live cycle, product profile and restart checks.

## Cycle 05, 2026-11-20

The approved Pi controller `4e9695f` built the unchanged eleven-item source cut
`b97e4ed`. Its first build and two same-session continuations produced a Node
candidate. The independent legacy gate passed on attempt 1: 19 tests, a fresh
boot within the ten-second budget, and the HTTP identity probe. Three Terra
grader shards finished with ten behavioral passes and the one planned
`01-011` blind handoff. The raw grader surprise list was empty.

The blind Sol reviewer saw only the refusal and question and answered
`UNUSABLE: The refusal does not state an end time.` The filed legacy score is
**10/11**, with `01-011` failed; compared with cycle 03's 11/11, that is one
newly failing item. The refusal explicitly names a complete request for
pukuhuone 8 on Tuesday at 17:00, and the Terra grader observed that request
accepted with a derived end time of 18:30. The pinned blind instruction,
however, requires the refusal to state both start and end times. That extra
instruction caused the blind reviewer to reject the refusal before the
controller could confirm it over fresh HTTP. The failed review and 10/11
score are preserved; this diagnosis does not revise either.

All three specialist VMs launched `/candidate/server.mjs`, which is absent
from the generated `server.js` candidate. The panel outcome is `not-ready`;
its browser and protocol corroboration and telemetry diagnostic failed before
measuring behavior. The unified Allure report has 15 cases: ten passed, four
failed, one skipped handoff. Pi committed 21 cycle facts; the local replay
projects them without adding ORC or Grain events. The candidate is not ready
for acceptance. The original panel result and score remain immutable.

The corrected blind instruction now asks for a room, weekday and start time
that the app confirms, with no extra end-time requirement. Panel controller
`8b3e5ea` starts each specialist from a writable copy through `start.sh` and
reads either combined or separate public derived-view endpoints. A separately
pinned cycle-05 panel reassessment produced three passing Gondolin results:
Playwright, 100 overlapping protocol races, and candidate-bound OpenTelemetry.
Its 15-case Allure report still says `not-ready` because the original blind
review and filed 10/11 score are unchanged. The reassessment receipt is local
at `scratch-production-cycle-05/panel-reassessment-8b3e5ea/reassessment.json`;
its specialist manifest SHA-256 is
`4dc415526477a1dff08d69dae95f432b51f0af9461e632edfdbc764f340c6d88`.
The next scored cycle requires new pinned instruments and operator approval.

## Cycle 06, 2026-11-20

The operator approved the exact eleven-item contract at controller and source
commit `40101bb`. The fresh Sol builder produced a Node candidate, followed by
three same-session continuations on `01-011`, which requires an independent
blind judge outside the builder room. The independent legacy gate passed on
attempt 1 with 16 tests and a fresh HTTP boot within its ten-second budget.
Three Terra grader shards filed ten behavioral passes and the planned pending
blind handoff. The fresh Sol blind reviewer saw only the refusal and question,
answered `REQUEST: pukuhuone 8 | Tuesday | 17:00`, and its exact request was
confirmed by the fresh app. The filed legacy score is **11/11**; relative to
cycle 05, `01-011` newly passes and no item newly fails. `surprises.json` is
empty. Pi committed 23 audit facts.

The original cycle-06 specialist panel failed on new public UI and JSON view
shapes and its 15-case report ended `not-ready`. Its filed score and original
panel manifest remain unchanged. Controller `4bc2655` revised the probes to
recognize the public linked schedule and `billingSignals` view. A separately
pinned reassessment of the frozen candidate passed Playwright, 100/100
overlapping protocol races, and candidate-bound OpenTelemetry in parallel
Gondolin VMs. The combined Allure report has 15 cases: 14 passed, one planned
raw-grader handoff skipped, zero failed. Its panel outcome is
`ready-for-review` with no gaps. The local receipt is
`scratch-production-cycle-06/panel-reassessment-4bc2655/reassessment.json`;
the specialist manifest SHA-256 is
`c6ce4063830d152f516b3d0e55da1839d1fb33fe1ecacd286de5b0c5b0e620e5`.

This is an acceptance candidate for booking core, not an accepted build. The
operator still needs to decide acceptance after reviewing the bound evidence.
The full cross-stack runtime profile and live controller restart matrix remain
open for a production claim. The whole-product attempt below extends the Pi
driver beyond booking core.

## Whole-product cycle 02, 2026-11-20

The operator approved the 47-item cut across slices 01–05 at source and
controller commit `7e2fb1c`. The spec clarified that a full-schedule refusal
must not suggest a free slot. The fresh Sol builder completed attempt 1 and
the independent legacy gate passed on attempt 1. Six parallel Terra grader
shards filed 46 passes and left `01-011` pending for a fresh blind Sol reviewer.
`01-006`, which failed in the prior whole-product attempt, now passes. No item
newly fails in the raw grade.

The blind reviewer saw only the refusal and question and answered
`REQUEST: pukuhuone 8 | Tuesday | 17:00`. The original Pi cycle stopped before
scoring because the controller's HTTP probe assumed a different generated
JSON API layout. Controller `5abf8a3` corrected the probe; a fresh copy of the
same candidate confirmed the exact request with HTTP 200. A separate recovery
script at `56d3ba6` bound the original gate, raw Allure, blind agent receipt,
corrected HTTP probe and legacy scorer. It filed a **supplemental 47/47** score
in `scratch-whole-product-cycle-02/recovery-56d3ba6/`. The original Pi task
and its failed outcome are unchanged. This is not a completed Pi cycle score
or an acceptance decision.

The graders recorded three surprises: an unclaimed occurrence still has a
heater signal in two observations (`02-003`, `02-008`), and a FREE release
record carries a resale price reference (`03-003`). The selected scenarios
do not settle those observations. Three exploratory specialist Gondolin VMs
ran against the frozen candidate in parallel. Their Playwright, protocol and
runtime results failed because the fixed probes assumed the previous app's
selector, HTTP 201 response and request without an explicit booker role. The
51-case Allure report contains 47 passes, one planned raw-grader handoff skip
and three specialist failures. Its HTML and recovery manifest are local under
`scratch-whole-product-cycle-02/recovery-56d3ba6/`.

The candidate is not ready for acceptance. The next instrument work is to
make specialist probes follow the generated app's public contract, then
reassess this frozen candidate. A new scored build requires a fresh pinned
contract and operator approval under `AGENTS.md`.
