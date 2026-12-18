defmodule DocsSiteOracle.Publication.Validations.MissingSourceDeclared do
  @moduledoc """
  Enforces Allium rule `RefuseMissingSource`: a missing-source refusal must
  name at least one absent required repository source.
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    required = Ash.Changeset.get_attribute(changeset, :required_sources) || []
    present = Ash.Changeset.get_attribute(changeset, :present_sources) || []
    arg_missing = Ash.Changeset.get_argument(changeset, :missing_source)

    derived_missing = Enum.reject(required, &(&1 in present))
    has_arg? = is_binary(arg_missing) and String.trim(arg_missing) != ""

    if derived_missing != [] or has_arg? do
      :ok
    else
      {:error,
       field: :missing_sources,
       message: "refuse_missing_source requires at least one missing repository source"}
    end
  end
end
