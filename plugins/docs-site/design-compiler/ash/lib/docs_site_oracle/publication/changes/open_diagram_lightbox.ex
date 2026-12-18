defmodule DocsSiteOracle.Publication.Changes.OpenDiagramLightbox do
  @moduledoc """
  Opens the fullscreen lightbox for `InspectDiagramFullscreen`, copying the
  validated non-empty `src` into `lightbox_src`.
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    src = Ash.Changeset.get_attribute(changeset, :src)

    changeset
    |> Ash.Changeset.force_change_attribute(:lightbox_open, true)
    |> Ash.Changeset.force_change_attribute(:lightbox_src, src)
  end
end
