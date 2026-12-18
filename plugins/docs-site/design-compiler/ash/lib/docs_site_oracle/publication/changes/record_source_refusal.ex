defmodule DocsSiteOracle.Publication.Changes.RecordSourceRefusal do
  @moduledoc """
  Records a clean missing-source refusal for `RefuseMissingSource`, guaranteeing
  zero partial landing page (`emitted_pages == []`, `emitted_page_count == 0`).
  """
  use Ash.Resource.Change

  @impl true
  def change(changeset, _opts, _context) do
    required = Ash.Changeset.get_attribute(changeset, :required_sources) || []
    present = Ash.Changeset.get_attribute(changeset, :present_sources) || []
    arg_missing = Ash.Changeset.get_argument(changeset, :missing_source)

    derived = Enum.reject(required, &(&1 in present))

    missing =
      case arg_missing do
        src when is_binary(src) and src != "" -> Enum.uniq(derived ++ [src])
        _ -> Enum.uniq(derived)
      end

    reason = "refused build: missing required source(s): #{Enum.join(missing, ", ")}"

    changeset
    |> Ash.Changeset.force_change_attribute(:missing_sources, missing)
    |> Ash.Changeset.force_change_attribute(:emitted_pages, [])
    |> Ash.Changeset.force_change_attribute(:emitted_page_count, 0)
    |> Ash.Changeset.force_change_attribute(:emitted_file_count, 0)
    |> Ash.Changeset.force_change_attribute(:bundle_digest, nil)
    |> Ash.Changeset.force_change_attribute(:refusal_reason, reason)
  end
end
