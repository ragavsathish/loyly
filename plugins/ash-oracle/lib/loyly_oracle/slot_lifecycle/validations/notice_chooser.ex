defmodule LoylyOracle.SlotLifecycle.Validations.NoticeChooser do
  @moduledoc """
  Enforces Allium rule `ChooseForfeitSlot`:
    (notice.chooser = holder and actor_household = notice.multi_slot_holder)
      or (notice.chooser = queue_head and actor_household = notice.queue_head.household)
  """
  use Ash.Resource.Validation

  @impl true
  def validate(changeset, _opts, _context) do
    actor_household = Ash.Changeset.get_argument(changeset, :actor_household)
    chooser = changeset.data.chooser
    multi_slot_holder = changeset.data.multi_slot_holder
    queue_head_id = changeset.data.queue_head_id

    case chooser do
      :holder when actor_household == multi_slot_holder ->
        :ok

      :queue_head ->
        validate_queue_head_actor(queue_head_id, actor_household)

      _ ->
        {:error,
         field: :chooser,
         message: "actor #{actor_household} is not authorized to choose the forfeit slot"}
    end
  end

  defp validate_queue_head_actor(queue_head_id, actor_household) do
    case Ash.get(LoylyOracle.SlotLifecycle.WaitingQueueEntry, queue_head_id,
           domain: LoylyOracle.SlotLifecycle
         ) do
      {:ok, %{household: ^actor_household}} ->
        :ok

      _ ->
        {:error,
         field: :chooser,
         message: "only the FIFO queue-head may choose after the choose clock elapses"}
    end
  end
end
