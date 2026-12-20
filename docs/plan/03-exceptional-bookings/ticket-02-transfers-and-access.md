# Ticket 02: Named transfers, heat-saving cancellations, money policy, and emergency access

Slice: `03-exceptional-bookings` (`plan.md`)

## Objective

Implement named single-turn transfers (`överlåta`), first-slot heat-saving
cancellations with heater-schedule adjustment and discounted takeovers,
caretaker/manager no-show recording with configurable energy-waste penalty,
per-house money-model policy configuration (preserving OPEN tension #1), and
auditable priced emergency access enforcement events linked to invoicing
signals.

## Behavior

1. **Per-house money-model policy (`D1`, `S`):** Each house configures and
   exposes its own money-model policy with independent toggles and price
   references for:
   - named transfers and transfer surcharge (`transfer_surcharge_ref`),
   - cancel-first-slot-to-save-heat,
   - cancelled-slot taker discount (`taker_discount_ref`),
   - no-show energy-waste penalty (`no_show_penalty_ref`), and
   - emergency access fee (`emergency_access_fee_ref`).
   Enabled fee or discount levers must declare a price reference (`D6`). Two
   houses with different priorities (such as ecology-first versus
   utilisation-first) operate side by side without hardcoding one priority.
2. **Named turn transfer (`D4`):** When enabled by house policy, the current
   holder of a dated turn transfers that single turn to a named recipient
   apartment (distinct from themselves). The posted slot list and heater
   schedule immediately reflect the recipient, invoicing signals record the
   paid transfer plus any configured transfer surcharge reference, and any
   underlying recurring standing slot stays with the original holder.
3. **First-slot heat-saving cancel and discounted takeover (`D5`):**
   - Only the **first** active booked turn on a dressing room for a given date
     may be cancelled to save heat; attempting heat-saving cancellation on a
     later turn while an earlier turn is still active is refused.
   - Cancelling the first turn marks it `cancelled_heat_saving` and immediately
     trims the derived heater schedule so heating starts for the next active
     turn (or stays off if none remain).
   - Another household may take over a `cancelled_heat_saving` turn, updating
     the posted slot list, restoring heating for that window in the derived
     heater schedule, and raising an invoicing signal naming the taker with the
     configured taker-discount reference when enabled.
4. **No-show energy-waste penalty (`D7`):** A caretaker or manager records a
   no-show for a confirmed turn. When the house policy enables the energy-waste
   penalty, an invoicing signal is raised naming the booked household with the
   configured penalty reference; when disabled, the unused turn is recorded
   with no penalty signal.
5. **Priced exceptional and emergency access (`D6`, `D7`):** A caretaker or
   manager records an emergency access event naming the household, dressing
   room, date, recording role, optional turn reference, and non-empty cited
   access rule. Recording the event appends it to the auditable enforcement
   ledger and raises a matching invoicing signal carrying the house's
   configured emergency access fee reference so the charge can be explained and
   appealed.

## Constraints

- `INV-1`: Preserves OPEN tension #1 from `docs/wiki/pages/exceptional-bookings.md`
  as per-house `S` configuration; never invents a universal fee priority.
- `INV-4`: Dated turns and enforcement records use named calendar coordinates
  (dressing room, date, start time).
- `INV-5`: Tests derive directly from `spec.feature`.

## Acceptance

Scenarios `@item-03-004` through `@item-03-010` in `spec.feature`.
