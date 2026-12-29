# Slice 04: Authority, governance and disputes

status: ready-for-development

## Goal

Extend the sauna booking product so it operates honestly downstream of housing
cooperative governance across multiple houses simultaneously ("one product, many
houses"):

1. **Board-owned rules with effective dates and immutable provenance:** Every
   rule and fee the system enforces originates from a housing board decision
   (*hallitus* or unit board). Publishing a revision records an effective date
   and governance provenance without silently overwriting prior fee or rule
   history, and bookings or billing evaluations apply the revision active on
   the target date.
2. **Multi-house configuration isolation:** Distinct cooperatives and landlords
   (for example Finnish *asunto-osakeyhtiö* such as Soukanvuori, Swedish
   *bostadsrättsförening* such as Brf Masthugget, Norwegian *borettslag* such
   as Romolslia Borettslag, and Swedish rental *hyresrätt* properties) coexist
   in one product with isolated policies, tenure booking rights, fairness caps,
   fee structures, operating roles, and dispute routing.
3. **Evidence-backed disputes and configurable arbitration:** A resident can
   file a dispute anchored to a specific booking, automatically preserving an
   immutable snapshot of the original confirmation, active rule revision, and
   booking history at filing time. Each dispute routes automatically to the
   house's configured first-stop arbiter (`manager`, `caretaker`, or `board`),
   refuses unauthorized resolution, allows escalation to the board, and records
   structured resolutions.
4. **Explainable, appealable automated enforcement and regulatory compliance
   boundaries:** Automated enforcement actions (`FEE`, `ACCESS_DENIAL`,
   `POWER_CUTOFF`) emit immutable domain events tied to the house's active rule
   revision and booking so every action can be explained, billed, and appealed
   without erasing history. Automated remote heater commands are guarded by a
   fail-closed **SFS-EN 60335-2-53** compliance boundary and refused unless the
   house's board has recorded verified jurisdiction and standard compliance.

## References

Per the minimum reference rule (`docs/wow/way-of-working.md` §3), this slice
rests on:

- `docs/wiki/index.md` ("one product, many houses" rule, U/S tagging, and the
  single-source-of-truth lesson)
- [authority-and-disputes](../../wiki/pages/authority-and-disputes.md) (board
  ownership of rules and effective dates; fee revisions as recorded governance
  events; configurable first-stop arbiter; booking evidence as first-class
  dispute anchor; automated enforcement as explainable domain events; the
  SFS-EN 60335-2-53 regulatory compliance boundary)
- [actors-and-fairness](../../wiki/pages/actors-and-fairness.md) (tenure models
  defining who may book — *osakas*, *hyresgäst*, excluded *besökare*; distinct
  operating roles — manager, *vaktmästare*, *vastikekirjanpitäjä*; household
  fairness caps; contested fee levels)
- `raw/domain/public/kiinteistolehti-board-authority.md` (board authority over
  common facilities)
- `raw/domain/public/romolslia-borettslag.md` (contract-based sauna fee set by
  unit board; automatic power cutoff enforcement)
- `raw/domain/public/yle-sauna-fees-2022.md` (contested fee levels across Kela,
  Lumo, and Akaa)
- `raw/domain/public/brf-masthugget.md` (family-time cap and 1,200 kr emergency
  access fee)
- `raw/domain/soukanvuori/2022-work-order-103016-and-drift.md` (drift complaint
  anchored to original confirmation five months later)
- `raw/domain/elicitation-2026-08-26.md` (Swedish rental tenure, *hyresgäst*,
  *besökare*, and *vaktmästare* operating role)
- `docs/plan/01-booking-core/plan.md` and `decisions.md` (`D2`, `D5`)
- `docs/plan/02-slot-lifecycle/plan.md` and `decisions.md` (`D5`, `D7`)

## Domain rules (U / S)

Following the corpus tagging convention (`docs/wiki/index.md`): **U** denotes
universal core behaviour; **S** denotes per-house policy configuration.

- **U** The booking system is downstream of governance: every active rule and
  fee traces to a board decision with an effective date and governance
  provenance, and revisions append new history rather than overwriting prior
  versions.
- **U** Rule and fee evaluation for a dated booking or billing period resolves
  the latest published revision whose effective date is on or before that date.
- **U** Distinct housing cooperatives coexist inside one product with strict
  isolation of configurations, rule histories, bookings, disputes, enforcement
  events, and compliance states.
- **U** A booking is held by a household unit whose explicitly stated tenure
  role is permitted by that house's tenure configuration; non-booker roles
  (such as guests / *besökare*) and requests omitting a tenure role when the
  house restricts booking by tenure fail closed and are refused (see D10).
- **U** A dispute references a specific booking (and optionally an enforcement
  event) and captures an immutable evidence snapshot of the confirmation, slot
  coordinates, active rule revision, and history at filing time.
- **U** Automated enforcement actions (`FEE`, `ACCESS_DENIAL`, `POWER_CUTOFF`)
  emit immutable domain events tied to the house, booking, and authorizing rule
  revision, raising an invoicing signal when a fee applies and supporting
  appeal with waiver signals that preserve history.
- **U** Automated remote heater commands pass through a fail-closed regulatory
  compliance guard that refuses execution unless **SFS-EN 60335-2-53**
  compliance is explicitly verified and enabled for that house; both refused
  and permitted command attempts are recorded for the house and remain readable
  on the house governance view alongside the house's compliance status.
- **S** Fee amounts, currencies, tenure model, allowed booker tenure roles,
  operating role assignments (manager-mediated vs self-service, caretaker,
  billing party), fairness caps, enabled enforcement kinds, first-stop dispute
  arbiter (`manager`, `caretaker`, or `board`), and jurisdiction compliance
  attestation are per-house configuration.

## Scope

**In:**

- Per-house governance configuration ("one product, many houses") with strict
  isolation across houses
- Effective-dated rule and fee revision publishing (board-only authorization,
  governance provenance, immutable revision history)
- Date-aware rule and fee evaluation (before vs on/after effective date)
- Per-house tenure eligibility checks (permitted booker roles vs non-booker
  roles such as guests)
- Filing resident disputes anchored to a specific booking's immutable
  confirmation and history snapshot (and optionally an enforcement event)
- Automatic routing to the house's configured first-stop arbiter (`manager`,
  `caretaker`, or `board`), authorized resolution recording (`UPHELD` or
  `DISMISSED`), refusal of unauthorized resolution, and escalation to `board`
