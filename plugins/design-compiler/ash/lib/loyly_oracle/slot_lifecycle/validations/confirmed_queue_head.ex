defmodule LoylyOracle.SlotLifecycle.Validations.ConfirmedQueueHead do
  @moduledoc """
  Enforces Allium rule `ElapseNoticeClock`:
    notice.queue_head.status = confirmed
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    queue_head_id = changeset.data.queue_head_id

    case Ash.get(LoylyOracle.SlotLifecycle.WaitingQueueEntry, queue_head_id,
           domain: LoylyOracle.SlotLifecycle
         ) do
      {:ok, %{status: :confirmed}} ->
        :ok

      _ ->
        {:error,
         field: :queue_head_id,
         message: "queue-head must confirm the notice offer before notice expiry reassignment"}
    end
  end
end
