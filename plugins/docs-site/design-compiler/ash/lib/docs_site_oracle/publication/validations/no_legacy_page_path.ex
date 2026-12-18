defmodule DocsSiteOracle.Publication.Validations.NoLegacyPagePath do
  @moduledoc """
  Enforces `SitePage` greenfield invariants: no legacy paths (`spec-v2.html`,
  `eval/`, `replay/`), token-only styling, and zero broken local links.
  """
  use Ash.Resource.Validation

  @legacy_markers ["spec-v2.html", "eval/", "replay/"]

  @impl true
  def validate(changeset, _opts, _context) do
    path = Ash.Changeset.get_attribute(changeset, :path) || ""
    tokens_only = Ash.Changeset.get_attribute(changeset, :tokens_only)
    broken_links = Ash.Changeset.get_attribute(changeset, :broken_link_count) || 0
    legacy_flag = Ash.Changeset.get_attribute(changeset, :legacy_artifact)

    cond do
      legacy_flag == true or Enum.any?(@legacy_markers, &String.contains?(path, &1)) ->
        {:error, field: :path, message: "legacy archive path is forbidden: #{path}"}

      tokens_only != true ->
        {:error, field: :tokens_only, message: "site page must use canonical brand tokens only"}

      broken_links > 0 ->
        {:error, field: :broken_link_count, message: "site page has #{broken_links} broken local link(s)"}

      true ->
        :ok
    end
  end
end
