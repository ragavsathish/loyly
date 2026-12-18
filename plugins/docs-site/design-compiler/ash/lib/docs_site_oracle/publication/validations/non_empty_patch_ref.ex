defmodule DocsSiteOracle.Publication.Validations.NonEmptyPatchRef do
  @moduledoc """
  Validates that a deflected reverse patch names a non-empty patch reference.
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    patch_ref = Ash.Changeset.get_argument(changeset, :patch_ref)

    if is_binary(patch_ref) and String.trim(patch_ref) != "" do
      :ok
    else
      {:error, field: :patch_ref, message: "patch_ref must be a non-empty string"}
    end
  end
end
