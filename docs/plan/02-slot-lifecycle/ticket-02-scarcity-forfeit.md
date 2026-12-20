# Ticket 02: Scarcity forfeit, FIFO queue, and nested clocks

## Objective

Implement the FIFO waiting queue and scarcity-forfeit lifecycle (`HELD →
UNDER_NOTICE → LAPSED / REASSIGNED`, plus withdrawal back to `HELD`) with two
nested configurable clocks (`choose` clock and `notice` clock) and full
derived-view consistency.

## Behavior

1. **Waiting queue (`D2`):** Households may join or leave a FIFO waiting queue.
   The earliest queued household is the queue-head.
2. **Scarcity trigger (`D3`, `D4`):** When all bookable standing slots across
   the house are held (`freeCount = 0`), the queue is non-empty, and a
   household holds more than one standing slot, **one** of that household's
   holdings enters `UNDER_NOTICE` and both clocks start:
   - **Choose clock** (configurable, default 14 days): window for the holder to
     pick which of their standing slots will be given up.
   - **Notice clock** (configurable, default 30 days): window after which the
     identified slot actually lapses.
   The holder's other standing slot(s) remain `HELD`. While free slots exist or
   the queue is empty, scarcity does not fire.
3. **Choice ownership:**
   - If the holder chooses within the choose clock, the chosen slot becomes the
     fixed notice slot.
   - If the choose clock elapses with no choice from the holder, the right to
     choose passes to the queue-head, who selects which of the holder's slots
     to take.
4. **Queue-head confirmation, decline cascade, and withdrawal (`D8`, `D9`, `D12`):**
   - The queue-head **confirm-offer** action is directly reachable on the
     waiting-queue screen alongside join, leave, choose, and decline (`D12`).
   - When the queue-head **confirms** the identified notice slot, they become
     the designated incoming holder; once the notice clock elapses, the slot
     lapses from the original holder and is reassigned to the queue-head, and
     the posted list, heater schedule, and invoicing signals update together.
   - When the queue-head **declines**, the offer cascades to the next household
     in the FIFO queue.
   - If the queue empties before the notice clock elapses (all queued
     households leave or decline), the notice is **withdrawn** and the slot
     returns to `HELD` with its original holder.

## Acceptance

Scenarios `@item-02-006` through `@item-02-011` in `spec.feature`.
