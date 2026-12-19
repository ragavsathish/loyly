# Ticket 01: Single-occurrence release (FREE and SALE)

## Objective

Allow the holder of a standing weekly slot to release a single dated week's
occurrence in `FREE` or `SALE` mode, allow withdrawal before another household
claims it, allow another household to claim it safely under concurrency, and
derive all views (weekly schedule, posted list, heater schedule, invoicing
signals) from the single booking and occurrence record.

## Behavior

1. **Distinct object:** A standing slot repeats every week; a released
   occurrence identifies one specific week (date) of that standing slot.
   Releasing an occurrence never changes the standing slot's `HELD` status.
2. **Release modes & date validation (`D12`):**
   - `FREE`: offered for any other household to claim at no charge; the
     original holder remains billed for their normal standing-slot fee.
   - `SALE`: offered for another household to buy; claiming raises a distinct
     resale invoicing signal naming the buyer as payer, the occurrence
     coordinate (room, weekday, start time, week/date), and the resale charge
     basis / price reference.
   - **Weekday match:** Releasing a dated occurrence verifies that the date's
     calendar weekday matches the standing slot's weekday and refuses a
     mismatched date clearly naming both weekdays.
   - **Self-held standing-slot refusal:** Re-requesting a standing slot already
     held by the same household explains that the household itself already holds
     it rather than attributing it to another household.
3. **Withdrawal (`D10`):** While `RELEASED` (unclaimed), the original holder
   may withdraw the release, returning that occurrence to `SCHEDULED`. Once
   `TAKEN`, withdrawal is refused.
4. **Claim & concurrency:** Only an unclaimed `RELEASED` occurrence may be
   claimed, and the original holder cannot claim their own release. Two
   households racing to claim the same released occurrence simultaneously must
   result in exactly one confirmation and one refusal across 100 runs.
5. **Derived views:** For the released/claimed week, the posted list and heater
   schedule reflect the active user for that occurrence (and the invoicing
   signal reflects either the normal fee alone for `FREE` or the normal fee plus
   buyer resale signal for `SALE`). Unclaimed releases still heat/bill per the
   holder's normal standing slot unless otherwise configured.

## Acceptance

Scenarios `@item-02-001` through `@item-02-005`, `@item-02-012`, `@item-02-013`,
and `@item-02-014` in `spec.feature`.
