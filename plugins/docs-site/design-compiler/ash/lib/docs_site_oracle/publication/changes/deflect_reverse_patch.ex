defmodule DocsSiteOracle.Publication.Changes.DeflectReversePatch do
  @moduledoc """
  Implements Allium rule `DeflectReversePatch` (Weismann clean-room barrier):
  increments `deflected_patch_count` and records `last_deflected_patch` while
  strictly preserving `spec_revision` and `spec_gap_gi`.
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    patch_ref = Ash.Changeset.get_argument(changeset, :patch_ref)
    current_count = changeset.data.deflected_patch_count

    changeset
    |> Ash.Changeset.force_change_attribute(:deflected_patch_count, current_count + 1)
    |> Ash.Changeset.force_change_attribute(:last_deflected_patch, patch_ref)
    |> Ash.Changeset.force_change_attribute(:paused, false)
    |> Ash.Changeset.force_change_attribute(:active_stage, 1)
  end
end
