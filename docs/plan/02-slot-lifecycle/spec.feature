Feature: Slot lifecycle — occurrence release and scarcity forfeit
  A standing weekly slot is a recurring right held across weeks, whereas a
  single week's occurrence is one dated instance of that right. A holder may
  release one occurrence (FREE or SALE) or withdraw it before it is claimed,
  without affecting their standing slot. Under house-wide scarcity with a FIFO
  waiting queue, a multi-slot holder has one standing slot placed under notice
  governed by two nested configurable clocks: a choose clock and a notice clock.
  The posted slot list, heater schedule, and invoicing signals remain read-time
  derived views over the single booking and occurrence record.

  Rule: A standing-slot holder may release a single week's occurrence without losing the standing slot

    @item-02-001
    Scenario: Releasing one occurrence as FREE offers that week while keeping the standing slot held
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      When the household in apartment 12 releases the occurrence on 2026-12-01 in FREE mode
      Then the occurrence on 2026-12-01 is listed as released and available in FREE mode and does not appear as held or heated for apartment 12 on date-specific views for 2026-12-01
      And the standing slot for Tuesday 17:00 in pukuhuone 8 remains held by apartment 12 for subsequent weeks

    @item-02-002
    Scenario: Claiming a FREE released occurrence grants that week at no charge while the holder keeps their normal fee
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      And apartment 12 has released the occurrence on 2026-12-01 in FREE mode
      When the household in apartment 3 claims the released occurrence on 2026-12-01
      Then the occurrence on 2026-12-01 is taken by apartment 3, and both the dated posted slot list and the dated heater schedule for 2026-12-01 name apartment 3 rather than apartment 12
      And the standing slot remains held by apartment 12 for following weeks
      And the invoicing signals keep apartment 12 as payer for the normal standing slot with no resale charge for apartment 3

    @item-02-003
    Scenario: Claiming a SALE released occurrence raises a resale invoicing signal for the buyer
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      And apartment 12 has released the occurrence on 2026-12-01 in SALE mode
      When the household in apartment 3 claims the released occurrence on 2026-12-01
      Then the occurrence on 2026-12-01 is taken by apartment 3
      And the standing slot remains held by apartment 12
      And an invoicing signal is raised naming apartment 3 as payer for the occurrence resale on 2026-12-01 with a price reference, and date-scoped invoicing signals for any calendar date include only charges applicable to that date

    @item-02-004
    Scenario: A holder can withdraw an unclaimed released occurrence before another household claims it
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      And apartment 12 has released the occurrence on 2026-12-01 in SALE mode
      When the household in apartment 12 withdraws the release for 2026-12-01 before anyone claims it
      Then the occurrence on 2026-12-01 returns to scheduled for apartment 12
      And it is no longer offered to other households

    @item-02-005
    Scenario: A claimed occurrence cannot be claimed by another household or withdrawn by the original holder
      Given the household in apartment 12 released the occurrence on 2026-12-01 in FREE mode
      And the household in apartment 3 has claimed the occurrence on 2026-12-01
      When the household in apartment 7 tries to claim the occurrence on 2026-12-01
      And the household in apartment 12 tries to withdraw the release for 2026-12-01
      Then both requests are refused because the occurrence is already taken
      And apartment 3 remains the taker for 2026-12-01

  Rule: House-wide scarcity with a FIFO queue places one slot of a multi-slot holder under notice

    @item-02-006
    Scenario: Joining the queue triggers UNDER_NOTICE only when the house is full and a household holds more than one slot
      Given every bookable standing slot in the house is held
      And the household in apartment 12 holds two standing slots
      When the household in apartment 20 joins the waiting queue
      Then apartment 20 is the queue-head in FIFO order
      And exactly one of apartment 12's holdings enters UNDER_NOTICE with both the choose clock and notice clock running
      And apartment 12's other standing slot remains HELD

    @item-02-007
    Scenario: Within the choose clock the multi-slot holder picks which standing slot to give up
      Given apartment 12 holds Tuesday 17:00 in pukuhuone 8 and Thursday 17:00 in pukuhuone 9
      And scarcity notice is active for apartment 12 with apartment 20 as queue-head
      When apartment 12 chooses Thursday 17:00 in pukuhuone 9 before the choose clock elapses
      Then Thursday 17:00 in pukuhuone 9 is fixed as the notice slot
      And Tuesday 17:00 in pukuhuone 8 remains plain HELD for apartment 12
      And apartment 12 still holds Thursday 17:00 in pukuhuone 9 until the notice clock elapses

    @item-02-008
    Scenario: Missing the choose clock transfers the right to choose to the FIFO queue-head
      Given apartment 12 holds Tuesday 17:00 in pukuhuone 8 and Thursday 17:00 in pukuhuone 9
      And scarcity notice is active for apartment 12 with apartment 20 as queue-head
      When the choose clock elapses without a choice from apartment 12
      Then the right to choose passes to queue-head apartment 20
      And when apartment 20 selects Tuesday 17:00 in pukuhuone 8 it becomes the fixed notice slot
      And Thursday 17:00 in pukuhuone 9 returns to plain HELD for apartment 12

    @item-02-009
    Scenario: Elapsed notice clock reassigns a confirmed notice slot to the queue-head across all derived views
      Given Thursday 17:00 in pukuhuone 9 is fixed as the notice slot for apartment 12
      And queue-head apartment 20 has confirmed taking Thursday 17:00 in pukuhuone 9
      When the notice clock elapses
      Then Thursday 17:00 in pukuhuone 9 lapses from apartment 12 and is held by apartment 20
      And the posted slot list, heater schedule, and invoicing signals all show apartment 20 as holder and payer with no disagreement
      And apartment 20 is removed from the waiting queue

  Rule: Queue-head declines and emptied queues resolve notice without orphaned slots

    @item-02-010
    Scenario: When the queue-head declines an offered notice slot the offer passes to the next household in the FIFO queue
      Given Thursday 17:00 in pukuhuone 9 is fixed as the notice slot for apartment 12
      And the FIFO waiting queue contains apartment 20 followed by apartment 21
      When queue-head apartment 20 declines the offered notice slot
      Then apartment 21 becomes the active queue-head offered Thursday 17:00 in pukuhuone 9
      And when apartment 21 confirms and the notice clock elapses the slot is reassigned to apartment 21

    @item-02-011
    Scenario: When the queue empties before the notice clock elapses the notice is withdrawn and the holder keeps the slot
      Given Thursday 17:00 in pukuhuone 9 is under notice for apartment 12 with only apartment 20 in the queue
      When apartment 20 leaves the queue or declines before the notice clock elapses
      Then the waiting queue is empty
      And the forfeit notice is withdrawn
      And Thursday 17:00 in pukuhuone 9 returns to HELD for apartment 12

  Rule: Concurrent occurrence claims leave exactly one taker across repeated runs

    @item-02-012
    Scenario: Two households racing to claim the same released occurrence confirm exactly one taker across 100 runs
      Given a released occurrence is available at the start of every run
      When two households submit overlapping claim requests for the same released occurrence 100 times
      Then all 100 runs confirm exactly one taker and refuse the other
      And no run confirms both takers or refuses both
      And no derived view shows two takers for the occurrence

  Rule: Occurrence dates must match the standing slot's weekday and self-held requests must explain ownership clearly

    @item-02-013
    Scenario: Releasing an occurrence on a date whose calendar weekday does not match the standing slot's weekday is refused
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      When the household in apartment 12 attempts to release the occurrence on 2026-12-23 in FREE mode for the Tuesday 17:00 standing slot in pukuhuone 8
      Then the request is refused with a message naming that 2026-12-23 is a Wednesday rather than a Tuesday
      And no occurrence is released for 2026-12-23

    @item-02-014
    Scenario: Re-requesting a standing slot already held by the same household explains that the household already holds it
      Given the household in apartment 12 holds the Tuesday 17:00 standing slot in pukuhuone 8
      When the household in apartment 12 requests the Tuesday 17:00 standing slot in pukuhuone 8 again
      Then the request is refused with a message stating that apartment 12 itself already holds that standing slot rather than another household
      And apartment 12 continues to hold the Tuesday 17:00 standing slot in pukuhuone 8
