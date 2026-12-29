# Slice 03: Exceptional bookings — time classes, transfers, heat saving, and access fees

status: ready-for-development

## Goal

Extend the standing-slot and single-occurrence substrate of `01-booking-core`
and `02-slot-lifecycle` with the domain rules from
[exceptional-bookings](../../wiki/pages/exceptional-bookings.md) and
[slot-model](../../wiki/pages/slot-model.md):

1. **Special time classes and class-scoped caps:** A bookable dressing room's
   weekly calendar carries configurable time classes — such as weekday
   gender-separated open hours and weekend bookable family times — with rules
   and per-apartment booking caps scoped to a time class rather than only to a
   resource or the whole sauna.
2. **Named transfers (`överlåta`):** A household holding a dated turn may hand
   that turn directly to a named recipient household, updating all derived views
   and emitting a configurable transfer surcharge invoicing signal without
   altering any recurring standing slot.
3. **Cancel-first-slot-to-save-heat and taker discount:** The first active
   booked turn in a dressing room's heating sequence on a date may be cancelled
   to delay heating and save energy; another household may take over that
   cancelled turn, restoring heating and receiving a configured taker-discount
   invoicing signal.
4. **No-show energy-waste penalty (`straffavgift`) and per-house money policy:**
   The live elicitation leaves the money-model tension among utilisation,
   ecology, and fairness **OPEN**. Rather than hardcoding one universal
   priority, each house configures its own money-model policy (enabling or
   disabling transfer surcharge, heat-saving cancellation, taker discount, and
   no-show energy-waste penalty independently).
5. **Priced exceptional and emergency access:** Recording an exceptional or
   emergency access event creates an auditable enforcement record naming the
   household, resource, date, and cited access rule, paired with a linked
   invoicing signal carrying the house's configured fee reference.

Throughout every flow, the weekly schedule, posted slot list, heater schedule,
enforcement ledger, and invoicing signals remain read-time derived views over
the single booking and enforcement record and can never disagree.

## References

- `docs/wiki/index.md`
- [exceptional-bookings](../../wiki/pages/exceptional-bookings.md) (special time
  classes, Masthugget family-time cap, named transfer with surcharge, no-show
  energy-waste penalty, cancel-first-slot-to-save-heat with taker discount,
  OPEN money-model tension #1, and Masthugget 1,200 kr emergency access fee)
- [slot-model](../../wiki/pages/slot-model.md) (bookable dressing-room
  resources, per-resource availability, and rules scoped to time classes)
- [actors-and-fairness](../../wiki/pages/actors-and-fairness.md) (household unit
  as booker, caretaker and manager operating roles, and scoped fairness caps)
- [authority-and-disputes](../../wiki/pages/authority-and-disputes.md)
  (enforcement events tied to a rule and booking so they can be explained and
  appealed)
- [slot-lifecycle-and-billing](../../wiki/pages/slot-lifecycle-and-billing.md)
  (single-occurrence release vs standing slot, invoicing signal as a domain
  event decoupled from booking)
- `docs/plan/01-booking-core/plan.md` and `decisions.md` (`D1`–`D5`)
- `docs/plan/02-slot-lifecycle/plan.md` and `decisions.md` (`D1`–`D11`)

## Domain rules (U / S)

- **U** Time classes exist on a bookable resource's weekly calendar, and rules
  (individual bookability, open shared access, and per-household booking caps)
  can scope to a time class independently of standing slots.
- **S** Which time classes a house runs (for example weekday gender-separated
  hours and weekend bookable family times), their weekday schedules, and any
  per-household cap per class (such as Masthugget's one active or upcoming
  family-time booking per apartment) are per-house configuration.
- **U** A named transfer hands a single dated turn to a named recipient
  household without transferring any underlying recurring standing slot, and
  updates the posted list, heater schedule, and invoicing signals together.
- **U** Only the first active booked turn in a dressing room's dated heating
  sequence can be cancelled to save heat; cancelling it delays the derived
  heater schedule, a subsequent takeover restores heating for that turn, and
  refusing a non-first cancellation leaves the posted slot list, booking
  reference, heater schedule, and invoicing signals completely unchanged
  (see D9).
- **U** A recorded no-show and an exceptional or emergency access event are
  first-class auditable records naming the household, dressing room, date, and
  rule, from which any invoicing signals are derived; only authorized staff or
  governance roles (`caretaker`, `manager`, or `board`) may record them, and
  requests from a resident or omitting the acting role fail closed (see D10).
- **S** The house's money-model policy — whether named transfers carry a
  surcharge, whether first-slot heat-saving cancellation is permitted, whether a
  cancelled-slot taker receives a discount, whether a no-show raises an
  energy-waste penalty, and what price references each lever and emergency
  access carry — is per-house configuration, preserving OPEN tension #1 without
  imposing a universal priority.

## Scope

**In:**

- Configuring time classes (`bookable` vs `open_shared`) and optional
  per-household active/upcoming booking caps on a dressing room's schedule
- Showing time classes on the weekly schedule and refusing individual household
  bookings on open shared (gender-separated) hours
- Booking and cancelling dated time-class slots under a time-class-scoped cap
  while keeping standing weekly slots counted separately
- Named turn transfers to a specific recipient household with derived-view
  updates and configurable transfer surcharge invoicing signals
- Cancelling the first active booked slot in a heating sequence to save heat
  (with refusal for non-first slots) and adjusting the derived heater schedule
- Taking over a heat-saving cancelled slot, restoring the heater schedule, and
  emitting a configured taker-discount invoicing signal
- Recording turn no-shows and emitting an energy-waste penalty invoicing signal
  when enabled by house policy
- Configuring and inspecting per-house money-model policies across distinct
  houses without hardcoding a single universal priority
- Recording priced exceptional or emergency access events tied to a cited access
  rule and raising linked emergency-access fee invoicing signals

**Out (non-goals):**

- Settling OPEN tension #1 with a single product-wide fee priority (houses
  choose their own combination via `S` configuration; see `decisions.md` `D1`)
- Monetary arithmetic, currency conversion, invoice layout, and payment
  collection (billing stays decoupled; invoicing signals carry payer, target,
  charge basis, and price reference per Slice 01/02)
- Board governance revision history, effective-dated rule versioning, dispute
  arbitration workflows, and physical heater compliance interlocks (covered in
  Slice 04 `04-authority-and-disputes`)
- Physical key-fob tap hardware and booking-board enclosure design (OPEN
  tension #3 in `raw/domain/elicitation-2026-08-26.md`)
- Replacing Slice 02's open-pool single-occurrence release (`FREE`/`SALE`) or
  scarcity forfeit queue (both remain intact alongside Slice 03)

## Acceptance

`spec.feature` in this directory (`@item-03-001` through `@item-03-010`),
alongside all Slice `01` (`@item-01-001` through `@item-01-011`) and Slice `02`
scenarios.

## Tickets

- `ticket-01-time-classes.md`: time-class configuration, schedule visibility,
  gender-separated open hours refusal, and class-scoped per-apartment booking
  caps independent of standing slots
- `ticket-02-transfers-and-access.md`: named turn transfers, first-slot
  heat-saving cancellation and discounted takeover, no-show energy-waste
  penalty, per-house money-model policy, and priced emergency access enforcement
