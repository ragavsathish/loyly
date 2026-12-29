Feature: Exceptional bookings — time classes, transfers, heat saving, and access fees
  A bookable dressing room's weekly calendar can carry named time classes with
  their own access modes and per-household booking caps. A household may hand a
  dated turn directly to a named recipient, cancel the first slot in a heating
  sequence to save heat, or take over a cancelled slot at a configured discount.
  No-show energy-waste penalties, surcharges, discounts, and priced emergency
  access events follow each house's configured money-model policy while keeping
  the schedule, posted slot list, heater schedule, enforcement ledger, and
  invoicing signals derived from one source of truth.

  Rule: A dressing room's weekly calendar carries configurable time classes with distinct visibility and booking rules

    @item-03-001
    Scenario: Configuring weekday gender-separated hours and weekend family times makes each time class visible and blocks individual booking on shared hours
      Given pukuhuone 8 is configured with weekday gender-separated open hours on Tuesday at 17:00 and Thursday at 17:00
      And pukuhuone 8 is configured with weekend bookable family times on Saturday at 14:00 and 15:30 and Sunday at 14:00
      When a resident views the weekly schedule for pukuhuone 8
      Then Tuesday at 17:00 and Thursday at 17:00 are shown as open shared gender-separated time classes
      And Saturday at 14:00, Saturday at 15:30, and Sunday at 14:00 are shown as bookable family times
      When the household in apartment 12 tries to book Tuesday 2026-12-08 at 17:00 individually
      Then the request is refused because that window belongs to an open shared gender-separated time class
      And the refusal directs the resident to bookable family times

    @item-03-002
    Scenario: A family-time booking cap limits each apartment to one active or upcoming family-time booking while keeping standing slots separate
      Given the house configures the family-time class with a cap of 1 active or upcoming booking per apartment
      And the household in apartment 12 already holds a standing weekly slot on Tuesday at 17:00 in pukuhuone 8
      When apartment 12 books the family-time slot on Saturday 2026-12-05 at 14:00 in pukuhuone 8
      Then the family-time booking on Saturday 2026-12-05 at 14:00 is confirmed for apartment 12
      And the posted slot list, heater schedule, and invoicing signals all include Saturday 2026-12-05 at 14:00 for apartment 12
      When apartment 12 requests a second upcoming family-time slot on Sunday 2026-12-06 at 14:00 in pukuhuone 8
      Then the second family-time request is refused because apartment 12 already holds 1 active or upcoming family-time booking
      And apartment 12 retains both its Tuesday standing weekly slot and its Saturday 2026-12-05 family-time booking

    @item-03-003
    Scenario: Cancelling an upcoming family-time booking frees the apartment to book another family time
      Given the house configures the family-time class with a cap of 1 active or upcoming booking per apartment
      And apartment 12 holds the upcoming family-time booking on Saturday 2026-12-05 at 14:00 in pukuhuone 8
      When apartment 12 cancels the family-time booking on Saturday 2026-12-05 at 14:00
      And apartment 12 books the family-time slot on Sunday 2026-12-06 at 14:00 in pukuhuone 8
      Then Sunday 2026-12-06 at 14:00 is confirmed for apartment 12
      And Saturday 2026-12-05 at 14:00 no longer appears for apartment 12 in the posted slot list, heater schedule, or invoicing signals

  Rule: Named transfers hand a single dated turn to a specific household with configurable surcharge billing

    @item-03-004
    Scenario: Transferring a booked turn to a named household updates all derived views and raises the configured transfer surcharge signal
      Given the house money policy enables named transfers with a transfer surcharge reference
      And the household in apartment 12 holds the standing weekly slot on Tuesday at 17:00 in pukuhuone 8
      When apartment 12 transfers the dated turn on 2026-12-08 at 17:00 in pukuhuone 8 to apartment 19
      Then the dated turn on 2026-12-08 at 17:00 is held by apartment 19
      And the posted slot list and heater schedule show apartment 19 for 2026-12-08 at 17:00
      And invoicing signals record the paid transfer to apartment 19 together with the configured transfer surcharge reference
      And the recurring Tuesday 17:00 standing slot remains held by apartment 12 for subsequent weeks

  Rule: Cancelling the first slot in a heating sequence saves heat and a taker may claim it at a configured discount

    @item-03-005
    Scenario: Cancelling the first active booked slot in a heating sequence adjusts the heater schedule to start later
      Given the house money policy enables cancel-first-slot-to-save-heat
      And pukuhuone 8 has active booked turns on 2026-12-08 at 17:00 for apartment 12 and at 18:30 for apartment 3
      When apartment 12 cancels the first turn on 2026-12-08 at 17:00 to save heat
      Then the turn on 2026-12-08 at 17:00 is marked cancelled to save heat
      And the heater schedule for pukuhuone 8 on 2026-12-08 no longer heats 17:00 to 18:30 and begins heating for 18:30 to 20:00
      And the posted slot list no longer lists apartment 12 as using 2026-12-08 at 17:00

    @item-03-006
    Scenario: Requesting a heat-saving cancellation on a non-first slot in a heating sequence is refused
      Given the house money policy enables cancel-first-slot-to-save-heat
      And pukuhuone 8 has active booked turns on 2026-12-08 at 17:00 for apartment 12 and at 18:30 for apartment 3
      When apartment 3 tries to cancel the turn on 2026-12-08 at 18:30 to save heat
      Then the request is refused because 18:30 is not the first active slot in the heating sequence
      And the turn on 2026-12-08 at 18:30 remains booked for apartment 3 with all derived views — the posted slot list, booking reference, heater schedule, and invoicing signals — completely unchanged

    @item-03-007
    Scenario: Taking over a heat-saving cancelled slot restores the heater schedule and raises a discounted-taker invoicing signal
      Given the house money policy enables cancel-first-slot-to-save-heat with a taker discount reference
      And apartment 12 has cancelled the first turn on 2026-12-08 at 17:00 in pukuhuone 8 to save heat
      When the household in apartment 7 takes over the cancelled turn on 2026-12-08 at 17:00 in pukuhuone 8
      Then the turn on 2026-12-08 at 17:00 is held by apartment 7
      And the posted slot list shows apartment 7 and the heater schedule restores heating for 17:00 to 18:30
      And an invoicing signal is raised naming apartment 7 as payer with the configured taker-discount reference

  Rule: No-show energy-waste penalties and house money-model priorities are per-house configuration

    @item-03-008
    Scenario: Recording a no-show raises an energy-waste penalty invoicing signal when house policy enables it
      Given the house money policy enables the energy-waste no-show penalty with a penalty reference
      And the household in apartment 12 holds a confirmed turn on 2026-12-08 at 17:00 in pukuhuone 8
      When the caretaker records a no-show for apartment 12 on 2026-12-08 at 17:00 in pukuhuone 8
      Then the turn on 2026-12-08 at 17:00 is recorded as an unused no-show for apartment 12
      And an invoicing signal is raised naming apartment 12 as payer for the energy-waste penalty with the configured penalty reference, while a resident or a caller omitting an acting role attempting to record a no-show is refused because only staff or governance roles (caretaker, manager, or board) may record no-shows

    @item-03-009
    Scenario: Two houses configure distinct money-model policies without hardcoding one priority across utilisation, ecology, and fairness
      Given house A configures an ecology-first money policy with heat-saving cancel enabled, no-show penalty enabled, taker discount enabled, and transfer surcharge disabled
      And house B configures a utilisation-first money policy with named-transfer surcharge enabled, taker discount enabled, and no-show penalty disabled
      When a named transfer is completed in house A and a named transfer is completed in house B
      And a no-show is recorded in house A and a no-show is recorded in house B
      Then house A raises no transfer surcharge signal and raises an energy-waste penalty signal for its no-show
      And house B raises the configured transfer surcharge signal for its transfer and raises no energy-waste penalty signal for its no-show
      And each house's configured money-model policy is inspectable and governs its billing signals deterministically

  Rule: Exceptional and emergency access events are auditable enforcement records linked to invoicing signals

    @item-03-010
    Scenario: Recording an exceptional emergency access event links the household, cited access rule, and emergency-access fee invoicing signal
      Given the house money policy configures an emergency access fee reference for breaking access rules
      When the caretaker records an emergency access event for apartment 12 in pukuhuone 8 on 2026-12-08 citing emergency door opening outside a booked turn
      Then the enforcement ledger records the emergency access event naming apartment 12, pukuhuone 8, 2026-12-08, the caretaker, and the cited access rule
      And an invoicing signal is raised naming apartment 12 as payer for the emergency access fee with the configured price reference
      And the enforcement ledger and invoicing signals agree so the charge can be explained and appealed, while a resident or a caller omitting an acting role attempting to record emergency access is refused because only staff or governance roles (caretaker, manager, or board) may record emergency access
