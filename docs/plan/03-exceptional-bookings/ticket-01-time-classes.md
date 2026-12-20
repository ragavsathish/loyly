# Ticket 01: Special time classes and class-scoped booking caps

Slice: `03-exceptional-bookings` (`plan.md`)

## Objective

Extend a dressing room's weekly calendar with configurable **time classes**
(`bookable` versus `open_shared`) and optional **per-household active/upcoming
booking caps** scoped to a time class, keeping standing weekly slots separate
and maintaining full derived-view agreement across the weekly schedule, posted
slot list, heater schedule, and invoicing signals.

## Behavior

1. **Time-class configuration (`S`):** A manager configures named time classes
   on a dressing room for chosen weekdays and slot start times, declaring each
   class's access mode (`bookable` or `open_shared`) and an optional positive
   integer cap on active or upcoming bookings per apartment.
2. **Schedule visibility & shared-hours refusal (`D3`):** The weekly schedule
   shows each configured slot's time class and access mode (for example weekday
   gender-separated open hours alongside weekend bookable family times).
   Requesting an individual household booking on an `open_shared` time class is
   refused, naming the time class and pointing the resident toward bookable
   classes.
3. **Class-scoped per-apartment cap (`D2`, `INV-3`):** When a time class carries
   a cap (such as Masthugget's 1 active or upcoming family-time booking per
   apartment), the single booking decision point counts only that household's
   active or upcoming bookings in that time class:
   - Standing weekly slots held by the apartment never block booking a family
     time, and holding a family-time booking never consumes standing-slot
     entitlement.
   - Requesting a booking that would exceed the time-class cap is refused with
     a clear reason while preserving existing bookings intact.
4. **Cancellation restores cap eligibility:** Cancelling an upcoming time-class
   booking removes it from the posted slot list, heater schedule, and invoicing
   signals together, and immediately frees the apartment to book another slot
   in that time class.

## Constraints

- `INV-1`: Every time class, access mode, and cap comes from house
  configuration (`docs/wiki/pages/exceptional-bookings.md`,
  `docs/wiki/pages/slot-model.md`); no class schedule is hardcoded.
- `INV-3`: The time-class cap check lives in the single booking decision point.
- `INV-4`: Time-class slots remain named calendar values (dressing room, date
  or weekday, start time, configured length).

## Acceptance

Scenarios `@item-03-001` through `@item-03-003` in `spec.feature`.
