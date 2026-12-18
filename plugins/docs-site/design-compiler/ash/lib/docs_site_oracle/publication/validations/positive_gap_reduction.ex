defmodule DocsSiteOracle.Publication.Validations.PositiveGapReduction do
  @moduledoc """
  Enforces Allium rule `EvolveSpecOneWay`: one-way spec evolution must strictly
  decrease `spec_gap_gi` (requiring current `spec_gap_gi > 0.0` and positive
  `gap_reduction > 0.0`).
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    current_gap = changeset.data.spec_gap_gi
    reduction = Ash.Changeset.get_argument(changeset, :gap_reduction)

    with :ok <- check_positive_reduction(reduction),
         :ok <- check_open_gap(current_gap) do
      check_strict_decrease(current_gap, reduction)
    end
  end

  defp check_positive_reduction(value) when is_number(value) and value > 0.0, do: :ok

  defp check_positive_reduction(_value) do
    {:error, field: :gap_reduction, message: "gap_reduction must be a positive number"}
  end

  defp check_open_gap(value) when is_number(value) and value > 0.0, do: :ok

  defp check_open_gap(_value) do
    {:error, field: :spec_gap_gi, message: "spec_gap_gi is already converged at 0.0"}
  end

  defp check_strict_decrease(current_gap, reduction) do
    next_gap = max(0.0, Float.round(current_gap * 1.0 - reduction * 1.0, 6))

    if next_gap < current_gap do
      :ok
    else
      {:error,
       field: :gap_reduction,
       message: "gap_reduction must strictly decrease spec_gap_gi"}
    end
  end
end
