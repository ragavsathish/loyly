defmodule DocsSiteOracle.Publication.Validations.NonEmptyDiagramSrc do
  @moduledoc """
  Enforces Allium rule `InspectDiagramFullscreen`: a diagram plate cannot open
  fullscreen inspection when its `src` asset path is nil/blank or `eager_loaded`
  is false.
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    src = Ash.Changeset.get_attribute(changeset, :src)
    eager_loaded = Ash.Changeset.get_attribute(changeset, :eager_loaded)

    cond do
      not is_binary(src) or String.trim(src) == "" ->
        {:error, field: :src, message: "cannot inspect diagram fullscreen with empty src"}

      eager_loaded != true ->
        {:error, field: :eager_loaded, message: "diagram plate must be eager_loaded before fullscreen inspection"}

      true ->
        :ok
    end
  end
end
