defmodule DocsSiteOracle.Publication.Changes.RegenerateDisposableCell do
  @moduledoc """
  Implements Allium rule `RegenerateDisposableCell` (cellular turnover):
  increments `generation` by 1 while keeping `organism_active` true.
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    current_gen = changeset.data.generation

    changeset
    |> Ash.Changeset.force_change_attribute(:generation, current_gen + 1)
    |> Ash.Changeset.force_change_attribute(:organism_active, true)
    |> Ash.Changeset.force_change_attribute(:paused, false)
    |> Ash.Changeset.force_change_attribute(:active_stage, 2)
  end
end
