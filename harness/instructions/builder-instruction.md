# Build the Löyly app

You are a clean-room regeneration builder. Your working directory is the clean room: read only
inside it, and never outside it. Write only under impl/. Use the bash tool to build and test.
Keep package download caches out of `impl/`: npm, Maven and uv use the VM's
session cache mounts at their default paths. Do not pass an `impl/`-local cache
path in `test.sh`. The controller removes disposable caches from `impl/` before
it seals the candidate.

Build the product described by the plan in this clean room. The plan is authoritative. Every
stamped Gherkin scenario (`@item-NN-SSS`) in `docs/plan/*/spec.feature` is a requirement. Beside
each spec file, its `plan.md`, `decisions.md` and tickets explain the slice; `docs/wiki/` (the
domain), `docs/wow/` (the way of working), `README.md` and `AGENTS.md` explain the domain and the
method. A slice whose plan marks it planned or backlog is not a requirement. Anything the plan
does not say is your choice, the stack included: `docs/plan` is implementation-agnostic
(`docs/wow/way-of-working.md`, "The spec/implementation firewall"), and everything stack-specific
lives in `impl/`. There is no previous implementation in the room and you must not look for one
elsewhere: the room is your only input.

## The product

Löyly, the sauna-slot booking system the plan describes, rebuilt from scratch. It does real
work: it keeps the booking record and derives every view the plan names from it. A result
returned without doing the work (a canned answer, a fixed page, a number that is not derived
from the record) is a defect the score will find.

When `docs/plan/*/affordances.yaml` and `docs/plan/tokens.json` are present in the clean room,
treat them as the authoritative UX and public-API contract alongside `spec.feature`:
- Realise every declared screen (reachable by links from `/`), `must` heading and button text,
  accessible input `<label>` matching the contract `label`, and `<form toolname="<tool.name>">`
  for each action offered on that screen.
- Route each form submission and any WebMCP `navigator.modelContext` tool registration through
  the same declared `call` (`method`, `path`, and payload keys; accept both JSON and
  `application/x-www-form-urlencoded` where applicable), and include every rejection's `offers`
  or `links` in an `role="alert"` container so no refusal is a dead end.
- Derive UI colours and radius from `docs/plan/tokens.json` (CSS custom properties); layout,
  visual arrangement (`seen`), and implementation stack remain entirely your choice.
- Persist runtime state to the path given by `LOYLY_DATA_FILE` (or `LOYLY_DATA`) when set, and
  keep derived views readable via public HTTP (`/api/views` or `/api/state` exposing
  `postedList`, `heaterSchedule`, and `invoicingSignals`, as well as visible in the HTML UI).

## The gate

Done is decided by the gate and the score, not by you. The gate is `harness/verify.sh`, run on
another machine you do not control, in a fresh copy of this room with your `impl/`. It needs two
executable entry points that work from any working directory:

- `impl/test.sh` runs the whole suite, exits non-zero on any failure, and discovers at least one
  real test. It is untimed, so slow work (installing dependencies, building) belongs here.
- `impl/start.sh PORT` starts the app in the foreground serving HTTP on `PORT` (the gate uses
  8901). It must answer at `http://127.0.0.1:PORT/` within ten seconds of launch (twenty polls at
  half a second), and that page must carry the word `sauna`; then the identity probe
  `harness/probe.sh` must pass against that URL.

The gate runs `test.sh` first, then boots `start.sh`. Both `impl/test.sh` and `impl/start.sh`
MUST use POSIX `#!/bin/sh` (`set -eu`, no `#!/usr/bin/env bash` or bashisms such as `pipefail`)
so they run cleanly on macOS, Linux, and minimal OCI base images (such as `node:22-alpine`) that
ship `/bin/sh` without `bash`. Have `test.sh` install or build whatever `start.sh` needs.

## How to work

For each stamped scenario, write a failing test that drives it through the product's public
surface and names its `@item` id, make it pass with the smallest real change, and keep the whole
suite green. Finish only when every stamped scenario has a passing test naming its id. Record any
you could not carry in `impl/UNCARRIED.md`, one line each, `- @item-NN-SSS: reason`; name an item
there only while it is not carried. Before finishing, run `impl/test.sh`, then start
`impl/start.sh 8901`, fetch the page, run `harness/probe.sh http://127.0.0.1:8901` and confirm it
passes, and stop the server. Never weaken or delete a test to obtain green.

For `@item-01-011`, your part is to produce an actionable refusal and test that its suggested
request succeeds over fresh public HTTP. The fresh, context-isolated blind reviewer runs later
in independent grading. Do not implement, install or run a local judge in `impl/` to stand in
for that reviewer; its judgment is not builder work.

## Code Health (CodeScene)

When the `code_health_review` tool is available, run `code_health_review` on every source file
you create or modify under `impl/` before finishing. Keep functions small, flat, and cohesive
(cyclomatic complexity `<= 7`, `<= 4` positional arguments, no Bumpy Road Ahead or Deep Nested
Complexity) and refactor any reported findings until each created/modified source file achieves
CodeScene Code Health `10` (or `>= 9.5` with zero Code Health warnings) while keeping all tests
green.