- Explainable automated enforcement events (`FEE`, `ACCESS_DENIAL`,
  `POWER_CUTOFF`) tied to active house rules and bookings, with invoicing
  signals on fees and appeal-driven waiver signals that keep history intact
- Fail-closed **SFS-EN 60335-2-53** compliance boundary guard for automated
  remote heater commands, with board-recorded jurisdiction compliance
  attestation

**Out:**

- Physical heater controller hardware, electrical interlock design, or
  third-party certification workflows (the product enforces the compliance
  boundary and attestation record; physical safety certification stays outside
  the booking domain)
- Resolving whether third-hand subtenants (*tredjehands hyresgäst*) may book as
  a universal rule (remains a per-house tenure-role configuration choice per
  `decisions.md` `D5`)
- Payment collection, debt recovery, or external reimbursement administration
  (such as Kela benefit claims; invoicing and waiver signals remain decoupled
  domain events)
- Board election, voting procedures, or general-meeting minutes authoring
  (the system records provenance references to board decisions rather than
  running board meetings)

## Acceptance

`spec.feature` in this directory (`@item-04-001` through `@item-04-010`),
alongside all earlier slice scenarios.

## Tickets

- `ticket-01-governance-and-rules.md`: multi-house configuration isolation,
  board-owned effective-dated rule and fee revisions with immutable provenance,
  date-aware evaluation, and per-house tenure eligibility (`@item-04-001`
  through `@item-04-004`)
- `ticket-02-disputes-and-enforcement.md`: evidence-backed dispute filing,
  configurable first-stop arbiter routing, authorization and board escalation,
  explainable/appealable enforcement events, and the SFS-EN 60335-2-53
  compliance boundary guard (`@item-04-005` through `@item-04-010`)
