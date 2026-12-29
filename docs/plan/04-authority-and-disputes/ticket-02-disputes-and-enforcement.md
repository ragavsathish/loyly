# Ticket 02: Evidence-backed disputes, explainable enforcement, and compliance boundary guard

Cites: `docs/plan/04-authority-and-disputes/plan.md`,
`docs/plan/04-authority-and-disputes/decisions.md` (`D2`, `D4`, `D6`, `D7`,
`D8`), `docs/wiki/pages/authority-and-disputes.md`, and
`raw/domain/soukanvuori/2022-work-order-103016-and-drift.md`.

## Objective

Make booking confirmations and enforcement actions first-class evidence in
disputes, route disputes to each house's configured first-stop arbiter with
board escalation, emit explainable and appealable automated enforcement events,
and guard automated remote heater commands behind a fail-closed
**SFS-EN 60335-2-53** compliance boundary.

## Behavior

1. **Dispute filing with immutable evidence snapshot (`D6`):**
   - A resident household may file a dispute referencing a specific booking in
     its house (and optionally a specific enforcement event on that booking).
   - At filing time, the system freezes an immutable evidence snapshot
     containing the booking identifier, house, household, slot coordinates
     (resource, weekday/date, time window), active rule revision and
     provenance, and booking/enforcement history known at filing time.
   - Later changes to or cancellation of the booking — or later board rule
     revisions — never alter the dispute's captured evidence snapshot.
   - Filing on an unknown booking or another household's booking is refused.
2. **Configurable first-stop arbitration, authorization, and board escalation
   (`D4`):**
   - Filing automatically routes the dispute in `OPEN` status to the house's
     configured first-stop arbiter (`manager`, `caretaker`, or `board`).
   - Only the currently assigned arbiter role may resolve (`UPHELD` or
     `DISMISSED`) the dispute, recording the resolving role and resolution
     note; residents and non-assigned roles are refused.
   - A first-stop `manager` or `caretaker` may escalate an open dispute to
     `board` with a reason, preserving the full escalation trail and
     transferring resolution authority to `board`.
3. **Explainable, appealable automated enforcement events (`D7`):**
   - Automated enforcement actions support `FEE`, `ACCESS_DENIAL`, and
     `POWER_CUTOFF`, and are permitted only when that kind is enabled in the
     house's active rule revision for the event date; unenabled kinds are
     refused.
   - Every permitted enforcement action emits an immutable enforcement event
     linking house, booking, household, kind, active rule revision, board
     provenance, explanation, and (for `FEE`) amount and currency — raising an
     invoicing signal referencing that enforcement event.
   - A resident can appeal an enforcement event by referencing it in a dispute.
     If the arbiter upholds the appeal, a compensating fee waiver invoicing
     signal is raised referencing the enforcement event and resolution while
     leaving the original enforcement event intact in audit history.
4. **Fail-closed SFS-EN 60335-2-53 compliance boundary guard (`D8`, `D2`):**
   - Every house defaults to `SFS-EN-60335-2-53` remote-heating compliance
     disabled (`enabled = false`).
   - Any automated remote heater command for a booking in a house without
     verified, board-recorded `SFS-EN-60335-2-53` compliance (jurisdiction +
     attestation reference) is refused by the compliance boundary guard citing
     `SFS-EN-60335-2-53`, recording a compliance refusal event while leaving
     the derived heater schedule view intact for manual operation.
   - Once the house's `board` records verified `SFS-EN-60335-2-53` compliance
     with jurisdiction and attestation reference, automated remote heater
     commands for confirmed bookings in that house are permitted and recorded
     with that compliance reference.
   - Both refused and permitted remote heater command attempts for a house
     remain readable on the house governance view alongside compliance status
     and revision history.

## Acceptance

Scenarios `@item-04-005` through `@item-04-010` in `spec.feature`.
