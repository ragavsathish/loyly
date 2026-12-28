# Raw Addendum — Harness Simplification & Plugin Extraction (2026-12-28)

Immutable operator request and audit brief captured verbatim from the 2026-12-28T14:34:54Z session (`loyly-main-pr7` at `HEAD` `2ff891d`).

## Verbatim Operator Request

```text
Determine how to best handle the proposed `loyly` harness simplification and plugin extraction—covering strategy, sequencing, governance/spec approach, and execution plan—guided by Rich Hickey's *Simple Made Easy* and the Löyly way of working. The deliverable depth (written strategy/plan only, drafting the Löyly slice/plan in the scratch checkout, or also beginning initial execution there) is left to the team to decide.

Reference material:
- `main` branch checkout (in scope): `loyly-main-pr7` (HEAD `2ff891d`, `bin/loyly-clj spec` 59/59 passing)
- Local *Simple Made Easy* transcript: `SimpleMadeEasy.md`

Requirements:
- R1. Strategy, sequencing, and governance approach: Define how to best handle the proposed `loyly` harness simplification and plugin extraction across `main` (`loyly-main-pr7` only), covering strategy, phasing/sequencing, Löyly governance/spec approach, and an execution plan before mutating production code.
- R2. Verify and challenge the audit categorization: Verify—and challenge where warranted—the quoted audit's three-bucket split (~6,500–8,500 LOC to remove, ~11,000 LOC to move into real plugins communicating via plain files on disk, and ~1,800 LOC irreducible core, plus the two core complectings) against the actual codebase in `loyly-main-pr7` and *Simple Made Easy* principles before locking in the sequence.
- R3. Repository and Löyly way-of-working constraints: Do NOT touch `/Users/sathish.narayanan/Documents/git/me`, `~/Documents/git/loyly`, or `~/Documents/git/bb-flux`. Follow the Löyly way of working: no plan entry, no code; `raw/` immutable (addenda only); firewall in `docs/wiki` and `docs/plan` (no tool, vendor, or path names); preserve all executable specs (`bin/loyly-clj spec` 59/59) and CodeScene 10.00/10.00.
```

## Quoted Three-Bucket Audit & Complectings Subject to Verification (R2)

1. **Bucket A (~6,500–8,500 LOC to remove):** Polyglot multi-runtime duplication, redundant oracle ports, smoke wrappers, and non-core scaffolding.
2. **Bucket B (~11,000 LOC to move into real plugins):** Plugin-declared capabilities (`senses-allure`, `oci-supply-chain`, `bayesian-posterior`, `qualitative-qda`, `codescene-health`, durable worker/panel orchestration) moved into physical `plugins/<id>/` packages communicating via plain files on disk (`checklist.json`, `scores.json`, `allure-results/*.json`, `oci.json`, `code-health.json`).
3. **Bucket C (~1,800 LOC irreducible core):** Minimal cycle state machine, clean-room fence, contract/verdict/audit validation, room sandbox, and plugin dispatch, atop the shared three-repository oracle (`harness/*.clj`, `harness/*.sh`).
4. **Two core complectings (to be verified and expanded if warranted):**
   - Core harness orchestration complected with optional plugins via closed dispatch switches and direct `require` calls instead of open file-based composition.
   - Generic harness logic complected with organism-specific policy and probe implementation (`loyly.project.loyly`).

## Traceability

- Slice plan: `harness/specs/05-harness-simplification/plan.md`
- Executable acceptance criteria: `harness/specs/05-harness-simplification/spec.feature`
- Plugin & organism decoupling protocol: `harness/specs/05-harness-simplification/plugin-protocol.md`
- Execution tickets: `harness/specs/05-harness-simplification/tickets.md`
- Pruned-branch decisions: `harness/specs/05-harness-simplification/decisions.md`
