defmodule DocsSiteOracle.Publication.Changes.RecordGreenfieldBuild do
  @moduledoc """
  Records deterministic greenfield bundle output for `BuildGreenfieldBundle`.
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    pages = Ash.Changeset.get_argument(changeset, :emitted_pages) || []
    git_sha = Ash.Changeset.get_attribute(changeset, :git_sha) || ""
    sorted_pages = Enum.sort(pages)

    emitted_file_count =
      case Ash.Changeset.get_argument(changeset, :emitted_file_count) do
        n when is_integer(n) and n >= length(sorted_pages) -> n
        _ -> length(sorted_pages)
      end

    digest =
      :crypto.hash(:sha256, Enum.join([git_sha | sorted_pages], "\n"))
      |> Base.encode16(case: :lower)

    changeset
    |> Ash.Changeset.force_change_attribute(:emitted_pages, sorted_pages)
    |> Ash.Changeset.force_change_attribute(:emitted_page_count, length(sorted_pages))
    |> Ash.Changeset.force_change_attribute(:emitted_file_count, emitted_file_count)
    |> Ash.Changeset.force_change_attribute(:missing_sources, [])
    |> Ash.Changeset.force_change_attribute(:legacy_files_present, false)
    |> Ash.Changeset.force_change_attribute(:refusal_reason, nil)
    |> Ash.Changeset.force_change_attribute(:bundle_digest, digest)
  end
end
