defmodule DocsSiteOracle.Publication.Changes.EvolveSpecOneWay do
  @moduledoc """
  Implements Allium rule `EvolveSpecOneWay` (Bayesian one-way germline evolution):
  increments `spec_revision` by 1 and strictly decreases `spec_gap_gi` (float).
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    current_rev = changeset.data.spec_revision
    current_gap = changeset.data.spec_gap_gi * 1.0
    reduction = Ash.Changeset.get_argument(changeset, :gap_reduction) * 1.0
    next_gap = max(0.0, Float.round(current_gap - reduction, 6))

    changeset
    |> Ash.Changeset.force_change_attribute(:spec_revision, current_rev + 1)
    |> Ash.Changeset.force_change_attribute(:spec_gap_gi, next_gap)
    |> Ash.Changeset.force_change_attribute(:paused, false)
    |> Ash.Changeset.force_change_attribute(:active_stage, 4)
  end
end
