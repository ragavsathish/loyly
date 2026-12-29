# Decisions: slice 02-slot-lifecycle

These decisions settle all ten open product questions documented in
`docs/wiki/pages/slot-lifecycle-and-billing.md` (approved by the product owner
on 2026-11-28) before authoring `spec.feature`.

## D1: Slice 02 covers both single-occurrence release and scarcity forfeit

Single-occurrence release and scarcity forfeit both act on the standing-slot
substrate established in Slice 01 while enforcing the separation between a
**standing slot** (recurring right) and a **released occurrence** (one week's
use). Both ship together in Slice 02 so the full lifecycle and invoicing-signal
contract is verified end to end.

## D2: FIFO arrival ordering for the waiting queue (Wiki Q1)

The waiting queue is strictly **first-in, first-out (FIFO)** by request arrival
order. The earliest waiting household is the **queue-head**. *Pruned:* seniority
or need-based priority scoring.

## D3: House-wide full scarcity trigger (Wiki Q2)

Scarcity fires when **every bookable standing slot across the sauna's dressing
rooms is held** (`freeCount = 0` house-wide) **and** the waiting queue is
non-empty. While any free standing slot remains anywhere in the house, or while
the queue is empty, no forfeit notice fires. *Pruned:* per-dressing-room
scarcity triggers.

## D4: Threshold is any holding above one, one slot under notice at a time (Wiki Q3)

Whenever scarcity holds, any household holding **more than one** standing slot
(`count > 1`) is eligible for forfeit, with **at most one** of that household's
slots placed `UNDER_NOTICE` at a time. The remaining held slot(s) stay `HELD`.
*Pruned:* restricting the trigger to exactly two slots or forfeiting multiple
slots simultaneously.

## D5: Resale invoicing signals carry payer and price reference, not fee amounts (Wiki Q4, Q6)

Consistent with Slice 01 (`plan.md` and Soukanvuori's decoupled
`vastikekirjanpitaja`), pricing stays on the billing side. A claimed `SALE`
occurrence emits an invoicing signal carrying the **buyer as payer**, the
**specific occurrence coordinate** (dressing room, weekday, start time, and
week/date), and an explicit **resale charge basis / price reference** so billing
can price and collect it. *Pruned:* holder-set or house-hardcoded currency
amounts inside the booking domain.

## D6: Free releases keep the holder's normal fee with no resale charge (Wiki Q5)

When a standing-slot holder releases an occurrence in `FREE` mode, the holder
continues to pay their normal standing-slot fee and the claiming household owes
nothing. No resale invoicing signal is raised and no fee credit is invented.

## D7: Generic self-service capability layered over Slice 01 (Wiki Q7)

Occurrence release, the waiting queue, and scarcity forfeit are generic
self-service product capabilities layered over Slice 01's standing-slot model.
Cooperatives using manager mediation (such as Soukanvuori) remain a channel
configuration per Slice 01 `D2` rather than a separate domain model.

## D8: Notice is withdrawn if the queue empties before the notice clock elapses (Wiki Q8)

If the scarcity condition clears before the notice clock elapses — because the
queue becomes empty (for example, all waiting households leave or decline) — the
pending notice is **withdrawn** and the slot returns to `HELD` with its original
holder. *Pruned:* unconditional lapse after queue departure.

## D9: Queue-head decline cascades to the next queued household (Wiki Q9)

When a queue-head **declines (cancels)** an offered `UNDER_NOTICE` slot, that
household leaves the offer and the same notice slot is offered to the **next
household in the FIFO queue**. If no waiting household remains, `D8` applies:
the notice is withdrawn and the original holder retains the slot as `HELD`.
*Pruned:* returning declined notice slots to an unqueued open pool while a queue
still exists, or forcing lapse with no taker.

## D10: Unclaimed released occurrences are withdrawable (Wiki Q10)

A standing-slot holder who released a single occurrence (`FREE` or `SALE`) may
**withdraw** that release at any time while it is still `RELEASED` (unclaimed),
returning that week's occurrence to `SCHEDULED` for the original holder. Once a
taker has claimed the occurrence (`TAKEN`), withdrawal is refused.

## D11: Configurable, deterministically observable clocks

The choose clock (default `14 days` / 2 weeks) and notice clock (default
`30 days` / 1 month) are configuration values, and clock-dependent transitions
must be deterministically observable through the public surface (for example via
an explicit evaluation timestamp or clock configuration) so tests and black-box
graders can verify both deadlines without waiting real weeks.

## D12: Cycle 14 backlog — discoverable queue-head confirmation, weekday-date validation, and self-held refusal wording

Three concrete usability and validation gaps surfaced during Cycle 14 black-box
grading and are settled here so every clean-room build closes them cleanly:

1. **Discoverable queue-head confirmation (`02-009`, `02-010`):** Confirming
   taking an offered notice slot must be directly reachable from the
   waiting-queue screen as a first-class declared resident action alongside
   joining, leaving, choosing, and declining, with clear confirmation and
   refusal wording. *Pruned:* hiding queue-head confirmation off the waiting-queue
   screen or leaving residents unable to confirm an offered notice slot through
   the advertised controls.
2. **Weekday-date validation on single-occurrence release (`02-013`):**
   Releasing a single dated occurrence must verify that the chosen calendar date
   actually falls on the standing slot's weekday. When the calendar date falls
   on a different weekday, the request must be refused with a clear message
   naming both the date's actual weekday and the standing slot's expected
   weekday. *Pruned:* accepting mismatched date/weekday pairs and publishing
   phantom occurrences.
3. **Self-held standing-slot refusal wording (`02-014`):** When a household
   requests a standing slot that it already holds itself, the refusal must state
   clearly that the household itself already holds that slot rather than stating
   that another household holds it. *Pruned:* reusing the generic "held by
   another household" refusal when the requester is the current holder.

## D13: Date-specific derived views reflect occurrence state and scope billing signals to that date

Because the posted slot list, heater schedule, and invoicing signals are
read-time derived views over the single booking and occurrence record, every
date-specific view MUST project the effective single-week occurrence state for
that calendar date rather than echoing the recurring standing slot unchanged:

1. **Unclaimed released occurrence (`02-001`):** While a single week's
   occurrence is released and unclaimed, date-specific views for that date MUST
   show the occurrence as released and available — never as held or heated for
   the standing holder — while the recurring standing slot remains held for
   subsequent weeks.
2. **Claimed single-week occurrence (`02-002`):** Once another household claims
   a released occurrence, both the dated posted slot list and the dated heater
   schedule for that date MUST name the claiming household rather than the
   standing holder, while the standing holder retains the recurring slot for
   other weeks and keeps their normal standing-slot fee.
3. **Date-scoped invoicing signals (`02-003`):** When invoicing signals are
   inspected for a specific calendar date, the view MUST include only charges
   applicable to that date and MUST NOT leak standing-slot or occurrence
   signals belonging to other dates.

*Pruned:* showing unclaimed released dates as held or heated for the standing
holder, disagreeing between the dated posted list and dated heater schedule on
who uses a claimed occurrence, or leaking charges from other dates into a
date-scoped view.
