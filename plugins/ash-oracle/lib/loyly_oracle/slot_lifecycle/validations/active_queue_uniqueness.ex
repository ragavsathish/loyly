defmodule LoylyOracle.SlotLifecycle.Validations.ActiveQueueUniqueness do
  @moduledoc """
  Enforces Allium rule `JoinWaitingQueue`:
    not exists e in WaitingQueueEntries where e.household = household and e.status = waiting
  """
  use Ash.Resource.Validation

  require Ash.Query

  @impl true
  def validate(changeset, _opts, _context) do
    household = Ash.Changeset.get_attribute(changeset, :household)

    query =
      LoylyOracle.SlotLifecycle.WaitingQueueEntry
      |> Ash.Query.filter(household == ^household and status == :waiting)

    case Ash.read(query, domain: LoylyOracle.SlotLifecycle) do
      {:ok, []} ->
        :ok

      {:ok, _existing} ->
        {:error, field: :household, message: "household #{household} is already waiting in queue"}

      {:error, reason} ->
        {:error, field: :household, message: "queue check failed: #{inspect(reason)}"}
    end
  end
end
