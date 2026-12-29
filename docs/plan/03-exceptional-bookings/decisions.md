# Decisions: slice 03-exceptional-bookings

A decision selects one branch and prunes alternatives
(`docs/wow/way-of-working.md` §6). These decisions settle how Slice 03 expresses
[exceptional-bookings](../../wiki/pages/exceptional-bookings.md) and
[slot-model](../../wiki/pages/slot-model.md) without inventing house policies
that the corpus leaves open.

## D1: Preserve OPEN money-model tension #1 as explicit per-house policy (`S`)

The live elicitation (`raw/domain/elicitation-2026-08-26.md`, tension 1) and
[exceptional-bookings](../../wiki/pages/exceptional-bookings.md) deliberately
leave the priority among utilisation, ecology, and fairness **OPEN**. Slice 03
expresses each monetary lever — named-transfer surcharge, cancel-first-slot to
save heat, cancelled-slot taker discount, no-show energy-waste penalty, and
emergency access fee reference — as independent toggles and price references in
a per-house money-model policy (`S` configuration). An ecology-first house and a
utilisation-first house can both run on the same core model without changing
domain rules. *Pruned:* hardcoding one universal priority order across
utilisation, ecology, and fairness, or inferring an undocumented surcharge or
discount formula.

## D2: Time-class caps are scoped to the class and kept independent of standing slots

Brf Masthugget's verbatim rule limits each apartment to one active or upcoming
booking on the family-time class alone (`raw/domain/public/brf-masthugget.md`).
Accordingly, a time-class cap counts only active or upcoming bookings within
that named time class. Holding a standing weekly slot in another class (or an
unclassed standing slot from Slice 01) neither consumes nor is blocked by a
time-class cap, and cancelling or completing an active class booking immediately
restores eligibility. Per `INV-3`, time-class cap evaluation lives in the single
booking decision point alongside standing-slot caps. *Pruned:* combining
standing slots and family-time bookings into one global per-apartment counter.

## D3: Gender-separated hours are modelled as non-bookable open shared time classes

Weekday gender-separated sauna hours (such as Masthugget's women's and men's
hours) appear on the resource's weekly calendar so residents know when the sauna
is open and heated for shared use, but they do not accept individual household
reservations. Attempting to book an `open_shared` time class individually is
refused with the class name and guidance toward bookable classes. *Pruned:*
hiding gender-separated hours from the schedule or forcing households to reserve
shared open hours individually.

## D4: Named transfers (`överlåta`) are distinct from Slice 02 open releases

Slice 02's single-occurrence release (`FREE` or `SALE`) publishes an occurrence
to an open pool for any resident to claim first. Slice 03's named transfer hands
a specific dated turn directly from the current holder to one named recipient
household, leaves any recurring standing slot with the original holder, updates
all derived views immediately, and emits a transfer surcharge invoicing signal
when enabled by the house money-model policy. Both mechanisms coexist cleanly on
dated turns. *Pruned:* forcing named transfers through the public claim pool or
mutating the recurring standing-slot holding on a one-turn transfer.

## D5: Heat-saving cancellation applies strictly to the first active slot in a date's heating sequence

The elicitation grounds heat-saving cancellation in energy conservation: only
cancelling the **first** active booked slot in a dressing room's dated sequence
allows the heater to start later (`raw/domain/elicitation-2026-08-26.md`,
"Money"). Cancelling a middle or trailing slot while an earlier slot remains
active cannot delay heat-up, so heat-saving cancellation on a non-first slot is
refused. If another household subsequently takes over a heat-saving cancelled
slot, heating for that slot is restored immediately in the derived heater
schedule, and the taker receives the configured taker-discount invoicing signal
when enabled. *Pruned:* allowing any arbitrary slot in the middle of an active
evening to claim heat-saving cancellation, or leaving the heater schedule
out of sync after cancellation or takeover.

## D6: Invoicing signals for surcharges, discounts, penalties, and emergency fees carry price references, not hardcoded currency math

Consistent with Slice 01 (`plan.md`), Slice 02 (`D5`), and Soukanvuori's
decoupled billing role, the booking domain never calculates currency totals or
renders invoices. Named-transfer surcharges, cancelled-slot taker discounts,
no-show energy-waste penalties, and emergency access fees (such as Masthugget's
documented 1,200 kr emergency access tariff) are emitted as invoicing signals
carrying the payer household, target turn or enforcement record, charge basis,
and the house's configured price reference. *Pruned:* embedding fixed currency
amounts or payment collection inside the booking domain.

## D7: No-shows and emergency access events are first-class auditable records

Per [authority-and-disputes](../../wiki/pages/authority-and-disputes.md), every
enforcement action must tie to a rule and booking context so it can be explained
and appealed. Recording a no-show or an exceptional/emergency access event
stores an auditable record naming the household, dressing room, date, recording
role (caretaker or manager), and cited access rule; any resulting penalty or
emergency-access fee invoicing signal is derived directly from that record and
the house's active money policy. *Pruned:* ad-hoc billing charges detached from
any recorded turn or enforcement event.

## D8: A named time class carries independent slot schedules per weekday

As shown in `@item-03-001` (`docs/plan/03-exceptional-bookings/spec.feature`) and
[slot-model](../../wiki/pages/slot-model.md), a single time-class name (such as
`family`) may be configured with different slot start times on different
weekdays — for example Saturday at 14:00 and 15:30 alongside Sunday at 14:00.
Configuring slot starts for one weekday (or subset of weekdays) under an
existing time-class name MUST preserve that class's slot schedule on all other
weekdays rather than overwriting them. *Pruned:* keying a time-class rule solely
by dressing room and class name with one shared slot list across all weekdays,
which causes saving Sunday's schedule to erase Saturday's slots.

## D9: Refused heat-saving cancellation is atomic across all derived views

Extending D5, when a household requests a heat-saving cancellation on a slot
that is not the first active slot in the dressing room's heating sequence (or
when any cancellation or transfer is refused), the refusal MUST be strictly
atomic. No underlying booking or occurrence state may be partially mutated, and
all derived views — the posted slot list (including held status and booking
reference), the heater schedule, and the invoicing signals — MUST remain
completely unchanged from their pre-request state. *Pruned:* mutating or
clearing an occurrence record before verifying sequence position, which alters
the posted slot list or drops the booking reference even when the cancellation
is refused.

## D10: Recording no-shows and emergency access requires an authorized staff or governance role

Extending D7, recording a turn no-show or an exceptional or emergency access
event creates an auditable enforcement record that can raise penalty or
emergency-access fee invoicing signals. Only authorized staff and governance
roles (`caretaker`, `manager`, or `board`) may record these events. Any request
submitted by a `resident`, an unrecognized role, or a caller omitting the
acting role MUST fail closed and be refused without recording an event or
raising any invoicing signal. *Pruned:* accepting no-show or emergency-access
records from residents or callers omitting an acting role.
