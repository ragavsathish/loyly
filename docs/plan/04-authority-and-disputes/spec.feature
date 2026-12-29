Feature: Authority, governance and disputes
  The booking system is downstream of housing cooperative governance. A housing
  board sets and revises house rules and fees with effective dates and recorded
  provenance without silently overwriting prior history. One product hosts many
  houses with isolated policies, tenure eligibility, operating roles, and
  dispute routing. Residents file disputes anchored to immutable booking
  evidence, routed to the house's configured first-stop arbiter. Automated
  enforcement actions emit explainable, appealable domain events tied to the
  active rule and booking, and automated remote heater commands obey a
  fail-closed SFS-EN 60335-2-53 compliance boundary.

  Rule: The board owns house rules and fee revisions with effective dates and immutable history

    @item-04-001
    Scenario: Board publishes an effective-dated fee and rule revision without overwriting prior history
      Given house "Soukanvuori" has an active rule revision "v1" with monthly standing-slot fee 15 EUR effective from 2026-01-01
      When the board publishes rule revision "v2" raising the monthly standing-slot fee to 25 EUR effective from 2027-01-01 with governance provenance "Hallitus 2026-11-15 #4"
      Then rule revision "v2" is recorded with effective date 2027-01-01 and governance provenance "Hallitus 2026-11-15 #4"
      And rule revision "v1" with monthly standing-slot fee 15 EUR remains intact in the governance history of "Soukanvuori"
      And a resident or a caller omitting an acting role attempting to publish a rule revision for "Soukanvuori" is refused because only the board may revise house rules

    @item-04-002
    Scenario: Bookings before versus on or after an effective date apply the rule active on that date
      Given house "Soukanvuori" has rule revision "v1" with monthly standing-slot fee 15 EUR effective from 2026-01-01
      And the board has published rule revision "v2" with monthly standing-slot fee 25 EUR effective from 2027-01-01 with governance provenance "Hallitus 2026-11-15 #4"
      When the effective rule and fee are evaluated for a booking on 2026-12-15 in "Soukanvuori"
      And the effective rule and fee are evaluated for a booking on 2027-01-05 in "Soukanvuori"
      Then the 2026-12-15 evaluation resolves to revision "v1" with fee 15 EUR
      And the 2027-01-05 evaluation resolves to revision "v2" with fee 25 EUR

  Rule: One product hosts many houses with isolated policies, tenure rules, and roles

    @item-04-003
    Scenario: Multiple housing cooperatives coexist with isolated rules, fees, and arbiter configurations
      Given house "Soukanvuori" is configured with Finnish shareholder tenure, conditional second-slot cap, monthly fee 15 EUR, and first-stop arbiter "manager"
      And house "Brf Masthugget" is configured with Swedish cooperative tenure, one active family-time booking cap, emergency access fee 1200 SEK, and first-stop arbiter "caretaker"
      And house "Romolslia Borettslag" is configured with Norwegian contract tenure, unit-board fee 200 NOK, automatic power cutoff enforcement, and first-stop arbiter "board"
      When the board of "Romolslia Borettslag" publishes a fee revision to 250 NOK effective from 2027-02-01 with governance provenance "Styret 2026-12-01 #2"
      Then "Romolslia Borettslag" applies the 250 NOK fee from 2027-02-01 onward
      And "Soukanvuori" retains its 15 EUR fee, conditional second-slot cap, and "manager" arbiter unchanged
      And "Brf Masthugget" retains its 1200 SEK emergency access fee, family-time cap, and "caretaker" arbiter unchanged

    @item-04-004
    Scenario: House tenure configuration controls which roles may hold a booking
      Given house "Linden Rental" is configured for Swedish rental tenure permitting tenure role "tenant" to book and excluding tenure role "guest"
      When household apartment 4 acting under tenure role "tenant" requests an open standing slot in "Linden Rental"
      And a visitor acting under tenure role "guest" and a caller omitting a tenure role each request an open standing slot in "Linden Rental"
      Then the tenant's standing slot is confirmed for apartment 4
      And both the guest's request and the request omitting a tenure role are refused because the house tenure configuration requires an explicitly permitted tenure role

  Rule: Disputes attach immutable booking evidence and route to the house's configured arbiter

    @item-04-005
    Scenario: Filing a dispute attaches an immutable confirmation and history snapshot of the booking
      Given apartment 12 holds a confirmed Tuesday 17:00 standing slot in pukuhuone 8 in house "Soukanvuori" under rule revision "v1"
      When apartment 12 files a dispute anchored to that booking stating "sauna was cold and slot vanished from the posted list"
      And the standing slot is subsequently given up or changed
      Then the dispute preserves an immutable evidence snapshot recording the original confirmation, slot coordinates, active rule revision "v1", and booking history at filing time
      And subsequent changes to the booking do not alter the dispute's recorded evidence snapshot

    @item-04-006
    Scenario: Disputes route to the house's configured first-stop arbiter and record authorized resolutions
      Given house "Soukanvuori" configures first-stop arbiter "manager"
      And house "Linden Rental" configures first-stop arbiter "caretaker"
      When apartment 12 in "Soukanvuori" files a dispute on its confirmed booking
      And apartment 4 in "Linden Rental" files a dispute on its confirmed booking
      Then the "Soukanvuori" dispute is routed to arbiter role "manager" in open status
      And the "Linden Rental" dispute is routed to arbiter role "caretaker" in open status
      When the "manager" resolves the "Soukanvuori" dispute as "UPHELD" with note "timer drifted from booking record; slot restored"
      Then the "Soukanvuori" dispute records status "UPHELD", resolving role "manager", and the resolution note

    @item-04-007
    Scenario: Unauthorized resolution is refused while first-stop arbiters may escalate disputes to the board
      Given house "Soukanvuori" configures first-stop arbiter "manager"
      And apartment 12 has an open dispute in "Soukanvuori" routed to "manager"
      When apartment 12 attempts to resolve its own dispute
      Then the resolution attempt is refused because a resident is not authorized to resolve disputes
      When the "manager" escalates the dispute to arbiter role "board" with reason "contested fee policy interpretation"
      Then the dispute is assigned to arbiter role "board" with the escalation trail preserved
      And when the "board" resolves the escalated dispute as "DISMISSED" with note "fee revision applied per Hallitus 2026-11-15 #4"
      Then the dispute records final status "DISMISSED" by role "board"

  Rule: Automated enforcement actions emit explainable, appealable domain events tied to rule and booking

    @item-04-008
    Scenario: An automated enforcement action emits an explainable domain event tied to the rule revision and booking
      Given house "Brf Masthugget" has active rule revision "m1" enabling "FEE" and "ACCESS_DENIAL" enforcement with emergency access fee 1200 SEK and provenance "Styrelse 2026-06-01 #2"
      And apartment 7 holds a booking in "Brf Masthugget"
      When an automated enforcement action of kind "FEE" is triggered for apartment 7's booking under rule revision "m1"
      Then an enforcement event is recorded linking house "Brf Masthugget", apartment 7's booking, rule revision "m1", provenance "Styrelse 2026-06-01 #2", and amount 1200 SEK
      And an invoicing signal is raised for apartment 7 referencing that enforcement event
      And an automated enforcement action of kind "POWER_CUTOFF" is refused in "Brf Masthugget" because its active rule configuration does not enable power cutoff

    @item-04-009
    Scenario: A resident can appeal an automated enforcement event and an upheld appeal records a waiver without erasing history
      Given house "Romolslia Borettslag" has active rule revision "r1" enabling "POWER_CUTOFF" and "FEE" enforcement with first-stop arbiter "board"
      And an automated enforcement event of kind "FEE" for 300 NOK is recorded against apartment 5's booking under rule revision "r1"
      When apartment 5 files a dispute appealing that enforcement event
      Then the dispute attaches both the immutable booking evidence snapshot and the referenced enforcement event and rule revision "r1"
      And the dispute is routed to arbiter role "board"
      When the "board" resolves the appeal as "UPHELD" with note "sensor fault verified; charge waived"
      Then a fee waiver invoicing signal is raised referencing the enforcement event and the dispute resolution
      And the original enforcement event remains intact in the immutable audit history

  Rule: Automated remote heater commands obey the regulatory compliance boundary

    @item-04-010
    Scenario: Compliance boundary guard refuses remote heater commands unless SFS-EN 60335-2-53 compliance is verified and enabled
      Given house "Soukanvuori" has a confirmed Tuesday 17:00 booking in pukuhuone 8
      And "Soukanvuori" does not have verified "SFS-EN-60335-2-53" remote-heating compliance enabled
      When an automated remote heater command is requested for that booking in "Soukanvuori"
      Then the remote heater command is refused by the compliance boundary guard citing "SFS-EN-60335-2-53"
      And a compliance refusal event is recorded for the house and booking while the heater schedule view remains intact for manual operation
      When the board of "Soukanvuori" records verified "SFS-EN-60335-2-53" compliance for jurisdiction "FI" with attestation reference "SFS-EN-60335-2-53-CERT-2026-01"
      And an automated remote heater command is requested for that booking in "Soukanvuori"
      Then the remote heater command is permitted and recorded with compliance reference "SFS-EN-60335-2-53-CERT-2026-01"
      And both the refusal and permitted remote heater command attempts remain readable on the house governance view for "Soukanvuori"
