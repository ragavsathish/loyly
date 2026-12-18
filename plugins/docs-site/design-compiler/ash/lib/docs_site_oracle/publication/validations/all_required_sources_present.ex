defmodule DocsSiteOracle.Publication.Validations.AllRequiredSourcesPresent do
  @moduledoc """
  Enforces Allium rule `BuildGreenfieldBundle`: every required repository source
  must be present and zero legacy paths (`spec-v2.html`, `eval/`, `replay/`) may
  appear in emitted pages.
  """
  use Ash.Resource.Validation

  @legacy_markers ["spec-v2.html", "eval/", "replay/"]

  @impl true
  def validate(changeset, _opts, _context) do
    required = Ash.Changeset.get_attribute(changeset, :required_sources) || []
    present = Ash.Changeset.get_attribute(changeset, :present_sources) || []
    emitted = Ash.Changeset.get_argument(changeset, :emitted_pages) || []

    missing = Enum.reject(required, &(&1 in present))
    legacy = Enum.filter(emitted, &legacy_path?/1)

    cond do
      missing != [] ->
        {:error,
         field: :present_sources,
         message: "missing required repository source(s): #{Enum.join(missing, ", ")}"}

      legacy != [] ->
        {:error,
         field: :emitted_pages,
         message: "legacy archive paths are forbidden in greenfield bundles: #{Enum.join(legacy, ", ")}"}

      emitted == [] ->
        {:error,
         field: :emitted_pages,
         message: "greenfield bundle must emit at least one page"}

      true ->
        :ok
    end
  end

  defp legacy_path?(path) when is_binary(path) do
    Enum.any?(@legacy_markers, &String.contains?(path, &1))
  end

  defp legacy_path?(_), do: false
end
