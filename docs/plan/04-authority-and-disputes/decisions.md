# Decisions: slice 04-authority-and-disputes

A decision selects one branch and prunes the alternatives (`docs/wow/way-of-working.md`
§6). These decisions settle the governance, arbitration, enforcement, and
compliance boundaries grounded in `docs/wiki/pages/authority-and-disputes.md`
and `docs/wiki/pages/actors-and-fairness.md` before implementation of Slice 04.

## D1: Rule and fee revisions are append-only and resolved by effective date

Every board rule or fee revision creates a new versioned record carrying its
house identifier, revision identifier, effective date, policy/fee terms, and
governance provenance (for example board minutes reference). Revisions never
overwrite or delete prior versions. Evaluating the active rule or fee for any
calendar date selects the most recently published revision for that house whose
effective date is on or before the target date. *Pruned:* mutating a house's
current fee in place, or applying newly published future fee revisions
retroactively to earlier bookings.

## D2: Only the board may publish rule revisions and compliance attestations

Per `docs/wiki/pages/authority-and-disputes.md`, the housing company board
(*hallitus* / unit board) owns common-facility rules, fees, and compliance
attestations. Requests from residents, managers, or caretakers to publish a
rule revision or enable regulatory remote-heating compliance are refused with
an authorization explanation. *Pruned:* letting managers or caretakers silently
change house fees or flip compliance flags without a board provenance record.

## D3: Multi-house isolation scopes every domain record to a house identity

To honour the "one product, many houses" rule (`docs/wiki/index.md`), every
house policy, rule revision, tenure configuration, booking, dispute,
enforcement event, and compliance record belongs to an explicit house identity.
When a single house is configured (as in Slice 01 and Slice 02 defaults),
existing bookings operate inside that default house; when multiple houses
coexist (such as Soukanvuori, Brf Masthugget, Romolslia Borettslag, and Linden
Rental), changes in one house can never leak into another. *Pruned:* global
singleton fee/arbiter settings or house-specific branches hardcoded into core
domain logic.

## D4: First-stop arbitration is per-house configuration with explicit board escalation

Each house configures exactly one first-stop dispute arbiter role: `manager`,
`caretaker`, or `board`. Newly filed disputes route immediately to that role.
Only the currently assigned arbiter role (or the `board` after escalation) may
record a final resolution (`UPHELD` or `DISMISSED`); residents are always
refused if they attempt to resolve a dispute. A first-stop `manager` or
`caretaker` may escalate an open dispute to `board`, transferring arbitration
authority while preserving the full routing history. *Pruned:* hardcoding
manager-only mediation (which only fits Soukanvuori) or allowing any operator
role to close any house's dispute regardless of assignment.

## D5: Tenure eligibility is configured per house; third-hand subtenants remain a per-house policy choice

Per `docs/wiki/pages/actors-and-fairness.md`, who may book follows the house's
tenure model (*osakas* in a Finnish housing company, *hyresgäst* in a Swedish
rental, excluding *besökare* guests). Each house explicitly lists its permitted
booker tenure roles. Whether an edge case such as a third-hand subtenant
(*tredjehands hyresgäst*, marked OPEN in `raw/domain/elicitation-2026-08-26.md`)
may book is decided per house in that permitted-roles list rather than invented
as a universal rule. *Pruned:* hardcoding one universal booker role or
silently allowing guests to hold bookings.

## D6: Disputes freeze an immutable evidence snapshot at filing time

At Soukanvuori, a resident could only contest a vanished slot five months later
because an old message thread still contained the original confirmation
(`raw/domain/soukanvuori/2022-work-order-103016-and-drift.md` §3). When a
dispute is filed, the system captures a first-class immutable evidence snapshot
containing the booking identifier, household, resource, weekday/date, time
window, active rule revision and provenance, and booking/enforcement history
known at filing time. Later slot cancellations, reassignments, or rule updates
never mutate that snapshot. *Pruned:* resolving dispute evidence dynamically
from current mutable booking state, which would lose what the resident relied
on.

## D7: Enforcement actions are immutable events; upheld appeals emit waiver signals

Automated enforcement actions (`FEE`, `ACCESS_DENIAL`, `POWER_CUTOFF`) are only
permitted when enabled by the house's active rule revision. Each executed
action records an immutable enforcement event naming the house, booking,
household, active rule revision, governance provenance, and explanation (and
raises an invoicing signal when a fee is charged). When a resident appeals an
enforcement event and the arbiter upholds the appeal, the system records a
separate compensating waiver invoicing signal referencing the dispute and
enforcement event rather than deleting the original enforcement record.
*Pruned:* silent unlogged penalties, unconfigured enforcement types firing by
default, or deleting enforcement history on appeal.

## D8: The SFS-EN 60335-2-53 compliance boundary defaults to fail-closed (disabled)

Commanding a sauna heater remotely over a network is regulated under
**SFS-EN 60335-2-53** (the weekly-clock exemption fell in 2023;
`docs/wiki/pages/authority-and-disputes.md`). Every house starts with remote
heater automation disabled (`compliance_enabled = false`). Any automated remote
heater command is refused by the compliance boundary guard unless the house's
board has recorded verified compliance for its jurisdiction with an explicit
attestation reference. Refusal records a compliance-guard event while keeping
the derived heater schedule view intact so manual/caretaker operation continues
uninterrupted. *Pruned:* opt-out remote heating or treating regulatory
compliance as an unguarded operator preference toggle.

## D9: Governance authority fails closed when the acting role is omitted

Extending D2 (`docs/wiki/pages/authority-and-disputes.md`), every board-only
governance action — house policy configuration, rule and fee revisions, and
compliance attestations — MUST fail closed with a `BoardOnly` refusal whenever
the acting role is omitted, blank, or anything other than `board`. Callers
acting without an explicit `board` role are never silently granted board
authority; governance actions never default to `board`. *Pruned:* defaulting
missing acting roles to `board` for convenience, which lets unauthenticated or
resident callers mutate house policies, fees, or remote-heating compliance
boundaries.

## D10: Tenure eligibility fails closed when a house restricts booker roles

Extending D5 and D9, when a house configures permitted booker tenure roles
(such as `tenant` in a rental property or `shareholder` in a housing company),
a standing-slot request MUST specify a permitted tenure role explicitly. Any
request that omits the tenure role, leaves it blank, or names a role outside
the house's permitted list MUST fail closed and be refused
(`TenureNotPermitted`). *Pruned:* treating a missing or blank tenure role as
eligible by default, which allows callers to bypass house tenure restrictions.
