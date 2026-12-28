# Raw Addendum — Minimal Core & Pi Extensions (*Simple Made Easy*, 2026-12-28)

Immutable operator follow-up requests captured verbatim from the 2026-12-28 session (`loyly-main-pr7` at `HEAD` `2ff891d`) after reviewing the initial Phase 0 draft against Rich Hickey's *Simple Made Easy*.

## Verbatim Operator Requests

```text
https://github.com/matthiasn/talk-transcripts/blob/master/Hickey_Rich/SimpleMadeEasy.md understand
```

```text
review loyly harness accordingly - as models get better and better what part can be removed, and what can be moved to plugins
```

```text
/teamwork how to best handle this
```

```text
review this against simple made easy and keep the harness code minimal
```

```text
Pi extension ?
```

```text
Yes as a pr
```

## Direction Ratified by Operator

- Rewrite the Phase 0 slice (`harness/specs/05-harness-simplification/`) to the minimal 3-layer *Simple Made Easy* architecture before opening the PR:
  1. **Löyly Core (~700 LOC `bb` + untouched 3-repo `SHARED` oracle):** pure data + physical boundaries (`fence`, `firewall`, `checklist`, `score`, `contract`) with zero in-core plugin dispatcher, zero static plugin hint map, zero `blind-probe` RPC, zero `.cljs`/`nbb`, and zero organism imports.
  2. **2 orthogonal Pi extensions (~450 LOC plain TS total, zero Squint `.cljs`/`.mjs` double-layer):** `pi-docker-extension.ts` (host-key / `--network none` Docker sandbox) and `codescene-tool.ts` (opt-in host-token / room-fenced CodeScene tool), composed via native `pi -e`. Delete the complected middleman `pi-builder-extension.ts`; keep `pi-extension.ts` (`pi-durable-runner`) strictly optional.
  3. **Standalone CLI & Pi Roam plugins (zero Core coupling):** `senses-allure`, `oci-supply-chain`, `bayesian-posterior`, `design-compiler`, `codescene-health`, `qualitative-qda`, `pi-durable-runner` (optional), and standalone `harness/project/<id>/` organism scripts communicating strictly through plain versioned files on disk.

## Traceability

- Supersedes the earlier over-engineered dispatcher/RPC direction in `raw/run/2026-12-28-harness-simplification.md` via pruned-branch decisions in `harness/specs/05-harness-simplification/decisions.md`.
- Slice plan: `harness/specs/05-harness-simplification/plan.md`
- Executable acceptance criteria: `harness/specs/05-harness-simplification/spec.feature`
- Plain-file contracts & Pi extension composition: `harness/specs/05-harness-simplification/plugin-protocol.md`
- Execution tickets: `harness/specs/05-harness-simplification/tickets.md`
- Pruned-branch decisions: `harness/specs/05-harness-simplification/decisions.md`
