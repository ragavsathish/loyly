# Ticket 01: Multi-house governance, effective-dated rule revisions, and tenure eligibility

Cites: `docs/plan/04-authority-and-disputes/plan.md`,
`docs/plan/04-authority-and-disputes/decisions.md` (`D1`, `D2`, `D3`, `D5`),
`docs/wiki/pages/authority-and-disputes.md`, and
`docs/wiki/pages/actors-and-fairness.md`.

## Objective

Model multi-house cooperative governance ("one product, many houses") so each
house maintains isolated policies, tenure booking rights, and an append-only
history of board-published, effective-dated rule and fee revisions with
governance provenance.

## Behavior

1. **Board-owned append-only rule revisions (`D1`, `D2`):**
   - Only the `board` role may publish a rule or fee revision for a house;
     attempts by residents, managers, or caretakers are refused with a clear
     authorization reason.
   - Each revision records: house identifier, unique revision identifier within
     that house, `effective_from` calendar date, standing-slot fee amount and
     currency, enabled enforcement kinds (and enforcement fee where applicable),
     and mandatory board decision provenance (for example `"Hallitus 2026-11-15
     #4"`).
   - Publishing a new revision appends to the house's governance history and
     never overwrites or deletes prior revisions. Re-using an existing revision
     identifier in the same house is refused.
2. **Effective-date rule resolution (`D1`):**
   - Evaluating the active rule and fee for a house on a given calendar date
     selects the latest published revision whose `effective_from` date is on or
     before the target date.
   - Bookings and billing evaluations dated before a new revision's effective
     date continue to apply the earlier revision; evaluations on or after the
     effective date apply the new revision.
3. **Multi-house configuration isolation (`D3`):**
   - Distinct houses (such as Finnish *asunto-osakeyhtiö* Soukanvuori, Swedish
     *bostadsrättsförening* Brf Masthugget, Norwegian *borettslag* Romolslia
     Borettslag, and Swedish rental Linden Rental) coexist inside one product
     instance.
   - Each house independently configures its tenure model, permitted booker
     tenure roles, fairness cap policy, booking channel mode, fee schedule,
     enabled enforcement kinds, and first-stop dispute arbiter (`manager`,
     `caretaker`, or `board`).
   - Publishing a revision or updating policy in one house never modifies any
     other house's active rules, fees, bookings, or arbiter configuration.
4. **Per-house tenure booking eligibility (`D5`):**
   - Booking requests check the requester's tenure role against the house's
     configured `allowed_booker_roles` (for example `shareholder` / *osakas* in
     a Finnish housing company, `tenant` / *hyresgäst* in a Swedish rental).
   - A role excluded by the house's tenure configuration (such as `guest` /
     *besökare*) is refused with a reason citing the house's tenure policy.

## Acceptance

Scenarios `@item-04-001` through `@item-04-004` in `spec.feature`.
