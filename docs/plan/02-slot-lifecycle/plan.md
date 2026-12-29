# Slice 02: Slot lifecycle — single-occurrence release and scarcity forfeit

status: ready-for-development

## Goal

Extend the standing-slot substrate of `01-booking-core` with the two generic
self-service lifecycle rules from the 2026-08-26 product-owner decisions:

1. **Single-occurrence release (`FREE` or `SALE`):** A standing-slot holder who
   cannot use one specific week can release that single occurrence for another
   household to claim — or withdraw the offer before it is claimed — without
   affecting their recurring standing slot.
2. **Scarcity forfeit with FIFO queue and two nested clocks:** When the entire
   house is full, a household joins the FIFO waiting queue, and an existing
   holder has more than one standing slot, one of their holdings enters
   `UNDER_NOTICE`. The holder has a configurable **choose clock** (default 2
   weeks) to pick which slot to give up before the choice passes to the
   queue-head; the slot stays held until the configurable **notice clock**
   (default 1 month) elapses, then reassigns to the confirming queue-head — or
   returns to `HELD` if the queue empties before lapse.

Throughout both lifecycles, the posted list, heater schedule, and invoicing
signals (normal standing-slot fee and occurrence resale) remain read-time
derived views over the single booking/occurrence record and can never disagree.

## References

- `docs/wiki/index.md` and
  [slot-lifecycle-and-billing](../../wiki/pages/slot-lifecycle-and-billing.md)
  (two distinct domain objects: standing slot vs released occurrence; scarcity
  forfeit with two nested clocks; `FREE`/`SALE` release modes; invoicing signal
  as a domain event; the ten open questions settled in `decisions.md`)
- `docs/plan/01-booking-core/plan.md` and `decisions.md` (`D1`–`D8`)

## Scope

**In:**

- Releasing a single dated week occurrence of a standing slot in `FREE` or
  `SALE` mode (`SCHEDULED → RELEASED → TAKEN | UNCLAIMED`)
- Withdrawing an unclaimed release (`RELEASED → SCHEDULED`)
- Claiming a released occurrence (including concurrent claim race safety)
- Derived views reflecting the effective single-week occurrence state on
  date-specific views (unclaimed releases never shown as held or heated for the
  standing holder, claimed occurrences naming the claiming household on both
  the dated posted list and dated heater schedule, and date-scoped invoicing
  signals including only charges for that date; see `D13`), while raising a
  distinct resale invoicing signal on claimed `SALE` occurrences and keeping
  the standing holder's normal fee on `FREE` releases
- FIFO waiting queue when the house is full
- Scarcity forfeit trigger (`HELD → UNDER_NOTICE → LAPSED / REASSIGNED`) for
  households holding more than one standing slot (one slot under notice at a
  time)
- Nested configurable choose clock and notice clock, queue-head confirm/decline
  cascade, and notice withdrawal if the queue empties before lapse

**Out:**

- Fee amounts, payment collection, and invoice rendering (pricing remains on
  the billing side; invoicing signals carry payer, target, and charge basis /
  price reference)
- Special time classes (family hours, gender-separated hours) and household-to-
  household permanent transfers
- Replacing Soukanvuori's manager-mediated channel (channel stays decoupled per
  Slice 01 `D2`)

## Acceptance

`spec.feature` in this directory (`@item-02-001` through `@item-02-014`),
alongside all Slice `01` scenarios (`@item-01-001` through `@item-01-011`).

## Tickets

- `ticket-01-occurrence-release.md`: single-occurrence release (`FREE`/`SALE`),
  withdrawal, claiming, concurrency race, and derived views / resale signal
- `ticket-02-scarcity-forfeit.md`: FIFO waiting queue, scarcity trigger,
  choose & notice clocks, queue-head confirm/decline cascade, and notice
  withdrawal
